// The agents in their folders, from an invented computer and hub through the whole core.
import { randomUUID } from "node:crypto";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { HubCall } from "../src/app/contract.ts";
import type { AgentRow, AgentsPart, Folder } from "../src/app/modules/sessions/agents-contract.ts";
import { Host, settled } from "./app/host.ts";
import type { FakeDaemon } from "./fake-daemon.ts";
import type { FakeHub } from "./fake-hub.ts";
import { invented } from "./invented.ts";

let daemon: FakeDaemon;
let hub: FakeHub;
let host: Host;

beforeEach(async () => {
  ({ daemon, hub } = await invented());
});
afterEach(async () => {
  await daemon.stop();
});

async function open(saved: Record<string, string> = {}): Promise<void> {
  host = await Host.open({}, saved);
  // A host of an earlier test can still ask: not the hub of this one.
  const own = hub;
  host.services.hub = (ask) => own.call((ask as { call: HubCall }).call);
}
async function connected(saved: Record<string, string> = {}): Promise<void> {
  await open(saved);
  await connect();
}
async function connect(more: object = {}): Promise<void> {
  const command = { do: "connect", offer: daemon.offer, clientId: "test", ...more };
  await host.say({ do: "tell", module: "sessions", command });
  await vi.waitFor(() => expect(host.part("sessions", "sessions")?.current).toBe(true));
  expect(await act({ do: "agents" })).toMatchObject({ ok: true });
}
const act = (action: { do: string } & Record<string, unknown>) => host.act("sessions", action);
const part = (): AgentsPart => host.part("sessions", "agents");
const agent = (id: string): AgentRow => part().agents.find((a) => a.id === id)!;
const folder = (id: string | null): Folder => part().folders.find((f) => f.id === id)!;
const titles = (keys: string[]) => keys.map((key) => part().agents.find((a) => a.key === key)!.title);
const calls = (name: string) => hub.calls.filter((c) => c.do === name);
const at = { server: "srv_test" };

