// One list of schedules from two sources: those of the requester's agents, from Paseo, and those of the AI Hub app, from
// the hub. The rules for what may be done with one are here and nowhere else. Nothing is read by a timer: the lists are
// read when their place is opened, and one schedule after an action or when its agent starts or stops.
import * as z from "zod";
import { AppProblem, HubAnswer, trouble, type Trouble } from "../../contract.ts";
import { type Context, type Done, pathOf, type Paseo, type PaseoSchedule, type PaseoScheduleRuns, type Place, type ScheduleLink, ScheduleRefusal } from "../../module.ts";
import { read } from "./hub.ts";
import {
  ASKS_NOW, DOES, type Does, RUN_STATES, type RunState, type RunStateLabel, type Schedule, type ScheduleAction, type ScheduleFilter, type SchedulePart, SCHEDULE_STATES, type SchedulesPart,
  SHOWN_STATES, SOURCES, WHY, type Why,
} from "./schedules-contract.ts";
import { cronInWords, everyInWords, hubRuleInWords } from "./schedule-rules.ts";

export const SCHEDULE_ROUTES = ["sessions/schedules", "sessions/schedules/:source/:schedule"] as const;
/** Schedules whose runs are read at the same time. */
const AT_ONCE = 3;
/** Archiving an agent finishes its schedule, so there can be many of these. */
const FINISHED_READ = 20;
const RUNS_SHOWN = 50;
const TEXT = 200;
/** Paseo answers a run only when it is over. After these times it is looked up whether it has started. */
const LOOKS = [300, 700, 2_000, 4_000];
/** Paseo writes the end of a run down a little after its agent has stopped. */
const AFTER_AGENT = 1_000;

const HubSchedules = z.object({
  schedules: z.array(z.object({
    id: z.string(),
    kind: z.enum(["reminder", "home", "chat"]),
    title: z.string(),
    text: z.string(),
    state: z.enum(["active", "paused", "finished", "cancelled"]),
    when: z.string(),
    rule: z.record(z.string(), z.unknown()).nullish(),
    zone: z.string().nullish(),
    active_hours: z.object({ from: z.string(), to: z.string() }).nullish(),
    next_at: z.string().nullish(),
    missed: z.object({ run: z.enum(["latest", "all"]), max_late_min: z.number().int() }).nullish(),
    target: z.object({ provider: z.string().optional(), model: z.string().optional(), agent_id: z.string().optional() }).nullish(),
    labels: z.array(z.string()).nullish(),
    origin_text: z.string().nullish(),
    changed_text: z.string().nullish(),
  })),
  stopped: z.boolean().default(false),
});
type HubSchedules = z.infer<typeof HubSchedules>;
type Run = PaseoScheduleRuns["runs"][number];
type Doing = { action: "run_now" | "pause" | "resume"; state: "sending" | "unknown" };
type Source = keyof typeof SOURCES;
const HUB_DOES: Record<HubSchedules["schedules"][number]["kind"], Does> = { reminder: "reminds", home: "home", chat: "chat" };
const label = <T extends string>(texts: Record<T, string>, code: T) => ({ code, label: texts[code] });
const unread = () => ({ current: false, at: null, problem: null });

export class Schedules {
  private readonly context: Context<SchedulesPart | SchedulePart>;
  private readonly paseo: () => Paseo;
  private readonly rule: { mayChange(): void; reads(): boolean };
  /** Its place is in front. */
  private active = false;
  private opened: { path: string; source: string; id: string } | null = null;
  private filter: ScheduleFilter = { source: null, does: null, state: null };
  private readonly own = new Map<string, PaseoSchedule>();
  private readonly runs = new Map<string, Run[]>();
  /** Why the runs of one could not be read. */
  private readonly unreadable = new Map<string, Trouble>();
  private hub: HubSchedules | null = null;
  private readonly info: Record<Source, { current: boolean; at: string | null; problem: Trouble | null }> = { paseo: unread(), hub: unread() };
  /** The computer refused the right although it was asked for. */
  private refused = false;
  private readonly doing = new Map<string, Doing>();
  private reading: Promise<void> | null = null;
  /** Counts the readings of the list: what an older one still wants is dropped. */
  private round = 0;
  /** Of each schedule: whether its agent worked when last seen, and the run that went on then. */
  private readonly working = new Map<string, { run: string | null; works: boolean }>();
  private readonly timers = new Map<string, ReturnType<typeof setTimeout>>();
  private readonly shown = new Map<string, string>();

