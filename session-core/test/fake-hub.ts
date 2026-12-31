// The part of the hub that holds the folders, in memory: versions 1.27 and 1.28 of its contract with their refusals. What
// it changes on an agent it writes as a label into the fake daemon, as the real one does. Nothing here is real.
import { createServer, type Server } from "node:http";
import type { AddressInfo } from "node:net";
import type { HubAnswer, HubCall } from "../src/app/contract.ts";
import type { FakeDaemon } from "./fake-daemon.ts";

type Json = Record<string, any>;
const AT = "2027-01-04T08:00:00.000Z";
const LABELS = "ai-hub.labels";
const FOLDER = "ai-hub.folder";
const PARENT = "paseo.parent-agent-id";

class Refused {
  readonly status: number;
  readonly body: Json;
  constructor(status: number, code: string | null, error: string, more: Json = {}) {
    this.status = status;
    this.body = { ok: false, ...(code ? { code } : {}), error, ...more };
  }
}

export class FakeHub {
  server: string;
  readonly calls: HubCall[] = [];
  folders: Json[] = [];
  moved: Record<string, string | null> = {};
  hosts: Json[];
  /** What waits besides the requests in the sessions, as items of the hub. */
  items: Json[] = [];
  /** The requests for a permission in the inbox: `id`, `request_id` (none for the kind `claude_code`), `check`, `title`, `text`. */
  requests: Json[] = [];
  /** What `/phone/schedules` gives. */
  schedules: Json[] = [];
  /** The schedules of the agents, each with its `prompt` and `runs`. */
  readonly agentSchedules = new Map<string, Json>();
  /** The next act has no answer: it was done ("lost"), or it never came to the computer ("unheard"). */
  nextAct: "lost" | "unheard" | null = null;
  private readonly acts = new Map<string, { body: string; answer: Json }>();
  /** The time of what happens next. */
  now = AT;
  /** The automatic work is stopped. */
  stopped = false;
  /** Agents of other computers with what waits there. */
  elsewhere: Json[] = [];
  /** What `/phone/objectives` gives. */
  objectives: unknown = { at: AT, bridge_alive: true, stale: false, objectives_known: true, objectives_from: null, objectives: [], unlinked: [] };
  /** Answers instead of the hub, when it gives something. Throws a word: the host has no answer. */
  instead: (call: HubCall) => HubAnswer | undefined = () => undefined;
  private readonly daemon: FakeDaemon;
  private readonly made = new Map<string, string>();
  private ids = 0;
  private listening: Server | undefined;

  constructor(daemon: FakeDaemon, server = "srv_test", name = "Studio PC") {
    this.daemon = daemon;
    this.server = server;
    this.hosts = [
      { server_id: server, name, home: true, state: "running", problem: null, last_seen: AT, version: "1", contract: "1.28", functions: ["agents.move", "sessions.label", "sessions.keep", "sessions.archive", "permissions.deny"] },
    ];
  }

  folder(id: string, name: string, parent: string | null = null, more: Json = {}): Json {
    const folder = { id, name, parent, labels: [], directories: {}, order: 0, rev: 1, created_at: AT, updated_at: AT, ...more };
    this.folders.push(folder);
    return folder;
  }

  schedule(id: string, change: Json = {}): Json {
    const before = this.agentSchedules.get(id);
    const schedule = {
      name: id, status: "active", does: "starts", agent_id: null, provider: "claude", model: null, mode: null, directory: "/work/hub", cadence: { every_ms: 3_600_000 },
      next_run_at: AT, last_run_at: null, expires_at: null, max_runs: null, prompt: `Look after ${id}.`, runs: [], ...before, ...change, id,
    } as Json;
    const { prompt, does, agent_id, cadence, max_runs, expires_at } = schedule;
    schedule.check = JSON.stringify([prompt, does, agent_id, cadence, max_runs, expires_at]);
    this.agentSchedules.set(id, schedule);
    return schedule;
  }