describe("agents in folders", () => {
  it("come only when asked for, and to a new window only when it asks", async () => {
    await open();
    expect(part()).toBeUndefined();
    expect(host.asked.filter((a) => a.module === "sessions")).toEqual([]);
    await connected();
    const { length } = host.shown;
    await host.do({ do: "attach", contract: 1 });
    daemon.agent("bike", { title: "Bike repair" });
    await vi.waitFor(() => expect(JSON.stringify(host.part("sessions", "sessions"))).toContain('"Bike repair"'));
    expect(host.shown.slice(length).filter((e: any) => e.type === "part" && e.part.type === "agents")).toEqual([]);
  });

  it("are shown as a tree with counts, states and what each waits for", async () => {
    await connected();
    expect(part()).toMatchObject({ current: true, loading: false, problem: null, foldersKnown: true, counts: { agents: 12, shown: 12, waiting: 3, working: 3, failed: 1, waitingHidden: 0 }, others: [] });
    expect(part().folders.map((f) => [f.depth, f.name, f.counts.agents, titles(f.agents)])).toEqual([
      [0, "House", 6, ["Heating schedule", "Heating bill tracker"]],
      [1, "Garden", 4, ["Planting planner", "Watering reminders"]],
      [2, "Seed library", 2, ["Seed catalogue", "Germination notes"]],
      [0, "Recipe site", 2, ["Recipe rewrites", "Recipe search"]],
      [0, "Trips", 2, ["Lviv itinerary", "Train ticket watch"]],
      [0, "No folder", 2, ["Photo archive sorter", "Bike repair guide"]],
    ]);
    expect(folder("seeds").names).toEqual(["House", "Garden", "Seed library"]);
    expect(agent("planting")).toMatchObject({ persistent: true, labels: ["autumn", "research"], can: ["move", "label", "keep", "persistent", "archive"] });
    expect(agent("planting").helpers.map((h) => [h.title, h.state.code, h.depth]).sort()).toEqual([["Bed layout", "idle", 1], ["Frost dates", "working", 1], ["Soil data", "done", 1]]);
    expect(agent("heating")).toMatchObject({ keep: true, state: { code: "waiting" }, line: "Which rooms should stay warm at night?", waiting: [{ request: "ask", agent: "heating", can: ["reply", "deny"] }] });
    expect(agent("search")).toMatchObject({ line: "Run a command: npm run reindex", waiting: [{ kind: { code: "permission" }, can: ["deny"] }] });
    expect(agent("photos").waiting).toMatchObject([{ kind: { code: "message" }, request: null, can: [] }]);
    expect(agent("watering").line).toBe("The weather service refused the request.");
    expect(part().overview.map((o) => [o.code, o.agents.length])).toEqual([["waiting", 3], ["working", 3], ["failed", 1], ["rest", 5]]);
    expect(part().hosts).toMatchObject([{ name: "Studio PC", here: true, state: { code: "running" }, waitingKnown: true }]);
  });

  it("shows an agent as waiting when a helper of it asks, and what was answered as gone at once", async () => {
    await connected();
    const ask = daemon.agents.get("heating")!.pendingPermissions;
    daemon.agent("frost", { pendingPermissions: ask });
    await vi.waitFor(() => expect(agent("planting").state.code).toBe("waiting"));
    expect(agent("planting").waiting).toMatchObject([{ agent: "frost", title: "Frost dates", path: "sessions/frost" }]);
    expect(agent("planting").helpers.find((h) => h.id === "frost")!.state.code).toBe("waiting");
    daemon.agent("frost", { pendingPermissions: [] });
    await vi.waitFor(() => expect(agent("planting").state.code).toBe("working"));
  });

  it("resolves the folder of a deleted id, and takes an unknown one for none", async () => {
    hub.moved = { old: "garden", older: "gone" };
    for (const [id, label] of [["bike", "old"], ["lviv", "older"], ["tickets", "never"]] as const) daemon.agent(id, { labels: { "ai-hub.folder": label } });
    await connected();
    expect(["bike", "lviv", "tickets"].map((id) => agent(id).folder)).toEqual(["garden", null, null]);
  });

  it("does not lose agents or folders whose parents lead in a circle", async () => {
    daemon.agent("bike", { labels: { "paseo.parent-agent-id": "photos" } });
    daemon.agent("photos", { labels: { "paseo.parent-agent-id": "bike" } });
    hub.folders.find((f) => f.id === "house")!.parent = "seeds";
    hub.folders.find((f) => f.id === "trips")!.parent = "gone";
    await connected();
    expect(part().counts.agents).toBe(11);
    expect(agent("bike").helpers.map((h) => h.id)).toEqual(["photos"]);
    expect(part().folders).toHaveLength(6);
    expect(folder("trips").parent).toBeNull();
  });
});

describe("the filter", () => {
  it("takes agents with one of the labels, tells what it hides, and is kept with the closed folders", async () => {
    await connected();
    await act({ do: "filter", labels: ["Autumn", "budget"], waiting: false });
    expect(part().agents.filter((a) => a.shown).map((a) => a.id).sort()).toEqual(["bill", "heating", "planting", "tickets"]);
    expect(part().counts).toMatchObject({ agents: 12, shown: 4, waitingHidden: 2 });
    expect(part().folders.filter((f) => f.shown).map((f) => f.id)).toEqual(["house", "garden", "trips"]);
    await act({ do: "filter", labels: [], waiting: true });
    expect(part().agents.filter((a) => a.shown).map((a) => a.id).sort()).toEqual(["heating", "photos", "search"]);
    await act({ do: "fold", row: folder("garden").key, open: false });
    await act({ do: "fold", row: agent("planting").key, open: true });
    const saved = { ...host.saved };
    await connected(saved);
    expect(part().filter).toEqual({ labels: [], waiting: true });
    expect([folder("garden").open, folder("house").open, agent("planting").open, agent("heating").open]).toEqual([false, true, true, false]);
  });

  it("takes agents in any of the states, together with the labels, and still tells who waits unseen", async () => {
    await connected();
    const shown = () => part().agents.filter((a) => a.shown).map((a) => a.state.code);
    await act({ do: "filter", labels: [], waiting: false, working: true, failed: true });
    expect(shown().sort()).toEqual(["failed", "working", "working", "working"]);
    expect(part().counts).toMatchObject({ shown: 4, waiting: 3, waitingHidden: 3 });
    // A label of the folder alone does not show it while a state is asked for.
    await act({ do: "filter", labels: ["build"], waiting: false, failed: true });
    expect(shown()).toEqual(["failed"]);
    expect(folder("recipes").shown).toBe(false);
    await act({ do: "filter", labels: [], waiting: true, failed: true });
    expect(shown().sort()).toEqual(["failed", "waiting", "waiting", "waiting"]);
    expect(part().counts.waitingHidden).toBe(0);
    await connected({ ...host.saved });
    expect(part().filter).toEqual({ labels: [], waiting: true, failed: true });
  });
});

