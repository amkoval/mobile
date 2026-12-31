// The schedules of the agents and of the hub in one list, from an invented computer and hub through the whole core.
import { afterEach, describe, expect, it, vi } from "vitest";
import type { HubCall } from "../src/app/contract.ts";
import { cronInWords, everyInWords, hubRuleInWords } from "../src/app/modules/sessions/schedule-rules.ts";
import type { Schedule, SchedulePart, SchedulesPart } from "../src/app/modules/sessions/schedules-contract.ts";
import { Host } from "./app/host.ts";
import { FakeDaemon } from "./fake-daemon.ts";
import { FakeHub } from "./fake-hub.ts";

const SOIL = "5b0c1d6e-0000-4000-8000-000000000001";
const at = (hour: number) => `2026-01-01T${String(hour).padStart(2, "0")}:00:00.000Z`;
const run = (id: string, hour: number, status: string, more: object = {}) => ({ id, started_at: at(hour), ended_at: status === "running" ? null : at(hour), status, agent_id: null, text: null, ...more });
const HUB = [
  { id: "bins", kind: "reminder", title: "Put the bins out", text: "The green one.", state: "active", when: "weekly", rule: { type: "weekly", days: ["tue"], at: ["19:30"] }, zone: "Europe/Kyiv", next_at: at(9) },
  { id: "blinds", kind: "home", title: "Close the blinds", text: "All of them.", state: "active", when: "every day at 21:00", next_at: at(20) },
];

let daemon: FakeDaemon;
let hub: FakeHub;
let host: Host;
afterEach(() => daemon.stop());

/** On the list of the schedules, connected. */
async function open({ connect = {}, before = () => {} }: { connect?: object | null; before?: () => void } = {}): Promise<void> {
  daemon = await new FakeDaemon().start();
  daemon.agent(SOIL, { title: "Soil data" });
  hub = new FakeHub(daemon);
  hub.schedules = HUB;
  hub.schedule("soil", { name: "Soil sensor check", does: "wakes", agent_id: SOIL, next_run_at: at(12), last_run_at: at(8), runs: [run("r1", 7, "failed"), run("r2", 8, "succeeded", { text: "## All is\n well." })] });
  hub.schedule("seeds", { name: null, prompt: "Count the seeds\nand write it down.", next_run_at: at(10) });
  hub.schedule("prices", { name: "Tool prices", status: "paused", next_run_at: null, last_run_at: at(6), runs: [run("p1", 6, "failed", { text: "The shop did not answer." })] });
  before();
  host = await Host.open();
  host.services.hub = async (ask) => hub.call((ask as { call: HubCall }).call);
  if (connect) {
    await tell({ do: "connect", url: daemon.url, clientId: "test", ...connect });
    await vi.waitFor(() => expect(host.part("sessions", "sessions")?.current).toBe(true));
  }
  await host.do({ do: "go", path: "sessions/schedules" });
  await vi.waitFor(() => expect(list()).toMatchObject({ loading: false }));
}
const tell = (command: object) => host.say({ do: "tell", module: "sessions", command } as Parameters<Host["say"]>[0]);
const act = (action: { do: string } & Record<string, unknown>) => host.act("sessions", action);
const list = (): SchedulesPart => host.part("sessions", "schedules");
const one = (): SchedulePart => host.part("sessions", "schedule");
const row = (id: string): Schedule => list().schedules.find((s) => s.id === id)!;
const filled = () => vi.waitFor(() => expect([row("soil").last?.state?.code, row("prices").last?.state?.code, row("seeds").last]).toEqual(["succeeded", "failed", null]));
const sent = <N extends HubCall["do"]>(what: N) => hub.calls.filter((c): c is Extract<HubCall, { do: N }> => c.do === what);
const refused = (code: string) => ({ ok: false, problem: { code } });
const refuse = (what: HubCall["do"], status: number, body: unknown) => {
  hub.instead = (call) => (call.do === what ? { status, body } : undefined);
};