  constructor(context: Context<SchedulesPart | SchedulePart>, paseo: () => Paseo, rule: { mayChange(): void; reads(): boolean }) {
    this.context = context;
    this.paseo = paseo;
    this.rule = rule;
  }

  /** Null: another place, or none, is in front. */
  place(place: Place | null): void {
    const here = place !== null && (SCHEDULE_ROUTES as readonly string[]).includes(place.route);
    const before = this.opened?.path;
    this.opened = here && place.params.schedule ? { path: place.path, source: place.params.source!, id: place.params.schedule } : null;
    const came = here && !this.active;
    this.active = here;
    if (!here) return this.leave();
    if (came) void this.load();
    else if (this.opened && this.opened.path !== before) void this.look(this.opened.id);
    this.show();
  }

  attach(): void {
    this.shown.clear();
    this.show();
  }

  /** "Only read" was set or taken away. */
  rights(): void {
    if (this.active && !this.why() && !this.info.paseo.current) void this.loadOwn();
    this.show();
  }

  stop(): void {
    this.active = false;
    this.leave();
  }

  /** The computer is another one, or none: nothing of it stays. */
  forget(): void {
    this.round += 1;
    this.own.clear();
    this.runs.clear();
    this.unreadable.clear();
    this.doing.clear();
    this.working.clear();
    this.refused = false;
    this.info.paseo = unread();
    this.show();
  }

  connection(online: boolean): void {
    if (!online) this.info.paseo.current = false;
    else if (!this.info.paseo.current) {
      if (this.active) void this.loadOwn();
      // What had no answer is looked up also when he has left the place.
      for (const id of this.doing.keys()) void this.settle(id);
    }
    this.show();
  }

  /** The agents are others now: one that starts or stops may do so for its schedule. */
  sessions(): void {
    if (!this.active) return;
    for (const id of this.own.keys()) this.watch(id);
    this.show();
  }

  /** Reads a schedule once more when its agent has started or stopped since. */
  private watch(id: string): void {
    const agent = this.agentOf(id);
    if (!this.active || !agent || !this.link()?.online) return;
    const works = this.paseo().session(agent)?.busy === true;
    const run = this.runs.get(id)?.find((r) => r.status === "running")?.id ?? null;
    const seen = this.working.get(id);
    // A run that goes on says that its agent works. When the agent does not, its end was missed: read once for that run.
    const before = run !== null && seen?.run !== run ? true : seen?.works;
    this.working.set(id, { run, works });
    if (before === undefined || before === works || this.timers.has(id)) return;
    this.timers.set(id, setTimeout(() => {
      this.timers.delete(id);
      void this.look(id);
    }, AFTER_AGENT));
  }