  /** The run that goes on is over. */
  endRun(id: string, change: Json = {}): void {
    this.schedule(id, { runs: this.agentSchedules.get(id)!.runs.map((r: Json) => (r.status === "running" ? { ...r, status: "succeeded", ended_at: this.now, ...change } : r)) });
  }

  call(call: HubCall): HubAnswer {
    this.calls.push(call);
    const instead = this.instead(call);
    if (instead) return instead;
    try {
      return JSON.parse(JSON.stringify({ status: 200, body: this.do(call) }));
    } catch (error) {
      if (error instanceof Refused) return JSON.parse(JSON.stringify({ status: error.status, body: error.body }));
      throw error;
    }
  }

  /** The same over HTTP, for a host. It gives its lists to anybody. */
  async listen(): Promise<string> {
    const server = createServer(async (request, response) => {
      let text = "";
      for await (const part of request) text += part;
      const call = callOf(`${request.method} ${request.url}`, text ? JSON.parse(text) : {});
      const objectives = request.method === "GET" && request.url?.split("?")[0] === "/phone/objectives";
      const { status, body } = call ? this.call(call) : objectives ? { status: 200, body: this.objectives } : { status: 404, body: {} };
      response.writeHead(status, { "content-type": "application/json" }).end(JSON.stringify(body));
    });
    this.listening = server;
    await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
    return `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
  }

  close(): void {
    this.listening?.close();
  }

  private do(call: HubCall): Json {
    switch (call.do) {
      case "folders":
        return { folders: this.folders, moved: this.moved, max: 500 };
      case "hosts":
        return { hosts: this.hosts };
      case "waiting":
        return this.waiting();
      case "inbox":
        return { waiting: this.requests.map((r) => ({ kind: "permission", risk: "medium", ...r })) };
      case "permission_deny":
        return this.deny(call.permission, call.body);
      case "schedules":
        return { schedules: this.schedules, stopped: this.stopped, home: null };
      case "agent_schedules":
        return { server_id: this.computer(call.server_id), at: AT, schedules: [...this.agentSchedules.values()].map(({ prompt, runs: _, ...schedule }) => ({ ...schedule, preview: prompt.replace(/\s+/g, " ").slice(0, 80) })) };
      case "agent_schedule": {
        const { runs, ...schedule } = this.scheduleOf(call.server_id, call.schedule);
        return { server_id: this.server, at: AT, schedule, runs: runs.slice(-20).reverse() };
      }
      case "schedule_act":
        return this.act(call.schedule, call.body);
      case "folder_new":
        return this.create(call.body as Json);
      case "folder_change":
        return this.edit(call.folder, call.body as Json);
      case "folder_delete":
        return this.delete(call.folder, call.body as Json);
      case "move":
        return this.move(call.body as Json);
      case "label": {
        const { session, add, remove, server_id } = call.body as Json;
        if (add.length + remove.length === 0) throw new Refused(400, "invalid", "At least one label is needed.");
        const agent = this.agent(server_id, session);
        const before: string[] = (agent.labels[LABELS] ?? "").split(";").filter(Boolean);
        const own = (l: string) => l === "persistent" || l === "keep";
        const labels = [...new Set([...before.filter((l) => !remove.includes(l)), ...add.filter((l: string) => !own(l))])];
        const persistent = add.includes("persistent") || (agent.labels["ai-hub.persistent"] === "on" && !remove.includes("persistent"));
        this.label(agent, { [LABELS]: labels.join(";"), "ai-hub.persistent": persistent ? "on" : "" });
        return { ok: true, id: session, title: agent.title, labels, hub: false, persistent, warning: null, error: null };
      }
      case "archive": {
        const { ids, server_id } = call.body as Json;
        const agent = this.agent(server_id, ids[0]);
        const below = (id: string): Json[] => [...this.daemon.agents.values()].filter((a) => a.labels[PARENT] === id).flatMap((a) => [a, ...below(a.id)]);
        const all = [agent, ...below(agent.id)];
        const why = (a: Json) =>
          a.status === "running" ? "working now"
          : a.pendingPermissions.length > 0 ? "waits for your answer to a permission request"
          : this.items.some((i) => i.agent_id === a.id) ? "a kept message waits for your reply"
          : a.labels["ai-hub.persistent"] === "on" ? "persistent session switched on" : null;
        const active = all.find(why);
        const one = { id: agent.id, title: agent.title };
        const reason = active
          ? `active: ${active === agent ? "" : `part of an active session: ${active.title} `}${why(active)}`
          : agent.labels["ai-hub.keep"] === "manual" ? "marked for manual cleanup only: archive it only when the user names it, with force" : null;
        // The real one answers with ok here too.
        if (reason) return { ok: true, archived: [], refused: [{ ...one, reason }], server_id };
        for (const { id } of all) {
          this.daemon.agent(id, { archivedAt: AT });
          this.daemon.agents.delete(id);
        }
        return { ok: true, archived: [one], refused: [], server_id };
      }
      case "keep": {
        const { id, keep, server_id } = call.body as Json;
        const agent = this.agent(server_id, id);
        this.label(agent, { "ai-hub.keep": keep ? "manual" : "" });
        return { ok: true, id, title: agent.title, keep };
      }
    }
  }

  private computer(server = this.server): string {
    const host = this.hosts.find((h) => h.server_id === server);
    if (!host) throw new Refused(501, "server_not_supported", "AI Hub does not run there.");
    if (host.state !== "running") throw new Refused(503, "server_offline", "This computer does not answer.");
    return server;
  }

  private scheduleOf(server: string | undefined, id: string): Json {
    this.computer(server);
    const schedule = this.agentSchedules.get(id);
    if (!schedule) throw new Refused(404, "schedule_unknown", "There is no such schedule.");
    return schedule;
  }

  /** Does a request with one id once. */
  private once(id: string, body: Json, work: () => Json): Json {
    const lost = this.nextAct;
    this.nextAct = null;
    if (lost === "unheard") throw new Refused(504, "no_answer", "The computer did not answer.");
    const text = JSON.stringify([id, body]);
    const { request_id } = body;
    const before = this.acts.get(request_id);
    if (before) {
      if (before.body !== text) throw new Refused(409, "request_id_used", "This id belongs to another request.");
      return before.answer;
    }
    const answer = work();
    this.acts.set(request_id, { body: text, answer });
    if (lost) throw new Refused(504, "no_answer", "The computer did not answer.");
    return answer;
  }

  private deny(id: string, body: Json): Json {
    return this.once(id, body, () => {
      const request = this.requests.find((r) => r.id === id && r.request_id === body.permission_id);
      if (!request) throw new Refused(404, "request_unknown", "There is no such request.");
      if (request.check !== body.check) throw new Refused(409, "no_longer_open", "It is another one now.");
      this.requests = this.requests.filter((r) => r !== request);
      return { ok: true };
    });
  }

  private act(id: string, body: Json): Json {
    return this.once(id, body, () => this.actOn(id, body));
  }

  private actOn(id: string, { server_id, action, check }: Json): Json {
    const schedule = this.scheduleOf(server_id, id);
    if (check !== schedule.check) throw new Refused(409, "schedule_changed", "The schedule is another one now.");
    if (schedule.status === "finished") throw new Refused(409, "schedule_finished", "The schedule is finished.");
    if (action === "run") {
      if (schedule.runs.some((r: Json) => r.status === "running")) throw new Refused(409, "already_running", "It runs already.");
      const run = { id: `run-${++this.ids}`, started_at: this.now, ended_at: null, status: "running", agent_id: null, text: null };
      this.schedule(id, { runs: [...schedule.runs, run], last_run_at: this.now });
    } else this.schedule(id, action === "pause" ? { status: "paused", next_run_at: null } : { status: "active", next_run_at: AT });
    const { runs: _, prompt: __, ...now } = this.agentSchedules.get(id)!;
    return { ok: true, schedule: now };
  }

  private waiting(): Json {
    const agents = [...this.daemon.agents.values()].flatMap((a) => {
      const open = (a.pendingPermissions as Json[]).map((p) => ({
        id: `agent:${a.id}:${p.id}`, kind: p.kind === "question" ? "question" : "permission", kind_label: p.kind, reason: p.title ?? p.input?.questions?.[0]?.question ?? p.name, opened_at: AT, objective: null,
        agent_id: a.id, server_id: this.server, open: { where: "agent", server_id: this.server, id: a.id, request_id: p.id },
      }));
      const items = [...open, ...this.items.filter((i) => i.agent_id === a.id)];
      const above = [a];
      for (let next = a; (next = this.daemon.agents.get(next.labels[PARENT])!) && !above.includes(next); ) above.push(next);
      return items.length === 0 ? [] : [{ server_id: this.server, agent_id: a.id, title: a.title, state: a.status, parent: a.labels[PARENT] ?? null, root: above.at(-1)!.id, workspace: null, objective: null, since: AT, count: items.length, items }];
    });
    const no_agent = this.items.filter((i) => !this.daemon.agents.has(i.agent_id));
    const all = [...agents, ...this.elsewhere];
    return {
      at: AT, bridge_alive: true, stale: false, hosts: this.hosts.map((h) => ({ server_id: h.server_id, at: AT, bridge_alive: h.state === "running", stale: h.state !== "running" })),
      total: all.reduce((sum, a) => sum + a.items.length, no_agent.length), agents: all, no_agent,
    };
  }

  private find(id: string, what: "folder" | "parent"): Json {
    const found = this.folders.find((f) => f.id === id);
    if (found) return found;
    if (Object.hasOwn(this.moved, id)) throw new Refused(409, `${what}_deleted`, "This folder was deleted.", { moved_to: this.moved[id] });
    throw new Refused(404, `${what}_unknown`, "There is no such folder.");
  }

  private free(name: string, parent: string | null, but: string | null): void {
    const same = this.folders.find((f) => f.id !== but && f.parent === parent && f.name.toLowerCase() === name.toLowerCase());
    if (same) throw new Refused(409, "name_taken", `A folder named "${same.name}" is already there.`, { folder: same });
  }

  private named(name: string): string {
    const text = name.trim().normalize("NFC");
    if (!text || text.includes("/")) throw new Refused(400, "invalid", 'A name has 1 to 80 characters and no "/".');
    return text;
  }

  private create({ request_id, name, parent = null, labels = [], directories = {}, order = 0 }: Json): Json {
    const before = this.folders.find((f) => f.id === this.made.get(request_id));
    if (before) return { ok: true, folder: before, changed: false };
    if (parent !== null) this.find(parent, "parent");
    const text = this.named(name);
    this.free(text, parent, null);
    const folder = this.folder(`f${++this.ids}`, text, parent, { labels, directories, order });
    if (request_id) this.made.set(request_id, folder.id);
    return { ok: true, folder, changed: true };
  }

  private edit(id: string, { rev, directories, ...change }: Json): Json {
    const folder = this.find(id, "folder");
    if (rev !== folder.rev) throw new Refused(409, "stale", "Somebody else changed this folder.", { folder });
    const next = { ...folder, ...change, directories: { ...folder.directories, ...directories } } as Json;
    for (const server of Object.keys(next.directories)) if (next.directories[server] === null) delete next.directories[server];
    next.name = this.named(next.name);
    for (let above = next.parent; above !== null; above = this.find(above, "parent").parent) {
      if (above === id) throw new Refused(409, "cycle", "A folder cannot be in itself.");
    }
    this.free(next.name, next.parent, id);
    Object.assign(folder, next, { rev: folder.rev + 1 });
    return { ok: true, folder, changed: true };
  }

  private delete(id: string, { rev }: Json): Json {
    const folder = this.find(id, "folder");
    if (rev !== folder.rev) throw new Refused(409, "stale", "Somebody else changed this folder.", { folder });
    const subfolders = this.folders.filter((f) => f.parent === id);
    const taken = subfolders.filter((s) => this.folders.some((f) => f.id !== id && f.parent === folder.parent && f.name.toLowerCase() === s.name.toLowerCase()));
    if (taken.length > 0) throw new Refused(409, "name_taken", "Folders with these names are already one level up.", { names: taken.map((f) => f.name) });
    for (const sub of subfolders) Object.assign(sub, { parent: folder.parent, rev: sub.rev + 1 });
    this.folders = this.folders.filter((f) => f.id !== id);
    for (const [old, to] of Object.entries(this.moved)) if (to === id) this.moved[old] = folder.parent;
    this.moved[id] = folder.parent;
    return { ok: true, folder: { ...folder, deleted_at: AT, moved_to: folder.parent }, subfolders };
  }

  private move({ server_id, agent_id, folder_id }: Json): Json {
    const agent = this.agent(server_id, agent_id);
    if (agent.labels[PARENT]) throw new Refused(409, "agent_child", "A helper is where the agent is that started it.");
    if (folder_id !== null) this.find(folder_id, "folder");
    this.label(agent, { [FOLDER]: folder_id ?? "" });
    return { ok: true, server_id, agent_id, title: agent.title, folder_id };
  }

  private agent(server: string, id: string): Json {
    const host = this.hosts.find((h) => h.server_id === server);
    if (!host || host.state !== "running") throw new Refused(503, "server_offline", "This computer does not answer.");
    const agent = this.daemon.agents.get(id);
    if (!agent || server !== this.server) throw new Refused(404, "agent_unknown", "There is no such agent.");
    return agent;
  }

  private label(agent: Json, labels: Json): void {
    this.daemon.agent(agent.id, { labels: { ...agent.labels, ...labels } });
  }
}

function callOf(route: string, body: any): HubCall | null {
  const reads: Record<string, HubCall> = {
    "GET /phone/folders": { do: "folders" },
    "GET /phone/hosts": { do: "hosts" },
    "GET /phone/waiting": { do: "waiting" },
    "GET /phone/inbox": { do: "inbox" },
    "GET /phone/schedules?ended=true": { do: "schedules" },
    "POST /phone/folders": { do: "folder_new", body },
    "POST /phone/agents/move": { do: "move", body },
    "POST /phone/sessions/label": { do: "label", body },
    "POST /phone/sessions/keep": { do: "keep", body },
    "POST /phone/sessions/archive": { do: "archive", body },
  };
  const [, schedule, act, server] = /^(?:GET|POST) \/phone\/agent-schedules(?:\/([\w-]+)(\/act)?)?(?:\?server_id=(.+))?$/.exec(route) ?? [];
  if (route.startsWith("GET /phone/agent-schedules")) {
    const of = server ? { server_id: decodeURIComponent(server) } : {};
    return schedule ? { do: "agent_schedule", schedule, ...of } : { do: "agent_schedules", ...of };
  }
  const [, permission] = /^POST \/permissions\/([\w-]+)\/deny$/.exec(route) ?? [];
  if (permission) return { do: "permission_deny", permission, body };
  if (schedule && act) return { do: "schedule_act", schedule, body };
  const [, folder, remove] = /^POST \/phone\/folders\/([^/]+)(\/delete)?$/.exec(route) ?? [];
  if (folder) return { do: remove ? "folder_delete" : "folder_change", folder: decodeURIComponent(folder), body };
  return reads[route] ?? null;
}
