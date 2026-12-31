// The agents in the requester's folders. The sessions come from the connection to Paseo that the module has anyway; the
// folders, the computers and what waits are asked of the hub, and every change goes through it.
import * as z from "zod";
import { AppProblem, HubAnswer, type HubCall, type Trouble, trouble } from "../../contract.ts";
import type { Context, Done, Paseo } from "../../module.ts";
import { type AgentAction, type AgentsPart, Filter } from "./agents-contract.ts";
import { applied, archived, changed, type HubFolders, type HubHosts, type HubWaiting, idOf, readCheck, readFolders, readHosts, readWaiting } from "./hub.ts";
import { Refusing } from "./refusing.ts";
import { buildAgents, openByDefault, sameText } from "./tree.ts";

const VIEW = "agents-view";
const LAST = "agents";
const HEARD = "agents-heard";
/** When what waits in the sessions changes, the hub is asked again after this time, and at most this often. */
const SOON = 2_000;
const SELDOM = 20_000;
/** Older than this, it is read again when the app comes to the front. */
const OLD = 30_000;
/** A connection that comes back within this time is not worth a word. */
const GRACE = 5_000;
const OWN = ["keep", "persistent"];
/** After these the folders here are not those of the hub. */
const OTHERS_CHANGED = ["stale", "folder_unknown", "parent_unknown", "folder_deleted", "parent_deleted", "name_taken", "cycle"];

const View = z.object({ filter: Filter, folded: z.record(z.string(), z.boolean()) });
const Last = z.object({
  at: z.string().nullable(),
  server: z.string().nullable(),
  name: z.string().nullable(),
  folderOf: z.record(z.string(), z.string()),
  folders: z.unknown(),
  hosts: z.unknown(),
  waiting: z.unknown(),
});
const SOURCES = ["folders", "waiting", "hosts"] as const;
type Source = (typeof SOURCES)[number];

export class Agents {
  private readonly context: Context<AgentsPart>;
  private readonly paseo: () => Pick<Paseo, "listed">;
  /** Only an interface that asked for the part gets it. */
  private on = false;
  private inFront = false;
  private view: z.infer<typeof View> = { filter: { labels: [], waiting: false }, folded: {} };
  private server: string | null = null;
  private name: string | null = null;
  private folderOf = new Map<string, string>();
  /** Moved a moment ago, and Paseo has not said so yet. `was`: what it said before. */
  private readonly moved = new Map<string, { was: string | undefined; to: string | null }>();
  private folders: HubFolders | null = null;
  private hosts: HubHosts | null = null;
  private waiting: HubWaiting | null = null;
  private at: string | null = null;
  private readonly fresh = { folders: false, hosts: false, waiting: false };
  private readonly problems: Record<Source, Trouble | null> = { folders: null, waiting: null, hosts: null };
  /** Counts the changes made here: an answer from before one of them is too old. */
  private changes = 0;
  private reading: Promise<void> | null = null;
  private readAt = 0;
  private shown = "";
  private kept = "";
  /** What waited in the sessions when the hub was asked. */
  private asked = "";
  private timer: ReturnType<typeof setTimeout> | undefined;
  private online = false;
  /** No connection for longer than the grace, until the sessions are those of now again. */
  private lost = false;
  /** When the sessions were those of now. */
  private heard: string | null;
  private linkTimer: ReturnType<typeof setTimeout> | undefined;
  /** What the timer is for. */
  private linking: "lost" | "back" | null = null;
  /** What the host said of itself, and of its connection to the computer. */
  private readonly only = { host: false, computer: false };
  private readonly refusing = new Refusing(
    (call) => this.change(call),
    async (id, request) => readCheck(await this.ask({ do: "inbox" }), id, request),
  );

