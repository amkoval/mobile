import { readdirSync, readFileSync } from "node:fs";
import { afterEach, describe, expect, it, vi } from "vitest";
import type { Definition } from "../src/app/module.ts";
import { type Ask, messages } from "../src/app/contract.ts";
import { MODULES } from "../src/app/registry.ts";
import { appSchema } from "../src/app/schema.ts";
import { FakePaseo, Host, settled } from "./app/host.ts";
import { log, notes } from "./app/notes/module.ts";
import { readObjectives } from "../src/app/modules/dashboard/source.ts";
import { objectives } from "./app/objectives.ts";
import { FakeDaemon } from "./fake-daemon.ts";

const read = (name: string) => JSON.parse(readFileSync(new URL(`../contract/app/${name}`, import.meta.url), "utf8"));
const hosts: Host[] = [];
let paseo: FakePaseo;
afterEach(async () => {
  for (const host of hosts.splice(0)) await host.say({ do: "stop" });
  vi.useRealTimers();
  log.length = 0;
});

const fake = { paseo: (...[emit]: ConstructorParameters<typeof FakePaseo>) => (paseo = new FakePaseo(emit)) };
async function open(modules: readonly Definition[] = MODULES, saved?: Record<string, string>, platform?: "android"): Promise<Host> {
  const host = await Host.open({ ...fake, modules }, saved, platform);
  hosts.push(host);
  return host;
}
const at = (host: Host) => [host.shell().path, host.shell().back];

describe("app contract", () => {
  it("has a schema file that matches the code and joins the session contract", () => {
    expect(read("v1.schema.json"), "run `pnpm run schema`").toEqual(JSON.parse(JSON.stringify(appSchema(MODULES))));
    const session = read("../v1.schema.json").$defs;
    const { $defs } = read("v1.schema.json");
    const refs = JSON.stringify($defs).match(/"\$ref":"[^"]+"/g)!.map((r) => r.slice(8, -1));
    for (const ref of refs) expect(Object.keys(ref.startsWith("#") ? $defs : session), ref).toContain(ref.split("/").at(-1));
    expect(refs).toContain("../v1.schema.json#/$defs/Row");
  });

  it("takes its examples, and refuses those that must not exist", () => {
    const schemas = messages(MODULES);
    const examples = read("examples.json");
    for (const name of ["AppCommand", "AppEvent", "HostCommand", "HostEvent"] as const) {
      for (const one of examples[name]) expect(schemas[name].safeParse(one).error, JSON.stringify(one)).toBeUndefined();
      for (const one of examples.refused[name]) expect(schemas[name].safeParse(one).success, JSON.stringify(one)).toBe(false);
    }
  });

  it("gives an interface no word to allow, and asks the host for nothing that allows, runs or gives a key", () => {
    const { $defs } = read("v1.schema.json");
    const fields = (value: unknown): string[] => {
      if (Array.isArray(value)) return value.flatMap(fields);
      if (typeof value !== "object" || value === null) return [];
      return Object.entries(value).flatMap(([key, inner]) => [...(key === "properties" ? Object.keys(inner as object) : []), ...fields(inner)]);
    };
    const words = [$defs.AppCommand, $defs.DashboardAction, $defs.SessionsAction, $defs.Ask, $defs.HubCall, $defs.SourceCall].flatMap(fields);
    expect(words).toContain("note");
    for (const word of ["allow", "decision", "password", "offer", "payload", "signature", "key", "command", "again"]) expect(words).not.toContain(word);
    const services = $defs.Ask.oneOf.map((one: any) => one.properties.service.const);
    expect(services.sort()).toEqual(["dictation", "hub", "inbox", "interface", "link", "microphone", "objectives", "permission", "review", "schedules", "source", "workspaces"]);
  });

  it("does not let an interface speak as the host", async () => {
    const host = await open();
    await host.do({ do: "switch", module: "sessions" });
    for (const message of [
      { do: "tell", module: "sessions", command: { do: "answer", session: "b", request: "tool", allow: true } },
      { do: "act", module: "sessions", action: { do: "answer", session: "b", request: "tool", allow: true } },
      { do: "act", module: "sessions", action: { do: "deny", session: "b", request: "tool", allow: true } },
      { do: "answer", ask: "ask1", ok: true },
    ]) {
      expect(await host.raw({ id: "x", ...message })).toMatchObject({ ok: false, problem: { code: "bad_command" } });
    }
    expect(paseo.got.filter((c) => c.do === "answer")).toEqual([]);
  });
});