  async act(action: ScheduleAction): Promise<Done | void> {
    if (action.do === "schedules_filter") {
      this.filter = { source: action.source, does: action.does, state: action.state };
      return this.show();
    }
    if (action.do === "schedules_reload") return this.load();
    this.rule.mayChange();
    const { id, do: what } = action;
    if (!this.own.has(id)) throw new AppProblem(this.hub?.schedules.some((s) => s.id === id) ? "refused" : "not_found", "Not a schedule of Paseo.");
    const link = this.link();
    if (!link?.online) throw new AppProblem("not_connected");
    const before = this.doing.get(id);
    if (before) throw new AppProblem(before.state === "unknown" ? "no_answer" : "already_running", "The action before is not over.");
    const now: Doing = { action: what, state: "sending" };
    this.doing.set(id, now);
    this.show();
    let ended = true;
    try {
      if (what === "run_now") await this.run(link, id);
      else await (what === "pause" ? link.pauseSchedule(id) : link.resumeSchedule(id));
    } catch (error) {
      const code = codeOf(error);
      if (code === "no_answer") now.state = "unknown";
      // Its own problem: the run was not seen yet, but the call still goes on.
      ended = what !== "run_now" || !(error instanceof AppProblem);
      throw error instanceof AppProblem ? error : new AppProblem(code, error instanceof Error ? error.message : undefined);
    } finally {
      if (now.state === "sending") {
        await this.look(id);
        if (this.doing.get(id) === now) this.doing.delete(id);
      } else if (ended) void this.settle(id);
      this.show();
    }
  }

  /** Sent once. Done as soon as the new run is there. */
  private async run(link: ScheduleLink, id: string): Promise<void> {
    let before: PaseoScheduleRuns;
    try {
      before = await link.schedule(id);
    } catch (error) {
      // Only a reading: nothing was sent yet.
      throw codeOf(error) === "no_answer" ? new AppProblem("not_connected") : error;
    }
    if (before.status === "completed") throw new AppProblem("schedule_finished");
    if (before.runs.some((r) => r.status === "running")) throw new AppProblem("already_running");
    if (before.target.type === "agent" && this.paseo().session(before.target.agentId)?.busy) throw new AppProblem("agent_busy");
    // Both may be others since the reading.
    this.rule.mayChange();
    if (!link.online) throw new AppProblem("not_connected");
    const old = new Set(before.runs.map((r) => r.id));
    const over = link.runSchedule(id).then(() => ({ error: null }), (error: unknown) => ({ error }));
    for (const time of LOOKS) {
      const end = await Promise.race([over, new Promise<null>((resolve) => setTimeout(() => resolve(null), time))]);
      if (end?.error) throw end.error;
      if (end) return;
      const found = await link.schedule(id).catch(() => null);
      if (!found?.runs.some((r) => !old.has(r.id))) continue;
      // The end of a short run comes this way; that of a long one with its agent.
      void over.then(() => this.look(id));
      return;
    }
    void over.then(() => this.settle(id));
    throw new AppProblem("no_answer");
  }

  /** Whether that without an answer was done shows in the schedule itself. It is not sent again. */
  private async settle(id: string): Promise<void> {
    const doing = this.doing.get(id);
    if (doing?.state !== "unknown" || !(await this.look(id))) return;
    if (this.doing.get(id) === doing) this.doing.delete(id);
    this.show();
  }

  private leave(): void {
    for (const timer of this.timers.values()) clearTimeout(timer);
    this.timers.clear();
    this.working.clear();
  }

  private link(): ScheduleLink | null {
    return this.why() ? null : this.paseo().scheduleLink();
  }

  /** Why the schedules of Paseo are not there; null: they may be read. */
  private why(): Why | null {
    if (this.rule.reads()) return "read_only";
    const right = this.paseo().scheduleRight();
    return right === "not_asked" ? right : this.refused || right === "not_given" ? "not_given" : null;
  }

  private load(): Promise<void> {
    this.reading ??= Promise.all([this.loadOwn(), this.loadHub()]).then(() => {
      this.reading = null;
      this.show();
    });
    this.show();
    return this.reading;
  }

  private async loadHub(): Promise<void> {
    try {
      const { success, data } = HubAnswer.safeParse(await this.context.ask({ service: "hub", call: { do: "schedules" } }));
      if (!success) throw new AppProblem("bad_answer");
      this.hub = read(HubSchedules, data);
      this.info.hub = { current: true, at: new Date().toISOString(), problem: null };
    } catch (error) {
      this.info.hub = { ...this.info.hub, current: false, problem: trouble(codeOf(error)) };
    }
    this.show();
  }