  constructor(context: Context<AgentsPart>, paseo: () => Pick<Paseo, "listed">) {
    this.context = context;
    this.paseo = paseo;
    const saved = context.saved();
    this.heard = saved[HEARD] ?? null;
    this.view = View.safeParse(parsed(saved[VIEW])).data ?? this.view;
    const { data } = Last.safeParse(parsed(saved[LAST]));
    if (!data) return;
    this.at = data.at;
    this.server = data.server;
    this.name = data.name;
    this.folderOf = new Map(Object.entries(data.folderOf));
    // What an earlier version kept in another form is read again.
    this.folders = readable(() => readFolders({ status: 200, body: data.folders }));
    this.hosts = readable(() => readHosts({ status: 200, body: { hosts: data.hosts } }));
    this.waiting = readable(() => readWaiting({ status: 200, body: data.waiting }));
  }

  /** A new window, or none: it gets nothing until it asks. */
  off(): void {
    this.on = false;
    this.shown = "";
    this.wait();
    this.unlink();
  }

  front(inFront: boolean): void {
    if (this.inFront === inFront) return;
    this.inFront = inFront;
    if (inFront) this.link();
    else {
      this.hear();
      if (this.linking === "lost") this.unlink();
    }
    if (!inFront) this.wait();
    else if (this.on && Date.now() - this.readAt > OLD) void this.load();
    else this.look();
  }

  connection(online: boolean): void {
    const cut = this.online && !online;
    this.online = online;
    if (!this.on) return;
    if (cut) this.hear(true);
    this.link();
  }

  /** With one of them only what is read reaches the hub, and nothing is offered. */
  readOnly(of: "host" | "computer", on: boolean): void {
    this.only[of] = on;
    this.show();
  }

  /** The computer is taken out of the app: nothing of it stays. */
  forget(): void {
    this.view = { filter: { labels: [], waiting: false }, folded: {} };
    this.server = this.name = this.at = this.heard = null;
    this.lost = false;
    this.unlink();
    this.folders = this.hosts = this.waiting = null;
    this.folderOf.clear();
    this.moved.clear();
    for (const source of SOURCES) this.fresh[source] = false;
    this.changes += 1;
    this.kept = "";
    this.context.save(VIEW, null);
    this.context.save(LAST, null);
    this.context.save(HEARD, null);
    this.show();
  }

  /** The sessions are others now. */
  sessions(): void {
    if (!this.on) return;
    this.hear();
    this.show();
    this.link();
    this.look();
  }

  async act(action: AgentAction): Promise<Done | void> {
    switch (action.do) {
      case "agents": {
        this.on = true;
        this.shown = "";
        this.hear();
        const read = this.load();
        this.link();
        return read;
      }
      case "filter":
        this.view.filter = {
          labels: action.labels.filter((l, i) => action.labels.findIndex((other) => sameText(other, l)) === i),
          waiting: action.waiting,
          ...(action.working ? { working: true } : {}),
          ...(action.failed ? { failed: true } : {}),
        };
        return this.keepView();
      case "fold":
        if (action.open === openByDefault(action.row)) delete this.view.folded[action.row];
        else this.view.folded[action.row] = action.open;
        return this.keepView();
      case "folder_new": {
        const { name, parent, request } = action;
        const body = await this.change({ do: "folder_new", body: { name, ...(parent === undefined ? {} : { parent }), ...detailsOf(action), request_id: request } });
        const folder = idOf(body);
        return folder === undefined ? undefined : { folder };
      }
      case "folder_change": {
        const { folder, rev, name, parent, order } = action;
        const body = { rev, ...(name === undefined ? {} : { name }), ...(parent === undefined ? {} : { parent }), ...(order === undefined ? {} : { order }), ...detailsOf(action) };
        await this.change({ do: "folder_change", folder, body });
        return;
      }
      case "folder_delete":
        await this.change({ do: "folder_delete", folder: action.folder, body: { rev: action.rev } });
        return;
      case "move": {
        const { server, agent, folder } = action;
        const was = this.folderOf.get(agent);
        await this.change({ do: "move", body: { server_id: server, agent_id: agent, folder_id: folder } });
        // Paseo often says it before the hub answers.
        if (server === this.server && this.folderOf.get(agent) === was) this.moved.set(agent, { was, to: folder });
        return this.show();
      }
      case "label": {
        const { server, agent, add, remove } = action;
        const own = [...add, ...remove].find((label) => OWN.some((o) => sameText(o, label.trim())));
        if (own) throw new AppProblem("invalid", "Not a label to set by hand.", { reason: `"${own.trim()}" has a switch of its own.` });
        if (add.length + remove.length > 0) await this.change({ do: "label", body: { server_id: server, session: agent, add, remove } });
        return;
      }
      case "keep":
        await this.change({ do: "keep", body: { server_id: action.server, id: action.agent, keep: action.on } });
        return;
      case "archive":
        return archived(await this.change({ do: "archive", body: { server_id: action.server, ids: [action.agent] } }), action.agent);
      case "persistent": {
        const label = ["persistent"];
        await this.change({ do: "label", body: { server_id: action.server, session: action.agent, add: action.on ? label : [], remove: action.on ? [] : label } });
      }
    }
  }