describe("the way through the app", () => {
  it("is the same talk each time: dashboard, filter, objective, session, back", async () => {
    const host = await open();
    await host.act("dashboard", { do: "filter", who: "you", state: null });
    const [row] = host.part("dashboard", "list").objectives;
    await host.do({ do: "go", path: row.path });
    await host.do({ do: "go", path: host.part("dashboard", "objective").objective.sessions[0].path });
    await settled();
    expect(at(host)).toEqual(["sessions/a", true]);
    for (const place of ["dashboard/website", "dashboard"]) {
      await host.do({ do: "back" });
      expect(host.shell().path).toBe(place);
    }
    expect(host.shell().back).toBe(false);
    expect(host.part("dashboard", "list").filter.who).toBe("you");
    // For the other interface: it can hold its own messages against this file.
    const lines = `[\n${host.talk.map((line) => JSON.stringify(line)).join(",\n")}\n]\n`;
    await expect(lines).toMatchFileSnapshot("../contract/app/flow.json");
  });

  it("keeps the place of each module, and gives everything again to a new window and after a restart", async () => {
    const host = await open();
    await host.do({ do: "go", path: "dashboard/garden" });
    await host.do({ do: "go", path: "sessions/a" });
    await host.do({ do: "switch", module: "dashboard" });
    expect(at(host)).toEqual(["dashboard/garden", true]);
    await host.do({ do: "switch", module: "sessions" });
    expect(at(host)).toEqual(["sessions/a", true]);

    host.shown.length = 0;
    await host.do({ do: "attach", contract: 1 });
    expect(host.shown[0]).toMatchObject({ type: "shell", reset: true });
    expect(at(host)).toEqual(["sessions/a", true]);
    expect(host.part("sessions", "conversation")).toMatchObject({ reset: true, items: [{ seq: 1 }, { seq: 2 }] });
    expect(host.part("dashboard", "objective").objective.title).toBe("Garden");
    expect(host.part("sessions", "labels").states.running).toEqual(expect.any(String));

    const next = await open(MODULES, host.saved);
    expect(at(next)).toEqual(["sessions/a", true]);
    await next.do({ do: "switch", module: "dashboard" });
    expect(at(next)).toEqual(["dashboard/garden", true]);
  });

  it("starts on the dashboard, or on the place a host gives for a first visit", async () => {
    expect(at(await open())).toEqual(["dashboard", false]);
    // What the web page gives when nothing is kept.
    const web = await open(MODULES, { shell: JSON.stringify({ visits: ["sessions"], histories: {} }) });
    expect(at(web)).toEqual(["sessions", false]);
    expect(web.shell().modules.map((m) => m.id)).toEqual(["dashboard", "sessions"]);
  });

  it("goes back to where it came from in another module, also after a restart", async () => {
    let host = await open();
    const back = async (...places: string[]) => {
      for (const place of places) {
        await host.do({ do: "back" });
        expect(host.shell().path).toBe(place);
      }
    };
    await host.do({ do: "go", path: "sessions/b" });
    await host.do({ do: "go", path: "dashboard/website" });
    await host.do({ do: "go", path: "sessions/a" });
    await host.do({ do: "go", path: "sessions/b" });
    host = await open(MODULES, host.saved);
    await back("sessions/a", "dashboard/website", "sessions/b", "dashboard");
    expect(host.shell().back).toBe(false);

    // Its first screen ends the way too, and a module that was chosen by itself has its own.
    await host.do({ do: "go", path: "dashboard/website" });
    await host.do({ do: "go", path: "sessions/a" });
    await host.do({ do: "go", path: "sessions" });
    await back("dashboard/website");
    await host.do({ do: "go", path: "sessions/a" });
    await host.do({ do: "switch", module: "dashboard" });
    await host.do({ do: "switch", module: "sessions" });
    await back("sessions", "dashboard/website", "dashboard");

    // From a notification.
    await host.do({ do: "go", path: "dashboard/website" });
    await host.do({ do: "go", path: "sessions/a" });
    await host.say({ do: "open", path: "sessions/b" });
    await back("sessions", "dashboard/website");
  });

  it("refuses places that do not exist and stays where it is", async () => {
    const host = await open();
    for (const [path, code] of [["reminders", "no_module"], ["dashboard/a/b", "no_place"], ["sessions/%", "no_place"], ["sessions/", "no_place"]]) {
      expect(await host.do({ do: "go", path: path! }), path).toMatchObject({ ok: false, problem: { code } });
    }
    expect(await host.do({ do: "back" })).toMatchObject({ ok: false, problem: { code: "no_place" } });
    expect(at(host)).toEqual(["dashboard", false]);
  });
});