  private async loadOwn(): Promise<void> {
    const round = ++this.round;
    // The right may have been given on the computer since.
    this.refused = false;
    if (this.why()) return;
    const link = this.link();
    try {
      if (!link?.online) throw new AppProblem("not_connected");
      const list = await link.schedules();
      if (round !== this.round) return;
      this.own.clear();
      for (const schedule of list) this.own.set(schedule.id, schedule);
      for (const id of this.runs.keys()) if (!this.own.has(id)) this.runs.delete(id);
      this.unreadable.clear();
      this.info.paseo = { current: true, at: new Date().toISOString(), problem: null };
    } catch (error) {
      if (round !== this.round) return;
      const code = codeOf(error);
      this.refused = code === "not_allowed";
      this.info.paseo = { ...this.info.paseo, current: false, problem: trouble(code === "no_answer" ? "not_connected" : code) };
      return this.show();
    }
    this.show();
    void this.fill(round);
  }

  /** The last runs, a few at a time; the list is shown already. */
  private async fill(round: number): Promise<void> {
    const all = [...this.own.values()];
    const finished = all.filter((s) => s.status === "completed").sort((a, b) => (b.lastRunAt ?? "").localeCompare(a.lastRunAt ?? ""));
    const wanted = [...all.filter((s) => s.status !== "completed"), ...finished.slice(0, FINISHED_READ)].map((s) => s.id);
    const opened = this.opened?.id;
    const queue = [...new Set(opened !== undefined && this.own.has(opened) ? [opened, ...wanted] : wanted)];
    const worker = async () => {
      for (let id = queue.shift(); id !== undefined && this.active && round === this.round && this.link()?.online; id = queue.shift()) await this.look(id);
    };
    await Promise.all(Array.from({ length: AT_ONCE }, worker));
  }

  /** Reads one schedule of Paseo with its runs. False when it could not be read. */
  private async look(id: string): Promise<boolean> {
    const link = this.link();
    if (!link?.online || !this.own.has(id)) return false;
    try {
      const { runs, ...schedule } = await link.schedule(id);
      if (!this.own.has(id)) return false;
      this.own.set(id, schedule);
      this.runs.set(id, runs);
      this.unreadable.delete(id);
      this.watch(id);
    } catch (error) {
      const code = codeOf(error);
      if (code !== "not_found") {
        this.unreadable.set(id, trouble(code === "no_answer" ? "not_connected" : code));
        this.show();
        return false;
      }
      this.own.delete(id);
      this.runs.delete(id);
    }
    this.show();
    return true;
  }

  /** The agent a schedule wakes, or the new one that works for it now. */
  private agentOf(id: string): string | null {
    const { target } = this.own.get(id)!;
    return target.type === "agent" ? target.agentId : (this.runs.get(id)?.find((r) => r.status === "running")?.agentId ?? null);
  }

  private newest(id: string): Run[] {
    return [...(this.runs.get(id) ?? [])].sort((a, b) => b.startedAt.localeCompare(a.startedAt));
  }

  private stateOf(schedule: PaseoSchedule, run: Run, last: boolean): RunStateLabel {
    const code = runState(schedule, run);
    const agent = agentOfRun(schedule, run);
    const waits = code === "asks" && last && agent !== null && this.paseo().listed().current && (this.paseo().session(agent)?.requests.length ?? 0) > 0;
    return waits ? { code, label: ASKS_NOW } : label(RUN_STATES, code);
  }