describe("the colour of a folder", () => {
  it("stays when others are added, moved and deleted, and is null for no folder", async () => {
    await connected();
    const colours = () => Object.fromEntries(part().folders.map((f) => [f.id, f.colour]));
    const { house: _, null: none, ...before } = colours();
    expect(none).toBeNull();
    await act({ do: "folder_new", name: "Attic", request: "7b1f0c51-6a53-4a86-9a11-0d3f6d1c2b01" });
    await act({ do: "folder_change", folder: "garden", rev: folder("garden").rev, parent: null });
    await act({ do: "folder_delete", folder: "house", rev: folder("house").rev });
    expect(part().folders.map((f) => f.id)).not.toContain("house");
    expect(colours()).toMatchObject(before);
  });
});

describe("a change", () => {
  it("makes a folder once, also when it is tried again", async () => {
    await connected();
    const make = { do: "folder_new", name: "Balcony", parent: "house", labels: ["home"], directories: [{ server: "srv_test", path: "/work/balcony" }], request: randomUUID() };
    const first = await act(make);
    expect(first).toMatchObject({ ok: true, folder: "f1" });
    expect(folder("f1")).toMatchObject({ names: ["House", "Balcony"], directories: [{ server: "srv_test", path: "/work/balcony" }] });
    expect(await act(make)).toMatchObject({ ok: true, folder: "f1" });
    expect(hub.folders).toHaveLength(6);
  });

  it("renames, moves and deletes a folder, and shows it at once", async () => {
    await connected();
    expect(await act({ do: "folder_change", folder: "garden", rev: 1, name: "Big garden", parent: null })).toMatchObject({ ok: true });
    expect(folder("garden")).toMatchObject({ name: "Big garden", parent: null, rev: 2 });
    expect(calls("folder_change")[0]).toEqual({ do: "folder_change", folder: "garden", body: { rev: 1, name: "Big garden", parent: null } });
    expect(await act({ do: "folder_delete", folder: "garden", rev: 2 })).toMatchObject({ ok: true });
    expect(folder("garden")).toBeUndefined();
    expect(folder("seeds").parent).toBeNull();
    expect(agent("planting").folder).toBeNull();
  });

  it("does not show folders that were read before it", async () => {
    await connected();
    const old = hub.call({ do: "folders" });
    let late = true;
    hub.instead = (call) => (call.do === "folders" && late ? ((late = false), old) : undefined);
    const reading = act({ do: "agents" });
    await act({ do: "folder_change", folder: "trips", rev: 1, name: "Journeys" });
    await reading;
    await settled();
    expect(folder("trips").name).toBe("Journeys");
  });

  it("moves, labels and keeps an agent through the hub, with its computer", async () => {
    await connected();
    await act({ do: "move", ...at, agent: "bike", folder: "trips" });
    expect(agent("bike").folder).toBe("trips");
    await act({ do: "label", ...at, agent: "bike", add: ["spring"], remove: ["writing"] });
    await act({ do: "keep", ...at, agent: "bike", on: true });
    await act({ do: "persistent", ...at, agent: "bike", on: true });
    await vi.waitFor(() => expect(agent("bike")).toMatchObject({ folder: "trips", labels: ["spring"], keep: true, persistent: true }));
    await act({ do: "move", ...at, agent: "bike", folder: null });
    await vi.waitFor(() => expect(daemon.agents.get("bike")!.labels["ai-hub.folder"]).toBe(""));
    expect(agent("bike").folder).toBeNull();
    expect(calls("move")[0]).toMatchObject({ body: { server_id: "srv_test", agent_id: "bike", folder_id: "trips" } });
    expect(await act({ do: "label", ...at, agent: "bike", add: ["Keep"], remove: [] })).toMatchObject({ ok: false, problem: { code: "invalid" } });
    expect(calls("label")).toHaveLength(2);
  });

  it("archives an agent with its helpers, and says why when the hub does not", async () => {
    await connected();
    const archive = async (id: string) => {
      const { ok, problem, refusal } = (await act({ do: "archive", ...at, agent: id })) as any;
      return ok ? "done" : [problem.code, refusal?.reason];
    };
    expect(await archive("planting")).toEqual(["refused", "active: working now"]);
    daemon.agent("planting", { status: "idle", labels: { "ai-hub.folder": "garden" } });
    expect(await archive("planting")).toEqual(["refused", "active: part of an active session: Frost dates working now"]);
    expect(await archive("photos")).toEqual(["refused", "active: a kept message waits for your reply"]);
    daemon.agent("bill", { labels: { "ai-hub.keep": "manual" } });
    expect((await archive("bill"))[1]).toContain("manual cleanup only");
    expect(part().counts.agents).toBe(12);

    daemon.agent("frost", { status: "idle" });
    // Its open conversation stays: only the lists change.
    await host.do({ do: "go", path: "sessions/planting" });
    expect(await archive("planting")).toBe("done");
    await vi.waitFor(() => expect(part().counts.agents).toBe(11));
    expect(JSON.stringify(part())).not.toMatch(/Planting planner|Frost dates/);
    expect(host.shell().path).toBe("sessions/planting");
    expect(calls("archive").at(-1)).toEqual({ do: "archive", body: { server_id: "srv_test", ids: ["planting"] } });
    expect(await archive("planting")).toEqual(["agent_unknown", expect.any(String)]);

    // Ok without a word about this agent is no promise that it was done.
    hub.instead = (call) => (call.do === "archive" ? { status: 200, body: { ok: true, archived: [{ id: "other", title: "" }], refused: [] } } : undefined);
    expect(await archive("bike")).toEqual(["bad_answer", undefined]);
  });

  it("offers to archive only when the computer is known to do it", async () => {
    await connected();
    const { functions } = hub.hosts[0]!;
    for (const now of [functions.filter((f: string) => f !== "sessions.archive"), null]) {
      hub.hosts[0]!.functions = now;
      await act({ do: "agents" });
      expect(agent("bike").can).not.toContain("archive");
    }
  });

  it("tells each refusal with what is needed to act on it", async () => {
    await connected();
    hub.folder("other", "Garden");
    const refused = async (action: { do: string } & Record<string, unknown>) => {
      const { ok, problem, refusal } = (await act(action)) as any;
      expect(ok).toBe(false);
      return [problem.code, refusal];
    };
    const make = (name: string, parent: string | null) => ({ do: "folder_new", name, parent, request: randomUUID() });
    expect(await refused(make("garden", "house"))).toMatchObject(["name_taken", { folder: { id: "garden" } }]);
    expect(await refused(make("a/b", null))).toMatchObject(["invalid", { reason: expect.stringContaining("/") }]);
    expect(await refused(make("New", "nowhere"))).toMatchObject(["parent_unknown", {}]);
    expect(await refused({ do: "folder_change", folder: "trips", rev: 7, name: "Journeys" })).toMatchObject(["stale", { folder: { name: "Trips", rev: 1 } }]);
    expect(await refused({ do: "folder_change", folder: "house", rev: 1, parent: "seeds" })).toMatchObject(["cycle", {}]);
    expect(await refused({ do: "folder_delete", folder: "house", rev: 1 })).toMatchObject(["name_taken", { names: ["Garden"] }]);
    expect(await refused({ do: "move", ...at, agent: "frost", folder: "trips" })).toMatchObject(["agent_child", {}]);
    hub.moved = { old: "trips" };
    expect(await refused({ do: "move", ...at, agent: "bike", folder: "old" })).toMatchObject(["folder_deleted", { movedTo: "trips" }]);
    hub.hosts[0]!.state = "not_answering";
    expect(await refused({ do: "keep", ...at, agent: "bike", on: true })).toMatchObject(["server_offline", {}]);
    for (const [status, body, code] of [
      [409, { ok: false, error: "This one is the coordinator." }, "refused"],
      [409, { ok: false, code: "something_new", error: "No." }, "refused"],
      [401, {}, "refused"],
      [504, null, "no_answer"],
      [502, "<html>", "unreachable"],
      [200, { ok: false, error: "No." }, "refused"],
    ] as const) {
      hub.instead = (call) => (call.do === "keep" ? { status, body } : undefined);
      expect((await refused({ do: "keep", ...at, agent: "bike", on: true }))[0], `${status}`).toBe(code);
    }
  });
});