  get reads(): boolean {
    return this.only.host || this.only.computer;
  }

  /** Called before everything that changes something. */
  mayChange(): void {
    if (this.reads) throw new AppProblem("refused", "This connection may only read.");
  }

  /** A request for a permission of a task at the hub. */
  async refuse(task: string, request: string | null, check?: string): Promise<void> {
    this.mayChange();
    try {
      await this.refusing.refuse(task, request, check);
    } finally {
      if (this.on) void this.again("waiting");
    }
  }

  private async change(call: HubCall): Promise<unknown> {
    this.mayChange();
    try {
      const body = changed(await this.ask(call));
      if (call.do.startsWith("folder_")) {
        this.changes += 1;
        if (this.folders) this.folders = applied(this.folders, call.do, body);
        this.show();
        void this.again("folders");
      }
      return body;
    } catch (error) {
      if (error instanceof AppProblem && OTHERS_CHANGED.includes(error.code)) void this.again("folders");
      throw error;
    }
  }

  private async ask(call: HubCall): Promise<HubAnswer> {
    const { success, data } = HubAnswer.safeParse(await this.context.ask({ service: "hub", call }));
    if (!success) throw new AppProblem("bad_answer", "The host gave no answer of the hub.");
    return data;
  }

  /** Reads everything. The part says what could not be read. */
  private load(): Promise<void> {
    this.reading ??= Promise.all(SOURCES.map((source) => this.read(source))).then(() => {
      this.reading = null;
      this.readAt = Date.now();
      this.show();
    });
    this.show();
    return this.reading;
  }

  private async again(source: Source): Promise<void> {
    await this.read(source);
    this.show();
  }

  private async read(source: Source): Promise<void> {
    const { changes } = this;
    if (source === "waiting") this.asked = this.waitingNow();
    try {
      const answer = await this.ask({ do: source });
      if (changes !== this.changes) return await this.read(source);
      if (source === "folders") this.folders = readFolders(answer);
      else if (source === "waiting") this.waiting = readWaiting(answer);
      else this.hosts = readHosts(answer);
      this.fresh[source] = true;
      this.problems[source] = null;
      this.at = new Date().toISOString();
    } catch (error) {
      this.fresh[source] = false;
      this.problems[source] = trouble(error instanceof AppProblem ? error.code : "failed");
    }
  }

  /** The requests that are open in the sessions. */
  private waitingNow(): string {
    const { sessions } = this.paseo().listed();
    const open = sessions.flatMap(({ session: s }) => (s.waiting ? [`${s.id} ${s.requests.map((r) => r.id).join(" ")}`] : []));
    return open.sort().join("\n");
  }

  /** Something was answered, or waits newly: then the list of the hub is another one too. */
  private look(): void {
    if (this.timer || !this.on || !this.inFront || !this.paseo().listed().current || this.waitingNow() === this.asked) return;
    const later = (time: number, then: () => void) => {
      this.timer = setTimeout(() => {
        this.timer = undefined;
        then();
      }, time);
    };
    later(SOON, () => {
      void this.again("waiting");
      later(SELDOM, () => this.look());
    });
  }