describe("modules", () => {
  it("appear by one entry, on their platforms, in an app that does not know them", async () => {
    const host = await open([...MODULES, notes]);
    expect(host.shell().modules.map((m) => m.id)).toEqual(["dashboard", "sessions", "notes"]);
    await host.do({ do: "go", path: "notes/n%2F1" });
    expect(host.shell()).toMatchObject({ route: "notes/:note", params: { note: "n/1" } });
    await host.act("notes", { do: "write", text: "milk" });
    expect(host.part("notes", "note")).toEqual({ type: "note", text: "milk" });
    expect(host.saved["notes/text"]).toBe("milk");

    const phone = await open([...MODULES, notes], {}, "android");
    expect(phone.shell().modules.map((m) => m.id)).toEqual(["dashboard", "sessions"]);
    expect(await phone.act("notes", { do: "write", text: "x" })).toMatchObject({ problem: { code: "no_module" } });
  });

  it("run only while they are in front, and see only what is theirs", async () => {
    const host = await open([...MODULES, notes], { "notes/text": "old", "dashboard/filter": "private" });
    expect(log).toEqual([]);
    await host.do({ do: "switch", module: "notes" });
    await host.say({ do: "window", shown: false });
    await host.say({ do: "window", shown: true });
    await host.do({ do: "switch", module: "dashboard" });
    await host.say({ do: "stop" });
    expect(log).toEqual(["create, sees text", "show notes", "hide", "show notes", "hide", "stop"]);
  });

  it("get the services they declared, and no other", async () => {
    const host = await open([...MODULES, notes]);
    for (const s of ["objectives", "inbox", "schedules", "workspaces", "link", "review", "interface", "permission", "microphone"] as const) host.services[s] = () => ({});
    host.asked.length = 0;
    const others: Ask[] = [
      { service: "objectives" },
      { service: "inbox" },
      { service: "schedules" },
      { service: "workspaces" },
      { service: "interface" },
      { service: "link", url: "https://example.org" },
      { service: "review", about: { where: "item", id: "q1" } },
      { service: "permission", permission: "notifications" },
      { service: "microphone", open: true },
    ];
    const refused = { ok: false, problem: { code: "not_declared" } };
    for (const ask of others) expect(await host.act("notes", { do: "use", ask }), ask.service).toMatchObject(refused);
    expect(await host.act("notes", { do: "sessions" })).toMatchObject(refused);
    expect(host.asked).toEqual([]);

    const microphone: Ask = { service: "permission", permission: "microphone" };
    expect(await host.act("notes", { do: "use", ask: microphone })).toMatchObject({ ok: true });
    expect(host.asked).toEqual([{ module: "notes", ask: microphone }]);

    const other = await open([...MODULES, { ...notes, services: [] }]);
    expect(await other.act("notes", { do: "write", text: "x" })).toMatchObject(refused);
  });

  it("do not take the others down, or tell what went wrong inside", async () => {
    const host = await open([...MODULES, notes]);
    expect(await host.act("notes", { do: "break" })).toMatchObject({ ok: false, problem: { code: "failed" } });
    expect(await host.do({ do: "go", path: "notes/bad" })).toMatchObject({ ok: true });
    expect(host.shown).toContainEqual(expect.objectContaining({ type: "trouble", module: "notes" }));
    expect(JSON.stringify(host.shown)).not.toContain("private text");
    expect(await host.do({ do: "back" })).toMatchObject({ ok: true });
  });

  it("reach nothing outside their folder but the module interface and the contracts", () => {
    const folder = new URL("../src/app/modules/", import.meta.url);
    const allowed = /^(zod|\.\/[\w-]+\.ts|\.\.\/\.\.\/(module|contract)\.ts|\.\.\/\.\.\/\.\.\/contract\.ts)$/;
    const wrong = (text: string) => [
      ...[...text.matchAll(/(?:from|import)\s*\(?\s*["'`]([^"'`]+)/g)].map((m) => m[1]!).filter((from) => !allowed.test(from)),
      ...(text.replace(/\/\/.*|\/\*[^]*?\*\//g, "").match(/\b(fetch|WebSocket|XMLHttpRequest|localStorage|indexedDB|process|globalThis|require)\b(?=[.(])/g) ?? []),
    ];
    const files = readdirSync(folder, { recursive: true, encoding: "utf8" }).filter((f) => f.endsWith(".ts"));
    expect(files.length).toBeGreaterThan(4);
    for (const file of files) expect(wrong(readFileSync(new URL(file.replaceAll("\\", "/"), folder), "utf8")), file).toEqual([]);
    expect(wrong('import { PaseoLink } from "../../../paseo.ts"; await import("../sessions/module.ts"); fetch("x"); new WebSocket("y")')).toHaveLength(4);
  });
});

describe("dashboard", () => {
  const rows = (host: Host) => host.part("dashboard", "list").objectives.map((o: any) => [o.id, o.state.label, o.who.label]);

  it("shows every objective with its state and who has to act", async () => {
    const host = await open();
    expect(rows(host)).toEqual([
      ["website", "Active", "Waiting for you"],
      ["archive", "Active", "Agent working"],
      ["printer", "Unknown", "Waiting on something else"],
      ["garden", "Planned", "Nobody has to act"],
    ]);
    const list = host.part("dashboard", "list");
    expect(list.unlinked.waiting).toHaveLength(4);
    expect(list.committedAt).toBe("2027-01-03T18:00:00.000Z");
    expect(list.objectives[0].waiting).toMatchObject([{ kind: { code: "question" }, session: "sessions/a", since: "2027-01-04T09:00:00.000Z", server: "s1", agent: "a", title: "Build the pages", request: null }]);
    expect(list.objectives[0].sessions[0].server).toBe("s1");
    expect(list.unlinked.waiting.map((w: any) => [w.agent, w.title, w.request])).toEqual([[null, null, null], ["b", null, null], ["b", null, "r1"], ["b", null, "r2"]]);
    expect(list.objectives[1].main.why).toEqual({ code: "gone", label: expect.stringContaining("Choose another") });
    const failed = objectives();
    Object.assign(failed.objectives[1]!.main!, { why: "error" });
    expect(readObjectives(failed).objectives[1]!.main).toMatchObject({ why: { code: "error" }, path: `sessions/${failed.objectives[1]!.main!.agent_id}` });
    expect(list.objectives.map((o: any) => o.main && [o.main.state.code, o.main.path])).toEqual([
      ["assigned", "sessions/a"], ["unavailable", null], ["unassigned", null], null,
    ]);
    expect(list.objectives[2].outside).toMatchObject([{ kind: { code: "outside" }, reason: "The spare part" }]);
    await host.act("dashboard", { do: "filter", who: null, state: "planned" });
    expect(rows(host)).toHaveLength(1);

    // The last item closes: the label goes, and the filter is kept.
    host.services.objectives = () => {
      const now = objectives();
      now.objectives[1]!.items = [];
      now.objectives[1]!.acting = null;
      now.stale = true;
      return now;
    };
    await host.act("dashboard", { do: "filter", who: "you", state: null });
    expect(await host.act("dashboard", { do: "reload" })).toMatchObject({ ok: true });
    expect(rows(host)).toEqual([]);
    expect(host.part("dashboard", "list")).toMatchObject({ current: true, stale: true });
    expect((await open(MODULES, host.saved)).part("dashboard", "list").filter).toEqual({ who: "you", state: null });
  });

  it("keeps what it read when the hub cannot be read, and says so", async () => {
    const { saved } = await open();
    for (const [services, code] of [[{}, "unavailable"], [{ objectives: () => ({ objectives: [{ path: "x" }] }) }, "bad_answer"]] as const) {
      const host = new Host(fake);
      hosts.push(host);
      host.services = services;
      await host.say({ do: "start", contract: 1, platform: "windows", saved: { ...saved } });
      await host.do({ do: "attach", contract: 1 });
      await host.say({ do: "window", shown: true });
      await settled();
      expect(host.part("dashboard", "list")).toMatchObject({ current: false, problem: { code }, total: 4 });
      expect(await host.act("dashboard", { do: "reload" })).toMatchObject({ ok: false, problem: { code } });
    }
  });

  it("does not take objectives that nobody has read for none", async () => {
    const { saved } = await open();
    const unread = () => ({ ...objectives(), at: null, stale: true, objectives_known: false, objectives_from: null, objectives: [], unlinked: objectives().unlinked.slice(1, 2) });
    for (const [before, total] of [[saved, 4], [{}, 0]] as const) {
      const host = new Host(fake);
      hosts.push(host);
      host.services = { objectives: unread };
      Object.assign(host.saved, before);
      await host.say({ do: "start", contract: 1, platform: "windows", saved: { ...before } });
      await host.do({ do: "attach", contract: 1 });
      await host.say({ do: "window", shown: true });
      await settled();
      const list = host.part("dashboard", "list");
      expect(list).toMatchObject({ current: false, stale: true, problem: { code: "objectives_unknown" }, total });
      expect(list.unlinked.waiting).toMatchObject([{ reason: "The photo service" }]);
      expect(host.saved["dashboard/objectives"]).toBe((before as Record<string, string>)["dashboard/objectives"]);
    }
  });

  it("reads again only while it is in front", async () => {
    vi.useFakeTimers({ toFake: ["setInterval", "clearInterval"] });
    const host = await open();
    const reads = () => host.asked.filter((a) => a.ask.service === "objectives").length;
    expect(reads()).toBe(1);
    await vi.advanceTimersByTimeAsync(60_000);
    expect(reads()).toBe(2);
    await host.do({ do: "switch", module: "sessions" });
    await vi.advanceTimersByTimeAsync(300_000);
    expect(reads()).toBe(2);
  });

  it("opens the host's window for the one thing that was meant, wherever it is kept", async () => {
    const host = await open();
    const { waiting } = host.part("dashboard", "list").unlinked;
    expect(await host.act("dashboard", { do: "review", item: waiting[0].id })).toMatchObject({ ok: false, problem: { code: "unavailable" } });
    host.asked.length = 0;
    host.services.review = () => ({ decision: "allow" });
    for (const { id } of waiting) {
      const result = await host.act("dashboard", { do: "review", item: id });
      expect(result).toEqual({ type: "result", id: result.id, ok: true });
    }
    expect(host.asked.map((a: any) => a.ask.about)).toEqual([
      { where: "inbox", id: "m1", requestId: null },
      { where: "item", id: "m1" },
      { where: "inbox", id: "t1", requestId: "r1" },
      { where: "inbox", id: "t1", requestId: "r2" },
    ]);
    expect(await host.act("dashboard", { do: "review", item: "m1" })).toMatchObject({ problem: { code: "not_found" } });
  });
});

describe("sessions", () => {
  it("answers questions, and leaves an allow to the host's window", async () => {
    const host = await open();
    host.services.review = host.services.link = () => null;
    const answers = () => paseo.got.filter((c) => c.do === "answer").map(({ id: _, do: __, ...rest }) => rest);
    await host.do({ do: "switch", module: "sessions" });
    expect(await host.act("sessions", { do: "reply", session: "b", request: "tool", answers: {} })).toMatchObject({ ok: false });
    expect(await host.act("sessions", { do: "reply", session: "b", request: "task", answers: { q: "x" } })).toMatchObject({ ok: false });
    expect(answers()).toEqual([]);
    await host.act("sessions", { do: "reply", session: "a", request: "ask", answers: { q: "this" } });
    await host.act("sessions", { do: "deny", session: "b", request: "tool", note: "no" });
    expect(answers()).toEqual([
      { session: "a", request: "ask", allow: true, answers: { q: "this" } },
      { session: "b", request: "tool", allow: false, note: "no" },
    ]);
    await host.act("sessions", { do: "review", session: "b", request: "tool" });
    await host.act("sessions", { do: "review", session: "b", request: "task" });
    expect(host.asked.filter((a) => a.ask.service === "review").map((a: any) => a.ask.about)).toEqual([
      { where: "session", session: "b", title: "Session b", request: expect.objectContaining({ id: "tool", body: "rm x" }) },
      { where: "inbox", id: "t1", requestId: "task" },
    ]);
    expect(await host.act("sessions", { do: "link", url: "file:///c:/x" })).toMatchObject({ problem: { code: "bad_command" } });
    expect(await host.act("sessions", { do: "link", url: "https://example.org" })).toMatchObject({ ok: true });
  });

  it("finds the coordinator, and does twice only what can be done twice", async () => {
    const host = await open();
    await host.do({ do: "go", path: "sessions/coordinator" });
    expect(host.part("sessions", "session").session).toBe("boss");
    const send = { do: "send", session: "boss", text: "hello", message: "8c5f7a52-6f0c-4b38-9f0e-0c9a4d3b1c11" };
    expect(await host.act("sessions", send, true)).toMatchObject({ ok: true });
    expect(paseo.got.at(-1)).toMatchObject({ do: "send", again: true });
    const sent = paseo.got.length;
    expect(await host.act("sessions", { do: "stop", session: "boss" }, true)).toMatchObject({ problem: { code: "interrupted" } });
    expect(await host.act("sessions", { ...send, message: undefined })).toMatchObject({ problem: { code: "bad_command" } });
    expect(paseo.got).toHaveLength(sent);
  });

  it("gives a new window no draft that was sent right after its last key", async () => {
    const daemon = await new FakeDaemon().start();
    try {
      daemon.agent("a", { title: "First" });
      const host = await Host.open();
      hosts.push(host);
      await host.do({ do: "go", path: "sessions/a" });
      await host.say({ do: "tell", module: "sessions", command: { do: "connect", url: daemon.url, clientId: "test" } as never });
      await vi.waitFor(() => expect(host.part("sessions", "draft")).toBeDefined());
      await Promise.all([
        host.act("sessions", { do: "draft", session: "a", text: "hello" }),
        host.act("sessions", { do: "send", session: "a", text: "hello", message: crypto.randomUUID() }),
      ]);
      await host.do({ do: "attach", contract: 1 });
      expect(host.part("sessions", "draft").text).toBe("");
    } finally {
      await daemon.stop();
    }
  });

  it("says that it is not connected when it starts without a computer", async () => {
    const host = await Host.open();
    hosts.push(host);
    await host.do({ do: "switch", module: "sessions" });
    expect(host.part("sessions", "connection")).toEqual({ type: "connection", status: { state: "off" } });
    expect(host.part("sessions", "sessions")).toBeUndefined();
  });

  it("never shows a window that it is not connected when it starts with a computer", async () => {
    const daemon = await new FakeDaemon().start();
    try {
      const host = new Host();
      hosts.push(host);
      // As the hosts do it: one after the other, without waiting for the results.
      void host.say({ do: "start", contract: 1, platform: "windows", saved: {} });
      void host.say({ do: "tell", module: "sessions", command: { do: "connect", url: daemon.url, clientId: "test" } as never });
      void host.do({ do: "attach", contract: 1 });
      await vi.waitFor(() => expect(host.part("sessions", "connection")?.status.state).toBe("online"));
      const states = host.shown.flatMap((e) => (e.type === "part" && (e.part as any).type === "connection" ? [(e.part as any).status.state] : []));
      expect(states).not.toContain("off");
    } finally {
      await daemon.stop();
    }
  });

  it("opens the conversation of its place when the computer comes, and writes to it", async () => {
    const daemon = await new FakeDaemon().start();
    try {
      daemon.agent("a", { title: "First" });
      daemon.say("a", { type: "assistant_message", text: "hello" });
      const host = await Host.open();
      hosts.push(host);
      await host.do({ do: "go", path: "sessions/a" });
      const connect = { do: "connect", url: daemon.url, clientId: "test" };
      expect(await host.say({ do: "tell", module: "sessions", command: connect as never })).toMatchObject({ ok: true });
      await vi.waitFor(() => expect(host.part("sessions", "conversation")).toMatchObject({ state: { sync: "live" }, items: [{ text: "hello" }] }));
      await vi.waitFor(() => expect(host.part("sessions", "session").row?.title).toBe("First"));
      await host.act("sessions", { do: "send", session: "a", text: "grüezi", message: crypto.randomUUID() });
      await vi.waitFor(() => expect(daemon.delivered).toMatchObject([{ agentId: "a", text: "grüezi" }]));
      expect(JSON.stringify([host.saved, host.shown])).not.toContain(daemon.url);
      await host.say({ do: "tell", module: "sessions", command: { do: "forget" } as never });
      expect(Object.keys(host.saved).filter((key) => key.startsWith("sessions/"))).toEqual([]);
      expect(host.saved.shell).toBeDefined();
    } finally {
      await daemon.stop();
    }
  });
});

describe("dictation", () => {
  const SOUND = Buffer.from([1, 0, 2, 0]).toString("base64");
  const daemons: FakeDaemon[] = [];
  afterEach(async () => {
    for (const daemon of daemons.splice(0)) await daemon.stop();
  });

  async function ready(dictation?: string, readOnly = false) {
    const daemon = await new FakeDaemon({ ...(dictation === undefined ? {} : { dictation }) }).start();
    daemons.push(daemon);
    for (const id of ["a", "b"]) daemon.agent(id);
    const host = await Host.open();
    hosts.push(host);
    host.services.microphone = () => ({});
    await host.do({ do: "go", path: "sessions/a" });
    await host.say({ do: "tell", module: "sessions", command: { do: "connect", url: daemon.url, clientId: "test", ...(readOnly ? { readOnly } : {}) } as never });
    await vi.waitFor(() => expect(host.part("sessions", "session")?.row?.title).toBe("a"));
    return { daemon, host };
  }
  const tell = (host: Host, command: object) => host.say({ do: "tell", module: "sessions", command: command as never });
  const state = (host: Host) => host.part("sessions", "dictation")?.state;
  const listening = (host: Host) => vi.waitFor(() => expect(state(host)).toBe("listening"));
  const microphone = (host: Host) => host.asked.flatMap(({ ask }) => (ask.service === "microphone" ? [ask.open] : []));
  const start = async (host: Host) => {
    // In an object: a promise would be waited for.
    const result = host.act("sessions", { do: "dictate", session: "a" });
    await listening(host);
    return { result };
  };

  it("gives the text to the session where it was started, and sends and answers nothing", async () => {
    const { daemon, host } = await ready("Yes, allow it.");
    daemon.agent("a", { pendingPermissions: [{ id: "r1", provider: "claude", name: "Bash", kind: "tool", title: "Run", input: { command: "ls" } }] });
    const { result } = (await start(host));
    await tell(host, { do: "sound", audio: SOUND });
    await tell(host, { do: "sound", audio: SOUND });
    await vi.waitFor(() => expect(host.part("sessions", "dictation").text).toBe("Yes, allow"));
    await host.do({ do: "go", path: "sessions/b" });
    await host.do({ do: "switch", module: "dashboard" });
    expect(await host.act("sessions", { do: "dictate", session: "b" })).toMatchObject({ problem: { code: "bad_command" } });
    await host.act("sessions", { do: "dictated" });
    expect(await result).toMatchObject({ ok: true, text: "Yes, allow it." });
    expect(host.part("sessions", "dictation")).toEqual({ type: "dictation", session: "a", state: "off", text: "" });
    expect(microphone(host)).toEqual([true, false]);
    expect(daemon.asked("dictation_stream_chunk").map((r) => [r.seq, r.audio])).toEqual([[0, SOUND], [1, SOUND]]);
    expect(daemon.asked("dictation_stream_finish")).toMatchObject([{ finalSeq: 1 }]);
    expect([...daemon.asked("agent_permission_response"), ...daemon.asked("send_agent_message_request")]).toEqual([]);
    expect(JSON.stringify([host.saved, host.shown])).not.toContain(SOUND);
  });

  it("drops what was said, closes the microphone, and can start again", async () => {
    const { daemon, host } = await ready("hello");
    const { result } = (await start(host));
    await tell(host, { do: "sound", audio: SOUND });
    await host.act("sessions", { do: "undictate" });
    expect(await result).toMatchObject({ ok: true, text: "" });
    expect(daemon.asked("dictation_stream_finish")).toEqual([]);
    await vi.waitFor(() => expect(daemon.asked("dictation_stream_cancel")).toHaveLength(1));
    const again = (await start(host)).result;
    await tell(host, { do: "sound", audio: SOUND });
    await tell(host, { do: "silent" });
    expect(await again).toMatchObject({ ok: true, text: "hello" });
    expect(microphone(host)).toEqual([true, false, true, false]);
  });

  it("does not leave a microphone open that opens after the end", async () => {
    const { host } = await ready("hello");
    let open: (() => void) | undefined;
    const asked = new Promise<void>((resolve) => {
      host.services.microphone = () => {
        resolve();
        return {};
      };
    });
    const handle = host.core.handle.bind(host.core);
    host.core.handle = (input: any) => {
      if (input.do !== "answer" || open || microphone(host).length === 0) return handle(input);
      return new Promise((resolve) => (open = () => resolve(handle(input))));
    };
    const result = host.act("sessions", { do: "dictate", session: "a" });
    await asked;
    await settled();
    await host.act("sessions", { do: "undictate" });
    expect(await result).toMatchObject({ ok: true, text: "" });
    expect(microphone(host)).toEqual([true]);
    open!();
    await settled();
    expect(microphone(host)).toEqual([true, false]);
    expect(state(host)).toBe("off");
  });

  it("keeps what was understood when the connection is lost", async () => {
    const { daemon, host } = await ready("hello world");
    const { result } = (await start(host));
    await tell(host, { do: "sound", audio: SOUND });
    await vi.waitFor(() => expect(host.part("sessions", "dictation").text).toBe("hello"));
    await daemon.stop();
    expect(await result).toMatchObject({ ok: true, text: "hello" });
    expect(host.shown.findLast((e) => e.type === "trouble")).toMatchObject({ problem: { code: "not_connected" } });
    expect(microphone(host)).toEqual([true, false]);
    expect(await host.act("sessions", { do: "dictate", session: "a" })).toMatchObject({ problem: { code: "not_connected" } });
  });

  it("says why there is no text", async () => {
    const dictate = (host: Host) => host.act("sessions", { do: "dictate", session: "a" });
    const { host } = await ready("   ");
    let result = dictate(host);
    await listening(host);
    await tell(host, { do: "sound", audio: SOUND });
    await host.act("sessions", { do: "dictated" });
    expect(await result).toMatchObject({ problem: { code: "no_words" } });

    result = dictate(host);
    await listening(host);
    for (let second = 0; second < 3; second++) await tell(host, { do: "sound", audio: Buffer.alloc(32_000).toString("base64") });
    expect(await result).toMatchObject({ problem: { code: "no_sound" } });

    delete host.services.microphone;
    expect(await dictate(host)).toMatchObject({ problem: { code: "no_microphone" } });

    for (const { host } of [await ready(), await ready("hello", true)]) {
      expect(await dictate(host)).toMatchObject({ problem: { code: "no_dictation" } });
      expect(microphone(host)).toEqual([]);
      expect(state(host)).toBe("off");
    }
  });

  it("does not let Paseo load anything while the host has too little memory", async () => {
    const { daemon, host } = await ready("hello");
    host.services.dictation = () => {
      throw "low_memory";
    };
    expect(await host.act("sessions", { do: "dictate", session: "a" })).toMatchObject({ problem: { code: "low_memory" } });
    expect(daemon.asked("dictation_stream_start")).toEqual([]);
    expect(microphone(host)).toEqual([]);
    expect(state(host)).toBe("off");

    host.services.dictation = () => ({});
    const { result } = await start(host);
    await tell(host, { do: "sound", audio: SOUND });
    await host.act("sessions", { do: "dictated" });
    expect(await result).toMatchObject({ ok: true, text: "hello" });
  });

  it("can be dropped while the host still looks whether it can take one", async () => {
    const { daemon, host } = await ready("hello");
    const handle = host.core.handle.bind(host.core);
    host.core.handle = async (input: any) => (input.do === "answer" ? undefined : handle(input)) as never;
    const result = host.act("sessions", { do: "dictate", session: "a" });
    await settled();
    expect(host.asked.at(-1)?.ask).toEqual({ service: "dictation" });
    await host.act("sessions", { do: "undictate" });
    expect(await result).toMatchObject({ ok: true, text: "" });
    expect(daemon.asked("dictation_stream_start")).toEqual([]);
    expect(state(host)).toBe("off");
  });

  it("ends by itself after five minutes, and is not repeated after a crash", async () => {
    const { host } = await ready("hello");
    expect(await host.act("sessions", { do: "dictate", session: "a" }, true)).toMatchObject({ problem: { code: "interrupted" } });
    vi.useFakeTimers({ toFake: ["setTimeout", "clearTimeout"] });
    const result = host.act("sessions", { do: "dictate", session: "a" });
    while (state(host) !== "listening") await settled();
    await tell(host, { do: "sound", audio: SOUND });
    await vi.advanceTimersByTimeAsync(5 * 60_000);
    expect(await result).toMatchObject({ ok: true, text: "hello" });
  });
});