  private ownRow(s: PaseoSchedule): Schedule {
    const last = this.newest(s.id)[0];
    const doing = this.doing.get(s.id);
    const state = ({ active: "active", paused: "paused", completed: "finished" } as const)[s.status];
    const { target, cadence } = s;
    const may = state !== "finished" && !doing && this.info.paseo.current;
    return {
      id: s.id,
      path: pathOf("sessions", "schedules", "paseo", s.id),
      source: label(SOURCES, "paseo"),
      title: s.name?.trim() || s.prompt.trim().split("\n")[0]!.slice(0, 80),
      state: label(SCHEDULE_STATES, state),
      does: label(DOES, target.type === "agent" ? "wakes" : "starts"),
      agent: target.type === "agent" ? { path: pathOf("sessions", target.agentId), title: this.paseo().session(target.agentId)?.title ?? null } : null,
      rule: `${cadence.type === "every" ? everyInWords(cadence.everyMs) : cronInWords(cadence.expression)}${s.maxRuns ? `, ${s.maxRuns} time${s.maxRuns === 1 ? "" : "s"}` : ""}`,
      zone: cadence.type === "cron" ? (cadence.timezone ?? null) : null,
      next: state === "active" ? s.nextRunAt : null,
      startsNothing: false,
      last: last ? { known: true, at: last.startedAt, state: this.stateOf(s, last, true) } : s.lastRunAt ? { known: true, at: s.lastRunAt, state: null } : null,
      can: may ? [...(last?.status === "running" ? [] : (["run_now"] as const)), state === "paused" ? "resume" : "pause"] : [],
      runNote: state === "finished" ? null : this.noteOf(s),
      doing: doing ? { ...doing } : null,
    };
  }

  private noteOf({ id, maxRuns }: PaseoSchedule): string | null {
    if (!maxRuns) return null;
    const runs = this.runs.get(id);
    if (!runs) return `This uses up one of its ${maxRuns} runs.`;
    const left = maxRuns - runs.filter((r) => r.status !== "running").length;
    return left <= 1 ? "This uses up its last run. After it the schedule is finished." : `This uses up one of its ${maxRuns} runs; ${left} are left.`;
  }

  private hubRow(s: HubSchedules["schedules"][number]): Schedule {
    const state = s.state === "cancelled" ? "finished" : s.state;
    return {
      id: s.id,
      path: pathOf("sessions", "schedules", "hub", s.id),
      source: label(SOURCES, "hub"),
      title: s.title,
      state: s.state === "cancelled" ? { code: state, label: "Cancelled" } : label(SCHEDULE_STATES, state),
      does: label(DOES, HUB_DOES[s.kind]),
      agent: null,
      rule: (s.rule && hubRuleInWords(s.rule)) || s.when,
      zone: s.zone ?? null,
      next: state === "active" ? (s.next_at ?? null) : null,
      startsNothing: state === "active" && s.kind === "home" && this.hub!.stopped,
      last: { known: false, at: null, state: null },
      can: [],
      runNote: null,
      doing: null,
    };
  }

  private show(): void {
    if (!this.active) return;
    const why = this.why();
    const rows = [...(why ? [] : [...this.own.values()].map((s) => this.ownRow(s))), ...(this.hub?.schedules ?? []).map((s) => this.hubRow(s))];
    const is = (s: Schedule, state: keyof typeof SHOWN_STATES) => (state === "failed" ? s.last?.state?.code === "failed" : s.state.code === state);
    const { source, does, state } = this.filter;
    const count = <T extends string>(texts: Record<T, string>, fits: (s: Schedule, code: T) => boolean) =>
      (Object.keys(texts) as T[]).map((code) => ({ ...label(texts, code), count: rows.filter((s) => fits(s, code)).length }));
    const order = { active: 0, paused: 1, finished: 2 };
    const time = (a: Schedule, b: Schedule) =>
      a.state.code === "active" ? (a.next ?? "~").localeCompare(b.next ?? "~") : a.state.code === "finished" ? (b.last?.at ?? "").localeCompare(a.last?.at ?? "") : 0;
    const loading = this.reading !== null;
    this.give({
      type: "schedules",
      sources: [
        { source: label(SOURCES, "paseo"), ...(why ? { ...unread(), why: label(WHY, why) } : { ...this.info.paseo, why: null }) },
        { source: label(SOURCES, "hub"), ...this.info.hub, why: null },
      ],
      loading,
      ...(this.rule.reads() ? { readOnly: true as const } : {}),
      stopped: this.hub?.stopped ?? false,
      total: rows.length,
      filter: this.filter,
      choices: { source: count(SOURCES, (s, c) => s.source.code === c), does: count(DOES, (s, c) => s.does.code === c), state: count(SHOWN_STATES, is) },
      schedules: rows
        .filter((s) => (!source || s.source.code === source) && (!does || s.does.code === does) && (!state || is(s, state)))
        .sort((a, b) => order[a.state.code] - order[b.state.code] || time(a, b) || a.title.localeCompare(b.title)),
    });
    if (this.opened) this.give(this.one(this.opened, rows, loading));
  }