  /** Keeps the time, to the minute: the list can change many times a second. */
  private hear(cut = false): void {
    if (!this.on || !(cut || this.paseo().listed().current)) return;
    const now = new Date().toISOString();
    if (!cut && this.heard?.slice(0, 16) === now.slice(0, 16)) return;
    this.heard = now;
    this.context.save(HEARD, now);
  }

  /** Says when the connection is lost, and asks the hub about the computers once then and once when it is back. */
  private link(): void {
    if (!this.on) return;
    const { current } = this.paseo().listed();
    if (current) {
      if (this.linking === "lost") this.unlink();
      if (!this.lost) return;
      this.lost = false;
      this.show();
      // The hub, too, needs a moment to find the computer again.
      return this.later("back");
    }
    if (this.online) return this.unlink();
    if (!this.lost && this.linking !== "lost" && this.inFront && this.server !== null) this.later("lost");
  }

  private later(what: "lost" | "back"): void {
    this.unlink();
    this.linking = what;
    this.linkTimer = setTimeout(() => {
      this.linking = null;
      if (what === "lost") this.lost = true;
      this.show();
      void this.again("hosts");
    }, GRACE);
  }

  private unlink(): void {
    clearTimeout(this.linkTimer);
    this.linking = null;
  }

  private wait(): void {
    clearTimeout(this.timer);
    this.timer = undefined;
  }

  private keepView(): void {
    this.context.save(VIEW, JSON.stringify(this.view));
    this.show();
  }

  private show(): void {
    if (!this.on) return;
    const { computer, current, sessions } = this.paseo().listed();
    if (computer) {
      this.server = computer.server;
      this.name = computer.name ?? this.name;
    }
    if (current) {
      this.folderOf = new Map(sessions.flatMap(({ session, folder }) => (folder ? [[session.id, folder]] : [])));
      for (const [id, { was }] of this.moved) if (this.folderOf.get(id) !== was) this.moved.delete(id);
    }
    const folderOf = new Map(this.folderOf);
    for (const [id, { to }] of this.moved) {
      if (to === null) folderOf.delete(id);
      else folderOf.set(id, to);
    }
    const { server, name, at, folders, hosts, waiting } = this;
    const last = JSON.stringify({ at, server, name, folderOf: Object.fromEntries(folderOf), folders, hosts, waiting } satisfies z.infer<typeof Last>);
    if (at !== null && last !== this.kept) {
      this.kept = last;
      this.context.save(LAST, last);
    }
    const part = buildAgents({
      server,
      name,
      at,
      folders,
      hosts,
      waiting,
      folderOf,
      current,
      sessions: sessions.map((s) => s.session),
      fresh: this.fresh,
      lost: this.lost ? { since: this.heard } : null,
      readOnly: this.reads,
      refuses: this.hosts?.find((h) => h.server_id === server)?.functions?.includes("permissions.deny") ?? !this.refusing.missing,
      loading: this.reading !== null,
      problem: SOURCES.map((source) => this.problems[source]).find((p) => p !== null) ?? null,
      ...this.view,
    });
    const text = JSON.stringify(part);
    if (text === this.shown) return;
    this.shown = text;
    this.context.show(part);
  }
}

function detailsOf({ labels, directories }: Pick<Extract<AgentAction, { do: "folder_new" }>, "labels" | "directories">) {
  return {
    ...(labels ? { labels } : {}),
    ...(directories ? { directories: Object.fromEntries(directories.map((d) => [d.server, d.path])) } : {}),
  };
}

function readable<T>(read: () => T): T | null {
  try {
    return read();
  } catch {
    return null;
  }
}

function parsed(text: string | undefined): unknown {
  try {
    return JSON.parse(text ?? "null");
  } catch {
    return null;
  }
}