describe("to read only", () => {
  const changes = [
    { do: "folder_new", name: "Balcony", request: randomUUID() },
    { do: "folder_change", folder: "garden", rev: 1, name: "Big garden" },
    { do: "folder_delete", folder: "garden", rev: 1 },
    { do: "move", ...at, agent: "bike", folder: "trips" },
    { do: "label", ...at, agent: "bike", add: ["spring"], remove: [] },
    { do: "keep", ...at, agent: "bike", on: true },
    { do: "persistent", ...at, agent: "bike", on: true },
    { do: "archive", ...at, agent: "bike" },
  ];
  const onlyRead = (on: boolean): { do: string } & Record<string, unknown> => ({ do: "read_only", on });
  const refusals = async () => {
    for (const change of changes) expect(await act(change), change.do).toMatchObject({ ok: false, problem: { code: "refused" } });
    expect([...new Set(hub.calls.map((c) => c.do))].sort()).toEqual(["folders", "hosts", "waiting"]);
  };

  it("changes nothing at the hub and offers nothing, but reads, filters and folds", async () => {
    await open();
    await connect({ readOnly: true });
    expect(part()).toMatchObject({ readOnly: true, counts: { agents: 12, waiting: 3 } });
    expect(part().agents.flatMap((a) => [...a.can, ...a.waiting.flatMap((w) => w.can)])).toEqual([]);
    await refusals();
    for (const write of [{ do: "send", session: "bike", message: randomUUID(), text: "Go on" }, { do: "stop", session: "bike" }, { do: "deny", session: "bike", request: "r1" }])
      expect(await act(write), write.do).toMatchObject({ ok: false, problem: { code: "refused" } });
    expect(await act({ do: "filter", labels: [], waiting: true })).toMatchObject({ ok: true });
    expect(await act({ do: "fold", row: folder("garden").key, open: false })).toMatchObject({ ok: true });
    expect([part().counts.shown, folder("garden").open]).toEqual([3, false]);

    await connect();
    expect(part().readOnly).toBeUndefined();
    expect(agent("bike").can).toContain("keep");
    expect(await act({ do: "keep", ...at, agent: "bike", on: true })).toMatchObject({ ok: true });
  });

  it("holds for the hub also without a computer, when the host says so", async () => {
    await open();
    await host.say({ do: "tell", module: "sessions", command: onlyRead(true) });
    await act({ do: "agents" });
    expect(part()).toMatchObject({ readOnly: true, foldersKnown: true });
    await refusals();
    await host.say({ do: "tell", module: "sessions", command: onlyRead(false) });
    expect(part().readOnly).toBeUndefined();
    expect(await act(changes[1]!)).toMatchObject({ ok: true });
  });
});

