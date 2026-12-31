// The schedules of the agents and of the hub in one list, from an invented computer and hub through the whole core.
import { afterEach, describe, expect, it, vi } from "vitest";
import type { HubCall } from "../src/app/contract.ts";
import { cronInWords, everyInWords, hubRuleInWords } from "../src/app/modules/sessions/schedule-rules.ts";
import type { Schedule, SchedulePart, SchedulesPart } from "../src/app/modules/sessions/schedules-contract.ts";
import { Host } from "./app/host.ts";
import { FakeDaemon } from "./fake-daemon.ts";
import { FakeHub } from "./fake-hub.ts";

const SOIL = "5b0c1d6e-0000-4000-8000-000000000001";
const BUSY = `Agent ${SOIL} already has an active run`;
const ASKS = `Scheduled agent ${SOIL} is waiting for permission`;
const at = (hour: number) => `2026-01-01T${String(hour).padStart(2, "0")}:00:00.000Z`;
const run = (id: string, hour: number, status: string, more: object = {}) => ({
  id, scheduledFor: at(hour), startedAt: at(hour), endedAt: status === "running" ? null : at(hour), status, agentId: null, workspaceId: null, output: null, error: null, ...more,
});
const wakes = { target: { type: "agent", agentId: SOIL } };
const HUB = [
  { id: "bins", kind: "reminder", title: "Put the bins out", text: "The green one.", state: "active", when: "weekly", rule: { type: "weekly", days: ["tue"], at: ["19:30"] }, zone: "Europe/Kyiv", next_at: at(9) },
  { id: "blinds", kind: "home", title: "Close the blinds", text: "All of them.", state: "active", when: "every day at 21:00", next_at: at(20) },
];

let daemon: FakeDaemon;
let hub: FakeHub;
let host: Host;
afterEach(async () => {
  vi.useRealTimers();
  await daemon.stop();
});

/** On the list of the schedules, connected. `right`: whether the host lets the core ask for it. */
async function open({ right = true, gives, connect = {} }: { right?: boolean; gives?: string[]; connect?: object } = {}): Promise<void> {
  daemon = await new FakeDaemon(gives ? { gives } : {}).start();
  daemon.agent(SOIL, { title: "Soil data" });
  daemon.schedule("soil", { name: "Soil sensor check", nextRunAt: at(12), lastRunAt: at(8), runs: [run("r1", 7, "succeeded", { output: "## All is\n well." }), run("r2", 8, "failed", { error: BUSY })], ...wakes });
  daemon.schedule("seeds", { name: null, prompt: "Count the seeds\nand write it down.", nextRunAt: at(10) });
  daemon.schedule("prices", { name: "Tool prices", status: "paused", nextRunAt: null, lastRunAt: at(6), runs: [run("p1", 6, "failed", { error: "The shop did not answer." })] });
  hub = new FakeHub(daemon);
  hub.schedules = HUB;
  host = await Host.open();
  host.services.hub = (ask) => hub.call((ask as { call: HubCall }).call);
  if (right) await tell({ do: "schedules", on: true });
  await tell({ do: "connect", url: daemon.url, clientId: "test", ...connect });
  await vi.waitFor(() => expect(host.part("sessions", "sessions")?.current).toBe(true));
  await host.do({ do: "go", path: "sessions/schedules" });
  await vi.waitFor(() => expect(list()).toMatchObject({ loading: false }));
}
const tell = (command: object) => host.say({ do: "tell", module: "sessions", command } as Parameters<Host["say"]>[0]);
const act = (action: { do: string } & Record<string, unknown>) => host.act("sessions", action);
const list = (): SchedulesPart => host.part("sessions", "schedules");
const one = (): SchedulePart => host.part("sessions", "schedule");
const row = (id: string): Schedule => list().schedules.find((s) => s.id === id)!;
const filled = () => vi.waitFor(() => expect([row("soil").last?.state?.code, row("prices").last?.state?.code]).toEqual(["skipped", "failed"]));
const sent = (what: string) => daemon.asked(`schedule/${what}`).length;
/** The hub is asked, but not the computer. */
const onlyHub = (why: string) => {
  expect(list().schedules.map((s) => s.id)).toEqual(["bins", "blinds"]);
  expect(list().sources).toMatchObject([{ source: { code: "paseo" }, why: { code: why }, problem: null }, { source: { code: "hub" }, current: true, why: null }]);
};