describe("schedules", () => {
  it("come in one list, the next run first, before their last runs are read", async () => {
    await open();
    const first = host.shown.flatMap((e: any) => (e.part?.type === "schedules" && e.part.schedules.some((s: Schedule) => s.id === "soil") ? [e.part as SchedulesPart] : []))[0]!;
    expect(first.schedules.find((s) => s.id === "soil")!.last).toEqual({ known: true, at: at(8), state: null });
    expect(first.schedules.find((s) => s.id === "seeds")!.title).toBe("Count the seeds and write it down.");
    await filled();
    expect(list().schedules.map((s) => [s.title, s.does.code, s.next])).toEqual([
      ["Put the bins out", "reminds", at(9)], ["Count the seeds and write it down.", "starts", at(10)], ["Soil sensor check", "wakes", at(12)], ["Close the blinds", "home", at(20)], ["Tool prices", "starts", null],
    ]);
    expect(row("soil")).toMatchObject({ rule: "Every hour", can: ["run_now", "pause"], agent: { path: `sessions/${SOIL}`, title: "Soil data" }, runNote: null });
    expect(row("prices").can).toEqual(["run_now", "resume"]);
    expect(row("seeds").last).toBeNull();
    expect(row("bins")).toMatchObject({ can: [], rule: "Every Tuesday at 19:30", last: { known: false } });
    expect(await act({ do: "pause", id: "bins" })).toMatchObject(refused("refused"));
    expect(await act({ do: "schedules_filter", source: null, does: null, state: "failed" })).toMatchObject({ ok: true });
    expect(list().schedules.map((s) => s.id)).toEqual(["prices"]);
    expect(list()).toMatchObject({ total: 5, choices: { state: [{ count: 4 }, { count: 1 }, { count: 1 }, { count: 0 }] } });
  });

  it("are read but not changed with \"Only read\"", async () => {
    await open({ connect: { readOnly: true } });
    await filled();
    expect(list()).toMatchObject({ readOnly: true, total: 5, sources: [{ why: null, current: true }, { current: true }] });
    expect(list().schedules.flatMap((s) => s.can)).toEqual([]);
    for (const what of ["run_now", "pause", "resume"]) expect(await act({ do: what, id: "soil" })).toMatchObject(refused("refused"));
    expect(sent("schedule_act")).toEqual([]);
  });

  it.each([
    ["not_yet", 404, null],
    ["not_yet", 501, { ok: false, code: "not_supported", error: "Too old." }],
    ["not_here", 501, { ok: false, code: "server_not_supported", error: "Not there." }],
  ])("of the agents are missing without an error where the hub does not have them: %s, %i", async (why, status, body) => {
    await open({ before: () => refuse("agent_schedules", status, body) });
    expect(list().schedules.map((s) => s.id)).toEqual(["bins", "blinds"]);
    expect(list().sources).toMatchObject([{ why: { code: why }, problem: null }, { current: true, why: null }]);
  });

  it("stay as they were read when the computer does not answer the next time", async () => {
    await open();
    await filled();
    refuse("agent_schedules", 504, { ok: false, code: "no_answer", error: "" });
    await act({ do: "schedules_reload" });
    expect(list()).toMatchObject({ total: 5, sources: [{ current: false, problem: { code: "server_offline" } }, { current: true }] });
    expect(row("soil").can).toEqual([]);
  });

  it("are sent once beside another place, without their runs, which are read when the place is opened", async () => {
    await open({ before: () => refuse("agent_schedules", 504, null) });
    await host.do({ do: "go", path: "dashboard" });
    hub.instead = () => undefined;
    hub.calls.length = 0;
    const from = host.shown.length;
    const parts = () => host.shown.slice(from).flatMap((e: any) => (["schedules", "schedule"].includes(e.part?.type) ? [e.part] : []));
    expect(await act({ do: "schedules_reload" })).toMatchObject({ ok: true });
    await new Promise((resolve) => setTimeout(resolve, 50));
    expect(parts()).toMatchObject([{ type: "schedules", loading: false, total: 5, sources: [{ current: true }, { current: true }] }]);
    expect(row("soil").last).toEqual({ known: true, at: at(8), state: null });
    expect(hub.calls.map((c) => c.do).filter((what) => /schedule/.test(what)).sort()).toEqual(["agent_schedules", "schedules"]);

    // Opened while the list of the hub is still being read.
    let answer = () => {};
    const waits = new Promise<void>((resolve) => (answer = resolve));
    host.services.hub = async (ask) => {
      const { call } = ask as { call: HubCall };
      if (call.do === "schedules") await waits;
      return hub.call(call);
    };
    const reload = act({ do: "schedules_reload" });
    await new Promise((resolve) => setTimeout(resolve, 50));
    await host.do({ do: "go", path: "sessions/schedules" });
    answer();
    await reload;
    await filled();
    expect(sent("agent_schedule")).toHaveLength(3);
  });

  it("are those of the home machine without a computer, then those of the connected one", async () => {
    await open({ connect: null });
    expect(sent("agent_schedules")).toEqual([{ do: "agent_schedules" }]);
    expect(row("soil").agent).toMatchObject({ title: null });
    await tell({ do: "connect", url: daemon.url, clientId: "test" });
    await vi.waitFor(() => expect(row("soil")?.agent).toMatchObject({ title: "Soil data" }));
    await tell({ do: "forget" });
    hub.server = "srv_other";
    hub.hosts = [{ server_id: "srv_other", state: "running" }];
    await act({ do: "schedules_reload" });
    expect(list().total).toBe(5);
    await tell({ do: "connect", url: daemon.url, clientId: "test" });
    await vi.waitFor(() => expect(list().sources[0]).toMatchObject({ why: { code: "not_here" } }));
    expect(sent("agent_schedules").at(-1)).toEqual({ do: "agent_schedules", server_id: "srv_test" });
    expect(list().total).toBe(2);
  });

  it("are read a few at a time, and not again without a reason", async () => {
    let going = 0;
    let most = 0;
    await open({ before: () => { for (let i = 0; i < 9; i += 1) hub.schedule(`more-${i}`); } });
    host.services.hub = async (ask) => {
      most = Math.max(most, ++going);
      await new Promise((resolve) => setImmediate(resolve));
      going -= 1;
      return hub.call((ask as { call: HubCall }).call);
    };
    await vi.waitFor(() => expect(sent("agent_schedule")).toHaveLength(12));
    expect(most).toBeLessThanOrEqual(3);
    for (const title of ["a", "b"]) daemon.agent(SOIL, { title });
    await new Promise((resolve) => setTimeout(resolve, 300));
    expect([sent("agent_schedules").length, sent("agent_schedule").length]).toEqual([1, 12]);
  });

  it("show their runs", async () => {
    await open();
    await host.do({ do: "go", path: "sessions/schedules/paseo/soil" });
    await vi.waitFor(() => expect(one()?.runs).toHaveLength(2));
    expect(one().runs.map((r) => [r.state.label, r.text])).toEqual([["Succeeded", "All is well."], ["Failed", null]]);
    expect(one()).toMatchObject({ message: "Look after soil.", ends: null, hub: null, runs: [{ session: `sessions/${SOIL}`, archived: false }, {}] });
    await host.do({ do: "go", path: "sessions/schedules/hub/bins" });
    expect(one()).toMatchObject({ path: "sessions/schedules/hub/bins", message: "The green one.", runs: [], hub: { labels: [] } });
    await host.do({ do: "go", path: "sessions/schedules/paseo/nothing" });
    expect(one()).toMatchObject({ schedule: null, loading: false });
  });

  it("are paused and resumed, with the check as it came", async () => {
    await open();
    await filled();
    const { check } = hub.agentSchedules.get("soil")!;
    expect(await act({ do: "pause", id: "soil" })).toMatchObject({ ok: true });
    expect(row("soil")).toMatchObject({ state: { code: "paused" }, next: null, can: ["run_now", "resume"], doing: null });
    expect(await act({ do: "resume", id: "soil" })).toMatchObject({ ok: true });
    expect(row("soil")).toMatchObject({ state: { code: "active" }, can: ["run_now", "pause"] });
    const [pause, resume] = sent("schedule_act");
    expect(pause).toEqual({ do: "schedule_act", schedule: "soil", body: { request_id: expect.any(String), server_id: "srv_test", action: "pause", check } });
    expect(resume!.body.request_id).not.toBe(pause!.body.request_id);
  });

  it("run now is done when the run has started, also of a paused one, and sent once for two presses", async () => {
    await open();
    await filled();
    hub.now = at(9);
    const first = act({ do: "run_now", id: "prices" });
    expect(await act({ do: "run_now", id: "prices" })).toMatchObject(refused("already_running"));
    expect(await first).toMatchObject({ ok: true });
    expect(row("prices")).toMatchObject({ state: { code: "paused" }, last: { state: { code: "running" } }, can: ["resume"], doing: null });
    expect(sent("schedule_act")).toHaveLength(1);
    expect(await act({ do: "run_now", id: "prices" })).toMatchObject(refused("already_running"));
  });

  it("run now is not sent for a busy agent, and says when it uses up a run", async () => {
    await open({ before: () => {
      hub.schedule("seeds", { max_runs: 2, runs: [run("s1", 5, "succeeded")] });
      hub.schedule("prices", { max_runs: 14 });
      hub.schedule("soil", { max_runs: 90, runs: Array.from({ length: 20 }, (_, i) => run(`r${i}`, i, "succeeded")) });
    } });
    await vi.waitFor(() => expect(["seeds", "prices", "soil"].map((id) => row(id).runNote)).toEqual([
      "This uses up its last run. After it the schedule is finished.", "This uses up one of its 14 runs; 13 are left.", "This uses up one of its 90 runs.",
    ]));
    daemon.agent(SOIL, { status: "running" });
    await vi.waitFor(() => expect(JSON.stringify(host.part("sessions", "sessions"))).toContain('"busy":true'));
    expect(await act({ do: "run_now", id: "soil" })).toMatchObject(refused("agent_busy"));
    expect(sent("schedule_act")).toEqual([]);
  });

  it("are read again after a refusal", async () => {
    await open();
    await filled();
    hub.schedule("seeds", { prompt: "Count the pots." });
    expect(await act({ do: "run_now", id: "seeds" })).toMatchObject({ ...refused("schedule_changed"), refusal: { reason: "The schedule is another one now." } });
    expect(row("seeds")).toMatchObject({ title: "Count the pots.", doing: null });
    hub.schedule("seeds", { status: "finished" });
    expect(await act({ do: "run_now", id: "seeds" })).toMatchObject(refused("schedule_finished"));
    expect(row("seeds")).toMatchObject({ state: { code: "finished" }, can: [] });
    hub.agentSchedules.delete("prices");
    expect(await act({ do: "resume", id: "prices" })).toMatchObject(refused("not_found"));
    expect(row("prices")).toBeUndefined();
    refuse("schedule_act", 409, { ok: false, code: "agent_busy", error: "Its agent works." });
    expect(await act({ do: "run_now", id: "soil" })).toMatchObject(refused("agent_busy"));
    refuse("schedule_act", 429, { ok: false, code: "too_many", error: "10 an hour.", retry_after_s: 900 });
    expect(await act({ do: "pause", id: "soil" })).toMatchObject(refused("too_often"));
  });

  it.each(["lost", "unheard"] as const)("run now without an answer is given again as the same request, and runs once: %s", async (how) => {
    await open();
    await filled();
    hub.nextAct = how;
    expect(await act({ do: "run_now", id: "seeds" })).toMatchObject(refused("no_answer"));
    expect(row("seeds")).toMatchObject({ doing: { action: "run_now", state: "unknown" }, can: [] });
    expect(await act({ do: "run_now", id: "seeds" })).toMatchObject(refused("no_answer"));
    await vi.waitFor(() => expect(row("seeds")).toMatchObject({ doing: null, last: { state: { code: "running" } } }), 4_000);
    const [first, second, ...more] = sent("schedule_act");
    expect([second, more]).toEqual([first, []]);
    expect(hub.agentSchedules.get("seeds")!.runs).toHaveLength(1);
  });

  it("run now without an answer is not given again once \"Only read\" is set or the list was read", async () => {
    await open();
    await filled();
    hub.nextAct = "unheard";
    await act({ do: "run_now", id: "seeds" });
    hub.nextAct = "unheard";
    await act({ do: "run_now", id: "prices" });
    await tell({ do: "read_only", on: true });
    await vi.waitFor(() => expect([row("seeds").doing, row("prices").doing]).toEqual([null, null]), 4_000);
    await tell({ do: "read_only", on: false });
    hub.nextAct = "unheard";
    await act({ do: "run_now", id: "seeds" });
    await act({ do: "schedules_reload" });
    await vi.waitFor(() => expect(row("seeds").doing).toBeNull());
    await new Promise((resolve) => setTimeout(resolve, 2_200));
    expect(sent("schedule_act")).toHaveLength(3);
  });

  it("a run of a new agent is over when its agent is gone, with one more reading", async () => {
    const NEW = "5b0c1d6e-0000-4000-8000-000000000002";
    await open();
    await filled();
    daemon.agent(NEW, { status: "running" });
    hub.schedule("seeds", { runs: [run("s1", 9, "running", { agent_id: NEW })] });
    await act({ do: "schedules_reload" });
    await vi.waitFor(() => expect(row("seeds")).toMatchObject({ last: { state: { code: "running" } }, can: ["pause"] }));
    await new Promise((resolve) => setTimeout(resolve, 200));
    const before = sent("agent_schedule").length;
    hub.endRun("seeds");
    daemon.remove(NEW);
    await vi.waitFor(() => expect(row("seeds")).toMatchObject({ last: { state: { code: "succeeded" } }, can: ["run_now", "pause"] }), 3_000);
    for (const title of ["a", "b"]) daemon.agent(SOIL, { title });
    await new Promise((resolve) => setTimeout(resolve, 1_300));
    expect(sent("agent_schedule")).toHaveLength(before + 1);
  });

  it("have their rules in words", () => {
    expect(["*/15 * * * *", "0 */6 * * *", "30 7 * * 1-5", "0 9 * * 1,4", "0 8,20 * * *", "5 6 1 * *", "0 9 1 * 1", "*/7 * * * *", "0 9 * 6 *"].map(cronInWords)).toEqual([
      "Every 15 minutes", "Every 6 hours", "Every workday at 7:30", "Every Monday and Thursday at 9:00", "Every day at 8:00 and 20:00", "Every month on day 1 at 6:05",
      "By the rule 0 9 1 * 1", "By the rule */7 * * * *", "By the rule 0 9 * 6 *",
    ]);
    expect([everyInWords(5_400_000), everyInWords(86_400_000)]).toEqual(["Every 90 minutes", "Every day"]);
    expect(hubRuleInWords({ type: "monthly", every: 2, day: 5, at: ["08:00"], until: "2027-06-01" })).toBe("Every second month on day 5 at 8:00, until 2027-06-01");
    expect(hubRuleInWords({ type: "moon" })).toBeNull();
  });
});