describe("without a full answer", () => {
  it("shows the agents of a hub that cannot be read, and says why", async () => {
    await open();
    hub.instead = () => {
      throw "no_hub";
    };
    await connect();
    expect(part()).toMatchObject({ current: false, foldersKnown: false, problem: { code: "no_hub" }, counts: { agents: 12 } });
    expect(part().hosts).toMatchObject([{ server: "srv_test", state: { code: "unknown" }, actions: null, waitingKnown: false }]);
    expect(agent("bike").can).toEqual([]);
    expect(agent("heating").waiting).toHaveLength(1);
  });

  it("takes a hub without hosts for an older one, and still offers no action it does not know of", async () => {
    await open();
    hub.instead = (call) => (call.do === "hosts" ? { status: 404, body: {} } : undefined);
    await connect();
    expect(part()).toMatchObject({ current: true, problem: null, foldersKnown: true });
    expect(agent("bike").can).toEqual([]);
  });

  it("shows the last folders after a start without the hub and the computer, as not current", async () => {
    await connected();
    await vi.waitFor(() => expect(host.saved).toHaveProperty(["sessions/list"]), 10_000);
    const saved = { ...host.saved };
    await daemon.stop();
    await open(saved);
    host.services.hub = () => {
      throw "unreachable";
    };
    await act({ do: "agents" });
    expect(part()).toMatchObject({ current: false, foldersKnown: true, problem: { code: "unreachable" }, counts: { agents: 12 } });
    expect(folder("garden").counts.agents).toBe(4);
    expect(part().hosts[0]).toMatchObject({ state: { code: "unknown" }, waitingKnown: false });
    expect(part().agents.every((a) => a.waiting.every((w) => w.can.length === 0))).toBe(true);
  }, 15_000);

  it("keeps what waits elsewhere or on a computer that is not known, and does not call a silent one quiet", async () => {
    const item = (id: string, server_id: string | null, agent_id: string | null) => ({ id, kind: "sign_in", kind_label: "Sign-in", reason: `Sign in for ${id}`, opened_at: null, objective: null, agent_id, server_id, open: { where: "item", id, check: null, url: null } });
    hub.hosts.push({ server_id: "attic", name: null, home: false, state: "not_answering", problem: "paseo_not_connected", last_seen: null, functions: ["agents.move"] });
    hub.elsewhere.push({ server_id: "attic", agent_id: "bike", title: "Another one", root: "bike", items: [item("x1", "attic", "bike")] });
    hub.items.push(item("x2", null, null));
    await connected();
    expect(agent("bike").waiting).toEqual([]);
    expect(part().others.map((w) => [w.text, w.server, w.path])).toEqual([["Sign in for x2", null, null], ["Sign in for x1", "attic", null]]);
    expect(part().hosts[1]).toMatchObject({ name: "attic", here: false, state: { code: "not_answering" }, problem: { code: "not_connected" }, actions: ["move"], waitingKnown: false });
  });

  it("says that the connection is lost and since when, while the hub calls the computer running, until it is back", async () => {
    await connected();
    await host.do({ do: "go", path: "sessions" });
    const before = calls("hosts").length;
    const from = new Date().toISOString();
    await daemon.stop();
    await vi.waitFor(() => expect(part().current).toBe(false));
    expect(part().lost).toBeNull();
    await vi.waitFor(() => expect(part().lost).not.toBeNull(), 8_000);
    expect(part().lost!.since! >= from).toBe(true);
    expect(part()).toMatchObject({ counts: { agents: 12, working: 3 }, hosts: [{ here: true, state: { code: "running" }, problem: null }] });
    await settled();
    expect(calls("hosts")).toHaveLength(before + 1);
    await daemon.start();
    await vi.waitFor(() => expect(part()).toMatchObject({ current: true, lost: null }), 20_000);
    await vi.waitFor(() => expect(calls("hosts")).toHaveLength(before + 2), 8_000);
  }, 45_000);

  it("says after a start without the computer since when it is not current", async () => {
    await connected();
    await host.do({ do: "go", path: "sessions" });
    await vi.waitFor(() => expect(host.saved).toHaveProperty(["sessions/list"]), 10_000);
    await daemon.stop();
    await vi.waitFor(() => expect(part().current).toBe(false));
    const saved = { ...host.saved };
    await open(saved);
    const command = { do: "connect", offer: daemon.offer, clientId: "test" };
    await host.say({ do: "tell", module: "sessions", command });
    await act({ do: "agents" });
    expect(part()).toMatchObject({ lost: null, counts: { agents: 12 } });
    await vi.waitFor(() => expect(part().lost).toEqual({ since: saved["sessions/agents-heard"] }), 8_000);
    expect(part().lost!.since).not.toBeNull();
  }, 30_000);

  it("does not speak of a connection that comes back at once, and does not ask the hub for it", async () => {
    await connected();
    await host.do({ do: "go", path: "sessions" });
    const before = calls("hosts").length;
    await daemon.stop(true);
    await vi.waitFor(() => expect(part().current).toBe(false));
    await vi.waitFor(() => expect(part().current).toBe(true), 10_000);
    await new Promise((resolve) => setTimeout(resolve, 5_500));
    expect(host.shown.filter((e: any) => e.type === "part" && e.part.type === "agents" && e.part.lost)).toEqual([]);
    expect(calls("hosts")).toHaveLength(before);
  }, 30_000);

  it("leaves nothing behind when the computer is taken out", async () => {
    await connected();
    await act({ do: "filter", labels: ["autumn"], waiting: false });
    expect(host.saved).toHaveProperty(["sessions/agents"]);
    await host.say({ do: "tell", module: "sessions", command: { do: "forget" } });
    expect(Object.keys(host.saved).filter((key) => key.startsWith("sessions/"))).toEqual([]);
    expect(part()).toMatchObject({ foldersKnown: false, counts: { agents: 0 }, filter: { labels: [] } });
  });

});