  private one({ path, source, id }: NonNullable<Schedules["opened"]>, rows: Schedule[], loading: boolean): SchedulePart {
    const schedule = rows.find((s) => s.source.code === source && s.id === id) ?? null;
    const part = { type: "schedule" as const, path, loading, problem: null, schedule, message: null, ends: null, runs: [], hub: null };
    if (!schedule) return part;
    if (source === "hub") {
      const s = this.hub!.schedules.find((one) => one.id === id)!;
      const { target, missed, active_hours: hours } = s;
      return {
        ...part,
        message: s.text,
        hub: {
          activeHours: hours ? `${hours.from} to ${hours.to}` : null,
          runsAs: target?.agent_id ? (this.paseo().session(target.agent_id)?.title ?? "An agent that is not in the list") : [target?.provider, target?.model].filter(Boolean).join(", ") || null,
          missed: missed ? { run: missed.run, maxLateMin: missed.max_late_min } : null,
          labels: s.labels ?? [],
          madeBy: s.origin_text ?? null,
          changedBy: s.changed_text ?? null,
        },
      };
    }
    const s = this.own.get(id)!;
    const { current } = this.paseo().listed();
    const problem = this.unreadable.get(id) ?? null;
    return {
      ...part,
      loading: loading || (!this.runs.has(id) && !problem && this.info.paseo.current),
      problem,
      message: s.prompt,
      ends: s.expiresAt || s.maxRuns ? { at: s.expiresAt, times: s.maxRuns } : null,
      runs: this.newest(id).slice(0, RUNS_SHOWN).map((run, i) => {
        const state = this.stateOf(s, run, i === 0);
        const agent = agentOfRun(s, run);
        return {
          id: run.id,
          at: run.startedAt,
          ended: run.endedAt,
          state,
          text: state.code === "skipped" || state.code === "asks" ? null : oneLine(run.error ?? run.output),
          session: agent ? pathOf("sessions", agent) : null,
          archived: agent !== null && current && !this.paseo().session(agent),
        };
      }),
    };
  }

  private give(part: SchedulesPart | SchedulePart): void {
    const text = JSON.stringify(part);
    if (this.shown.get(part.type) === text) return;
    this.shown.set(part.type, text);
    this.context.show(part);
  }
}

/** Paseo writes no id of an agent into the failed run of one that it only wakes. */
const agentOfRun = ({ target }: PaseoSchedule, { agentId }: Run) => agentId ?? (target.type === "agent" ? target.agentId : null);

/** Paseo records these two as failed. Only its exact words, about the very agent of this run, make them something else. */
function runState(schedule: PaseoSchedule, run: Run): RunState {
  const agent = agentOfRun(schedule, run);
  if (run.status !== "failed" || agent === null) return run.status;
  if (schedule.target.type === "agent" && run.error === `Agent ${agent} already has an active run`) return "skipped";
  return run.error === `Scheduled agent ${agent} is waiting for permission` ? "asks" : "failed";
}

function oneLine(text: string | null): string | null {
  const line = (text ?? "").replace(/^\s*(#+|[-*>])\s+/gm, "").replace(/\s+/g, " ").trim();
  return line === "" ? null : line.length > TEXT ? `${line.slice(0, TEXT - 1)}…` : line;
}

const codeOf = (error: unknown) => (error instanceof AppProblem || error instanceof ScheduleRefusal ? error.code : "failed");