describe("schedules", () => {
  it("of the agents are not asked for until the host says so; those of the hub are there", async () => {
    await open({ right: false });
    onlyHub("not_asked");
    expect(await act({ do: "run_now", id: "soil" })).toMatchObject({ ok: false, problem: { code: "not_found" } });
    expect(await act({ do: "pause", id: "bins" })).toMatchObject({ ok: false, problem: { code: "refused" } });
    expect(daemon.requests.filter((r) => r.type.startsWith("schedule/"))).toEqual([]);
  });

  it("of the agents are neither asked for nor changed with \"Only read\"", async () => {
    await open({ connect: { readOnly: true } });
    onlyHub("read_only");
    expect(list().readOnly).toBe(true);
    for (const what of ["run_now", "pause", "resume"]) expect(await act({ do: what, id: "soil" })).toMatchObject({ ok: false, problem: { code: "refused" } });
    expect(daemon.requests.filter((r) => r.type.startsWith("schedule/"))).toEqual([]);
  });

  it("offer nothing more once \"Only read\" is set on a connection that has the right", async () => {
    await open();
    await tell({ do: "read_only", on: true });
    onlyHub("read_only");
    expect(await act({ do: "run_now", id: "soil" })).toMatchObject({ ok: false, problem: { code: "refused" } });
    expect(sent("run-once")).toBe(0);
    await tell({ do: "read_only", on: false });
    expect(list().schedules).toHaveLength(5);
  });

  it("say that the computer does not give the right", async () => {
    await open({ gives: ["daemon.read", "workspace.read", "workspace.write"] });
    onlyHub("not_given");
  });

  it("come in one list, the next run first, before their last runs are read", async () => {
    await open();
    const first = host.shown.flatMap((e: any) => (e.part?.type === "schedules" && e.part.schedules.some((s: Schedule) => s.id === "soil") ? [e.part as SchedulesPart] : []))[0]!;
    expect(first.schedules.find((s) => s.id === "soil")!.last).toEqual({ known: true, at: at(8), state: null });
    await filled();
    expect(list().schedules.map((s) => [s.title, s.does.code, s.next])).toEqual([
      ["Put the bins out", "reminds", at(9)], ["Count the seeds", "starts", at(10)], ["Soil sensor check", "wakes", at(12)], ["Close the blinds", "home", at(20)], ["Tool prices", "starts", null],
    ]);
    expect(row("soil")).toMatchObject({ rule: "Every hour", can: ["run_now", "pause"], agent: { path: `sessions/${SOIL}`, title: "Soil data" }, runNote: null });
    expect(row("prices").can).toEqual(["run_now", "resume"]);
    expect(row("seeds").last).toBeNull();
    expect(row("bins")).toMatchObject({ can: [], rule: "Every Tuesday at 19:30", last: { known: false } });
    expect(await act({ do: "schedules_filter", source: null, does: null, state: "failed" })).toMatchObject({ ok: true });
    expect(list().schedules.map((s) => s.id)).toEqual(["prices"]);
    expect(list()).toMatchObject({ total: 5, choices: { state: [{ count: 4 }, { count: 1 }, { count: 1 }, { count: 0 }] } });
  });

  it("are read a few at a time, and not again without a reason", async () => {
    await open({ right: false });
    for (let i = 0; i < 9; i += 1) daemon.schedule(`more-${i}`);
    let open_ = 0;
    let most = 0;
    daemon.beforeInspect = () => {
      most = Math.max(most, ++open_);
      setImmediate(() => (open_ -= 1));
    };
    await tell({ do: "schedules", on: true });
    await tell({ do: "connect", url: daemon.url, clientId: "test" });
    await vi.waitFor(() => expect(sent("inspect")).toBe(12));
    expect(most).toBeLessThanOrEqual(3);
    await new Promise((resolve) => setTimeout(resolve, 300));
    expect([sent("list"), sent("inspect")]).toEqual([1, 12]);
  });

  it("show their runs; a busy agent and a permission are no failures, other words are", async () => {
    await open();
    daemon.schedule("soil", { runs: [
      run("r1", 5, "succeeded", { output: "## All is\n well." }), run("r2", 6, "failed", { error: BUSY }), run("r3", 7, "failed", { error: `${BUSY}!` }), run("r4", 8, "failed", { error: ASKS }),
    ] });
    await host.do({ do: "go", path: "sessions/schedules/paseo/soil" });
    await vi.waitFor(() => expect(one()?.runs).toHaveLength(4));
    expect(one().runs.map((r) => [r.state.code, r.state.label, r.text])).toEqual([
      ["asks", "Waited for a permission", null], ["failed", "Failed", `${BUSY}!`], ["skipped", "Skipped, the agent was busy", null], ["succeeded", "Succeeded", "All is well."],
    ]);
    expect(one()).toMatchObject({ message: "Look after soil.", ends: null, hub: null, runs: [{ session: `sessions/${SOIL}`, archived: false }, {}, {}, {}] });
    await host.do({ do: "go", path: "sessions/schedules/hub/bins" });
    expect(one()).toMatchObject({ path: "sessions/schedules/hub/bins", message: "The green one.", runs: [], hub: { labels: [] } });
    await host.do({ do: "go", path: "sessions/schedules/paseo/nothing" });
    expect(one()).toMatchObject({ schedule: null, loading: false });
  });

  it("are paused and resumed", async () => {
    await open();
    expect(await act({ do: "pause", id: "soil" })).toMatchObject({ ok: true });
    expect(row("soil")).toMatchObject({ state: { code: "paused" }, next: null, can: ["run_now", "resume"], doing: null });
    expect(await act({ do: "resume", id: "soil" })).toMatchObject({ ok: true });
    expect(row("soil")).toMatchObject({ state: { code: "active" }, next: at(12), can: ["run_now", "pause"] });
  });

  it("run now is done when the run has started, not when it is over", async () => {
    await open();
    daemon.now = at(9);
    const first = act({ do: "run_now", id: "seeds" });
    expect(await act({ do: "run_now", id: "seeds" })).toMatchObject({ ok: false, problem: { code: "already_running" } });
    expect(await first).toMatchObject({ ok: true });
    expect(row("seeds")).toMatchObject({ last: { state: { code: "running" } }, can: ["pause"], doing: null });
    expect(await act({ do: "run_now", id: "seeds" })).toMatchObject({ ok: false, problem: { code: "already_running" } });
    daemon.endRun("seeds");
    await vi.waitFor(() => expect(row("seeds")).toMatchObject({ last: { state: { code: "succeeded" } }, can: ["run_now", "pause"] }));
    expect(sent("run-once")).toBe(1);
  });

  it("run now is not sent for a busy agent or a finished schedule, and says when it uses up a run", async () => {
    await open();
    daemon.agent(SOIL, { status: "running" });
    await vi.waitFor(() => expect(JSON.stringify(host.part("sessions", "sessions"))).toContain('"busy":true'));
    expect(await act({ do: "run_now", id: "soil" })).toMatchObject({ ok: false, problem: { code: "agent_busy" } });
    daemon.schedule("seeds", { maxRuns: 2, runs: [run("s1", 5, "succeeded")] });
    daemon.schedule("prices", { maxRuns: 14 });
    await act({ do: "schedules_reload" });
    await vi.waitFor(() => expect([row("seeds").runNote, row("prices").runNote]).toEqual(["This uses up its last run. After it the schedule is finished.", "This uses up one of its 14 runs; 13 are left."]));
    daemon.schedule("seeds", { status: "completed" });
    expect(await act({ do: "run_now", id: "seeds" })).toMatchObject({ ok: false, problem: { code: "schedule_finished" } });
    await vi.waitFor(() => expect(row("seeds")).toMatchObject({ state: { code: "finished" }, can: [] }));
    expect(sent("run-once")).toBe(0);
  });

  it("run now without an answer is not sent again, and what became of it is looked up after the reconnect", async () => {
    await open();
    daemon.nextRun = "cut";
    expect(await act({ do: "run_now", id: "seeds" })).toMatchObject({ ok: false, problem: { code: "no_answer" } });
    expect(row("seeds")).toMatchObject({ doing: { action: "run_now", state: "unknown" }, can: [] });
    expect(await act({ do: "run_now", id: "seeds" })).toMatchObject({ ok: false });
    await vi.waitFor(() => expect(row("seeds")).toMatchObject({ doing: null, last: { state: { code: "running" } } }), 4_000);
    expect(sent("run-once")).toBe(1);
  });

  it("a run of a new agent that was read while it went on is over when its agent is gone, with one more reading", async () => {
    await open();
    await filled();
    const NEW = "5b0c1d6e-0000-4000-8000-000000000002";
    daemon.agent(NEW, { status: "running" });
    daemon.schedule("seeds", { runs: [run("s1", 9, "running", { agentId: NEW })] });
    await act({ do: "schedules_reload" });
    await vi.waitFor(() => expect(row("seeds")).toMatchObject({ last: { state: { code: "running" } }, can: ["pause"] }));
    const before = sent("inspect");
    daemon.remove(NEW);
    // Paseo is slow to note the end: that costs one reading, however much else happens.
    await vi.waitFor(() => expect(sent("inspect")).toBe(before + 1), 3_000);
    for (const title of ["a", "b"]) daemon.agent(SOIL, { title });
    await new Promise((resolve) => setTimeout(resolve, 1_300));
    expect(sent("inspect")).toBe(before + 1);

    daemon.schedule("seeds", { runs: [run("s1", 9, "succeeded", { agentId: NEW }), run("s2", 10, "running", { agentId: NEW })] });
    await act({ do: "schedules_reload" });
    daemon.schedule("seeds", { runs: [run("s1", 9, "succeeded", { agentId: NEW }), run("s2", 10, "succeeded", { agentId: NEW })] });
    await vi.waitFor(() => expect(row("seeds")).toMatchObject({ last: { at: at(10), state: { code: "succeeded" } }, can: ["run_now", "pause"] }), 3_000);
  });

  it("run now that nothing is heard of stays unknown and holds back the next press", async () => {
    await open();
    await filled();
    daemon.nextRun = "lost";
    const real = setTimeout;
    vi.useFakeTimers({ toFake: ["setTimeout", "clearTimeout"], shouldAdvanceTime: true, advanceTimeDelta: 200 });
    const first = act({ do: "run_now", id: "seeds" });
    let end: Awaited<typeof first> | undefined;
    void first.then((result) => (end = result));
    // The computer answers in real time, so the faked one must not run away from it.
    for (const until = Date.now() + 4_000; !end && Date.now() < until; ) {
      await vi.advanceTimersByTimeAsync(100);
      await new Promise((resolve) => real(resolve, 5));
    }
    expect(end).toMatchObject({ ok: false, problem: { code: "no_answer" } });
    expect(await act({ do: "run_now", id: "seeds" })).toMatchObject({ ok: false, problem: { code: "no_answer" } });
    expect(row("seeds")).toMatchObject({ doing: { state: "unknown" }, can: [] });
    expect(sent("run-once")).toBe(1);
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