describe("a request for a permission at the hub", () => {
  const waits = { id: "t1", request_id: "r1", check: "c1", title: "Leaf sorter", text: "npm publish" };
  /** The agent of a task at the hub, which asks for a permission. */
  async function asks(): Promise<void> {
    daemon.agent("leaf", {
      title: "Leaf sorter", status: "running", labels: { "ai-hub.task": "t1" },
      pendingPermissions: [{ id: "r1", provider: "claude", name: "Bash", kind: "tool", title: "Run a command", input: { command: "npm publish" } }],
    });
    hub.requests = [{ ...waits, id: "t2" }, { ...waits, request_id: "r2" }, waits];
    await connected();
  }
  const deny = (more: object = {}) => act({ do: "deny", session: "leaf", request: "r1", ...more });
  const refuse = (more: object = {}) => host.say({ do: "tell", module: "sessions", command: { do: "refuse", task: "t1", request: "r1", check: "c1", ...more } as { do: string } });
  const problem = (code: string) => ({ ok: false, problem: { code } });
  const denials = () => calls("permission_deny") as Extract<HubCall, { do: "permission_deny" }>[];
  const open = () => hub.requests.map((r) => `${r.id}/${r.request_id}`);
  const others = ["t2/r1", "t1/r2"];

  it("is refused with the check of the hub, once for two presses, and what waits is read again", async () => {
    await asks();
    expect(agent("leaf").waiting).toMatchObject([{ request: "r1", can: ["refuse"] }]);
    const read = calls("waiting").length;
    expect(await Promise.all([deny(), deny()])).toMatchObject([{ ok: true }, { ok: true }]);
    expect(denials()).toEqual([{ do: "permission_deny", permission: "t1", body: { request_id: expect.stringMatching(/^[0-9a-f-]{36}$/), permission_id: "r1", check: "c1" } }]);
    expect(open()).toEqual(others);
    await vi.waitFor(() => expect(calls("waiting").length).toBeGreaterThan(read));
    expect(await deny()).toMatchObject(problem("no_longer_open"));
    expect(denials()).toHaveLength(1);
  });

  it("is refused from the host's window only as it was shown there", async () => {
    await asks();
    expect(await refuse({ check: "c0" })).toMatchObject(problem("no_longer_open"));
    expect(open()).toHaveLength(3);
    expect(await refuse({ allow: true })).toMatchObject({ ok: false });
    expect(denials()).toHaveLength(1);
    expect(await refuse()).toMatchObject({ ok: true });
    expect(open()).toEqual(others);
    expect(await refuse({ task: "t9" })).toMatchObject(problem("no_longer_open"));
  });

  it("takes no reason, and never an answer that allows", async () => {
    await asks();
    expect(await deny({ note: "Not now" })).toMatchObject(problem("no_reason"));
    expect(await act({ do: "reply", session: "leaf", request: "r1", answers: {} })).toMatchObject(problem("use_hub"));
    expect(hub.calls.filter((c) => c.do === "inbox" || c.do === "permission_deny")).toEqual([]);
  });

  it("stays as it is with only read", async () => {
    await asks();
    await host.say({ do: "tell", module: "sessions", command: { do: "read_only", on: true } as { do: string } });
    expect(agent("leaf").waiting).toMatchObject([{ can: [] }]);
    expect(await deny()).toMatchObject(problem("refused"));
    expect(await refuse()).toMatchObject(problem("refused"));
    expect(calls("inbox")).toEqual([]);
    expect(denials()).toEqual([]);
  });

  it("is left to AI Hub when the hub cannot refuse it, and then not offered again", async () => {
    await asks();
    hub.hosts[0]!.functions = null;
    await act({ do: "agents" });
    hub.instead = (call) => (call.do === "permission_deny" ? { status: 404, body: {} } : undefined);
    expect(await deny()).toMatchObject(problem("use_hub"));
    expect(denials()).toHaveLength(1);
    await vi.waitFor(() => expect(agent("leaf").waiting).toMatchObject([{ can: [] }]));
  });

  it("is offered without a try only when the hub lists that it can refuse", async () => {
    await asks();
    hub.hosts[0]!.functions = ["agents.move"];
    await act({ do: "agents" });
    expect(agent("leaf").waiting).toMatchObject([{ can: [] }]);
    hub.hosts[0]!.functions = ["permissions.deny"];
    await act({ do: "agents" });
    expect(agent("leaf").waiting).toMatchObject([{ can: ["refuse"] }]);
    expect(denials()).toEqual([]);
  });

  it("of Claude Code is refused by the id of its entry alone", async () => {
    await asks();
    hub.requests.push({ kind: "claude_code", id: "t1", check: "c3", title: "Leaf sorter", text: "npm test" });
    expect(await refuse({ request: null, check: "c1" })).toMatchObject(problem("no_longer_open"));
    expect(await refuse({ request: null, check: "c3" })).toMatchObject({ ok: true });
    expect(denials().at(-1)!.body).toEqual({ request_id: expect.any(String), check: "c3" });
    expect(hub.requests).toHaveLength(3);
  });

  it.each(["lost", "unheard"] as const)("without an answer is given again as the same request: %s", async (how) => {
    await asks();
    hub.nextAct = how;
    expect(await deny()).toMatchObject({ ok: true });
    expect(denials()).toHaveLength(2);
    expect(denials()[1]).toEqual(denials()[0]);
    expect(open()).toEqual(others);
  });

  it("without any answer may have been done, and the next press is still the same request", async () => {
    await asks();
    hub.instead = (call) => (call.do === "permission_deny" ? { status: 504, body: null } : undefined);
    expect(await refuse()).toMatchObject(problem("no_answer"));
    expect(open()).toHaveLength(3);
    hub.instead = () => undefined;
    expect(await refuse()).toMatchObject({ ok: true });
    expect(new Set(denials().map((c) => JSON.stringify(c))).size).toBe(1);
    // Before anything was sent it cannot have been done.
    hub.instead = (call) => (call.do === "inbox" ? { status: 504, body: null } : undefined);
    expect(await deny()).toMatchObject(problem("unreachable"));
  });
});
