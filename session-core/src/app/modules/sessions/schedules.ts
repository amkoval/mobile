// One list of schedules from two sources, both through the hub: those of the requester's agents, and those of the AI Hub
// app. The rules for what may be done with one are here and nowhere else. Nothing is read by a timer: the lists are read
// when their place is opened, and one schedule after an action or when its agent starts or stops.
import * as z from "zod";
import { AppProblem, HubAnswer, type HubCall, trouble, type Trouble } from "../../contract.ts";
import { type Context, type Done, pathOf, type Paseo, type Place } from "../../module.ts";
import { AGAIN, type AgentRun, type AgentSchedule, codeOf, isUnsure, read, readActed, readAgentSchedule, readAgentSchedules, RUNS_GIVEN } from "./hub.ts";
import {
  DOES, type Does, RUN_STATES, type Schedule, type ScheduleAction, type ScheduleFilter, type SchedulePart, SCHEDULE_STATES, type SchedulesPart, SHOWN_STATES, SOURCES, WHY, type Why,
} from "./schedules-contract.ts";
import { cronInWords, everyInWords, hubRuleInWords } from "./schedule-rules.ts";

export const SCHEDULE_ROUTES = ["sessions/schedules", "sessions/schedules/:source/:schedule"] as const;
/** Schedules whose runs are read at the same time. */
const AT_ONCE = 3;
/** Archiving an agent finishes its schedule, so there can be many of these. */
const FINISHED_READ = 20;
const TEXT = 200;
/** The end of a run is written down a little after its agent has stopped. */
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
type Doing = { action: "run_now" | "pause" | "resume"; state: "sending" | "unknown" };
type Act = Extract<HubCall, { do: "schedule_act" }>;
type Source = keyof typeof SOURCES;
const HUB_DOES: Record<HubSchedules["schedules"][number]["kind"], Does> = { reminder: "reminds", home: "home", chat: "chat" };
const label = <T extends string>(texts: Record<T, string>, code: T) => ({ code, label: texts[code] });
const UNNAMED = "A schedule without a name";
const unread = () => ({ current: false, at: null, problem: null });

export class Schedules {
  private readonly context: Context<SchedulesPart | SchedulePart>;
  private readonly paseo: () => Paseo;
  private readonly rule: { mayChange(): void; reads(): boolean };
  /** Its place is in front. */
  private active = false;
  private opened: { path: string; source: string; id: string } | null = null;
  private filter: ScheduleFilter = { source: null, does: null, state: null };
  /** The computer the schedules are of, as the hub says; null: none are here. */
  private server: string | null = null;
  /** The one that was asked for; null: the home machine, undefined: none yet. */
  private asked: string | null | undefined;
  private readonly own = new Map<string, AgentSchedule>();
  private readonly runs = new Map<string, AgentRun[]>();
  /** Why the runs of one could not be read. */
  private readonly unreadable = new Map<string, Trouble>();
  private hub: HubSchedules | null = null;
  private readonly info: Record<Source, { current: boolean; at: string | null; problem: Trouble | null }> = { paseo: unread(), hub: unread() };
  /** Why the schedules of the agents cannot be there. */
  private why: Why | null = null;
  private readonly doing = new Map<string, Doing>();
  private reading: Promise<void> | null = null;
  private readings = 0;
  /** Counts the readings of the list: what an older one still wants is dropped. */
  private round = 0;
  /** The last runs were not all read, because another place came or was in front. */
  private cut = false;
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
    if (came) void this.load().then(() => {
      // The reading had begun before the place was in front.
      if (this.cut && this.active) void this.fill(this.round);
    });
    else if (this.opened && this.opened.path !== before) void this.look(this.opened.id);
    this.show();
  }

  attach(): void {
    this.shown.clear();
    this.show();
  }

  /** "Only read" was set or taken away. */
  rights(): void {
    this.show();
  }

  stop(): void {
    this.active = false;
    this.leave();
    this.doing.clear();
  }

  /** The computer is another one, or none: nothing of it stays. */
  forget(): void {
    this.round += 1;
    this.server = null;
    this.asked = undefined;
    this.own.clear();
    this.runs.clear();
    this.unreadable.clear();
    this.doing.clear();
    this.working.clear();
    this.why = null;
    this.info.paseo = unread();
    this.show();
  }

  /** The connected computer may be another one now. The hub does not need the connection. */
  computer(): void {
    const server = this.connected();
    if (server !== null && server !== this.server && server !== this.asked) this.forget();
    if (this.active && this.asked === undefined) void this.loadOwn();
  }

  /** The agents are others now: one that starts or stops may do so for its schedule. */
  sessions(): void {
    this.computer();
    if (!this.active) return;
    for (const id of this.own.keys()) this.watch(id);
    this.show();
  }

  /** Reads a schedule once more when its agent has started or stopped since. */
  private watch(id: string): void {
    const agent = this.agentOf(id);
    if (!this.active || !agent || !this.isHere()) return;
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
    if (action.do === "schedules_reload") {
      await this.load();
      // Beside another place the list is sent once, when it is read.
      return this.show(true);
    }
    this.rule.mayChange();
    const { id, do: what } = action;
    const schedule = this.own.get(id);
    if (!schedule) throw new AppProblem(this.hub?.schedules.some((s) => s.id === id) ? "refused" : "not_found", "Not a schedule of an agent.");
    const before = this.doing.get(id);
    if (before) throw new AppProblem(before.state === "unknown" ? "no_answer" : "already_running", "The action before is not over.");
    // Its run would only fail.
    if (what === "run_now" && schedule.does === "wakes" && this.sessionOf(schedule.agent_id)?.busy) throw new AppProblem("agent_busy");
    const call: Act = { do: "schedule_act", schedule: id, body: { request_id: crypto.randomUUID(), server_id: this.server!, action: what === "run_now" ? "run" : what, check: schedule.check } };
    const now: Doing = { action: what, state: "sending" };
    this.doing.set(id, now);
    this.show();
    try {
      await this.send(call);
      if (what === "run_now") await this.look(id);
    } catch (error) {
      if (isUnsure(error)) {
        now.state = "unknown";
        this.show();
        void this.again(call, now);
        throw new AppProblem("no_answer");
      }
      await this.look(id);
      throw error;
    } finally {
      if (now.state === "sending" && this.doing.get(id) === now) this.doing.delete(id);
      this.show();
    }
  }

  private async send(call: Act): Promise<void> {
    const schedule = readActed(await this.ask(call));
    if (call.body.server_id === this.server) this.take(schedule);
  }

  /** The hub does a request only once, so the same one again tells what became of it. */
  private async again(call: Act, doing: Doing): Promise<void> {
    await new Promise((resolve) => setTimeout(resolve, AGAIN));
    if (this.doing.get(call.schedule) !== doing) return;
    // "Only read" may have been set since.
    if (!this.rule.reads()) await this.send(call).catch(() => {});
    await this.settle(call.schedule);
  }

  /** What became of it shows in the schedule. */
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

  private connected(): string | null {
    return this.paseo().listed().computer?.server ?? null;
  }

  /** Whether the agents of the list are those of the schedules. */
  private isHere(): boolean {
    return this.server !== null && this.connected() === this.server;
  }

  private sessionOf(agent: string | null) {
    return agent !== null && this.isHere() ? this.paseo().session(agent) : undefined;
  }

  private async ask(call: HubCall): Promise<HubAnswer> {
    const { success, data } = HubAnswer.safeParse(await this.context.ask({ service: "hub", call }));
    if (!success) throw new AppProblem("bad_answer");
    return data;
  }

  private load(): Promise<void> {
    this.reading ??= Promise.all([this.loadOwn(), this.loadHub()]).then(() => {
      this.reading = null;
    });
    return this.reading;
  }

  private async loadHub(): Promise<void> {
    this.readings += 1;
    this.show();
    try {
      this.hub = read(HubSchedules, await this.ask({ do: "schedules" }));
      this.info.hub = { current: true, at: new Date().toISOString(), problem: null };
    } catch (error) {
      this.info.hub = { ...this.info.hub, current: false, problem: trouble(codeOf(error)) };
    }
    this.readings -= 1;
    this.show();
  }

  private async loadOwn(): Promise<void> {
    const round = ++this.round;
    const server = (this.asked = this.connected());
    this.readings += 1;
    this.show();
    try {
      const list = readAgentSchedules(await this.ask({ do: "agent_schedules", ...of(server) }));
      if (round !== this.round) return;
      const before = new Map(this.own);
      this.own.clear();
      for (const schedule of list.schedules) {
        const { check, prompt } = before.get(schedule.id) ?? {};
        this.own.set(schedule.id, { ...schedule, prompt: check === schedule.check ? prompt : null });
      }
      for (const id of this.runs.keys()) if (!this.own.has(id)) this.runs.delete(id);
      this.unreadable.clear();
      this.server = list.server_id;
      this.why = null;
      this.info.paseo = { current: true, at: list.at, problem: null };
    } catch (error) {
      if (round !== this.round) return;
      const code = codeOf(error);
      this.why = code === "not_known" || code === "not_supported" ? "not_yet" : code === "server_not_supported" ? "not_here" : null;
      this.info.paseo = this.why ? unread() : { ...this.info.paseo, current: false, problem: trouble(code) };
      if (this.why) this.own.clear();
      return;
    } finally {
      this.readings -= 1;
      this.show();
    }
    for (const id of this.doing.keys()) void this.settle(id);
    void this.fill(round);
  }

  /** The last runs, a few at a time; the list is shown already. */
  private async fill(round: number): Promise<void> {
    this.cut = false;
    const all = [...this.own.values()];
    const finished = all.filter((s) => s.status === "finished").sort((a, b) => (b.last_run_at ?? "").localeCompare(a.last_run_at ?? ""));
    const wanted = [...all.filter((s) => s.status !== "finished"), ...finished.slice(0, FINISHED_READ)].map((s) => s.id);
    const opened = this.opened?.id;
    const queue = [...new Set(opened !== undefined && this.own.has(opened) ? [opened, ...wanted] : wanted)];
    const worker = async () => {
      for (let id = queue.shift(); id !== undefined && round === this.round; id = queue.shift()) {
        if (!this.active) {
          this.cut = true;
          return;
        }
        // Without the hub or the computer the others would fail too.
        if (!(await this.look(id)) && isAway(this.unreadable.get(id)?.code)) queue.length = 0;
      }
    };
    await Promise.all(Array.from({ length: AT_ONCE }, worker));
  }

  private take(schedule: AgentSchedule): void {
    if (this.own.has(schedule.id)) this.own.set(schedule.id, { ...this.own.get(schedule.id)!, ...schedule });
  }

  /** Reads one schedule of an agent with its runs. False when it could not be read. */
  private async look(id: string): Promise<boolean> {
    const { server } = this;
    if (!this.own.has(id)) return false;
    try {
      const { schedule, runs } = readAgentSchedule(await this.ask({ do: "agent_schedule", schedule: id, ...of(server) }));
      if (server !== this.server || !this.own.has(id)) return false;
      this.take(schedule);
      this.runs.set(id, runs);
      this.unreadable.delete(id);
      this.watch(id);
    } catch (error) {
      if (server !== this.server) return false;
      const code = codeOf(error);
      if (code !== "not_found") {
        this.unreadable.set(id, trouble(code));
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
    const { does, agent_id } = this.own.get(id)!;
    return does === "wakes" ? agent_id : (this.runs.get(id)?.find((r) => r.status === "running")?.agent_id ?? null);
  }

  private newest(id: string): AgentRun[] {
    return [...(this.runs.get(id) ?? [])].sort((a, b) => b.started_at.localeCompare(a.started_at));
  }

  private ownRow(s: AgentSchedule): Schedule {
    const last = this.newest(s.id)[0];
    const doing = this.doing.get(s.id);
    const { status: state, cadence, max_runs: times } = s;
    const may = state !== "finished" && !doing && this.info.paseo.current && !this.rule.reads();
    return {
      id: s.id,
      path: pathOf("sessions", "schedules", "paseo", s.id),
      source: label(SOURCES, "paseo"),
      title: s.name?.trim() || (s.prompt ?? s.preview)?.replace(/\s+/g, " ").trim().slice(0, 80) || UNNAMED,
      state: label(SCHEDULE_STATES, state),
      does: label(DOES, s.does),
      agent: s.does === "wakes" && s.agent_id !== null ? { path: pathOf("sessions", s.agent_id), title: this.sessionOf(s.agent_id)?.title ?? null } : null,
      rule: `${"cron" in cadence ? cronInWords(cadence.cron) : everyInWords(cadence.every_ms)}${times ? `, ${times} time${times === 1 ? "" : "s"}` : ""}`,
      zone: "cron" in cadence ? (cadence.timezone ?? null) : null,
      next: state === "active" ? s.next_run_at : null,
      startsNothing: false,
      last: last ? { known: true, at: last.started_at, state: label(RUN_STATES, last.status) } : s.last_run_at ? { known: true, at: s.last_run_at, state: null } : null,
      can: may ? [...(last?.status === "running" ? [] : (["run_now"] as const)), state === "paused" ? "resume" : "pause"] : [],
      runNote: state === "finished" ? null : this.noteOf(s),
      doing: doing ? { ...doing } : null,
    };
  }

  private noteOf({ id, max_runs: times }: AgentSchedule): string | null {
    if (!times) return null;
    const runs = this.runs.get(id);
    if (!runs || runs.length >= RUNS_GIVEN) return `This uses up one of its ${times} runs.`;
    const left = times - runs.filter((r) => r.status !== "running").length;
    return left <= 1 ? "This uses up its last run. After it the schedule is finished." : `This uses up one of its ${times} runs; ${left} are left.`;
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

  private show(beside = false): void {
    if (!this.active && !beside) return;
    const { why } = this;
    const rows = [...[...this.own.values()].map((s) => this.ownRow(s)), ...(this.hub?.schedules ?? []).map((s) => this.hubRow(s))];
    const is = (s: Schedule, state: keyof typeof SHOWN_STATES) => (state === "failed" ? s.last?.state?.code === "failed" : s.state.code === state);
    const { source, does, state } = this.filter;
    const count = <T extends string>(texts: Record<T, string>, fits: (s: Schedule, code: T) => boolean) =>
      (Object.keys(texts) as T[]).map((code) => ({ ...label(texts, code), count: rows.filter((s) => fits(s, code)).length }));
    const order = { active: 0, paused: 1, finished: 2 };
    const time = (a: Schedule, b: Schedule) =>
      a.state.code === "active" ? (a.next ?? "~").localeCompare(b.next ?? "~") : a.state.code === "finished" ? (b.last?.at ?? "").localeCompare(a.last?.at ?? "") : 0;
    const loading = this.readings > 0;
    this.give({
      type: "schedules",
      sources: [
        { source: label(SOURCES, "paseo"), ...this.info.paseo, why: why && label(WHY, why) },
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
      message: s.prompt ?? null,
      ends: s.expires_at || s.max_runs ? { at: s.expires_at, times: s.max_runs } : null,
      runs: this.newest(id).map((run) => {
        const agent = run.agent_id ?? (s.does === "wakes" ? s.agent_id : null);
        return {
          id: run.id,
          at: run.started_at,
          ended: run.ended_at,
          state: label(RUN_STATES, run.status),
          text: oneLine(run.text),
          session: agent !== null && this.isHere() ? pathOf("sessions", agent) : null,
          archived: agent !== null && this.isHere() && current && !this.paseo().session(agent),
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

function oneLine(text: string | null): string | null {
  const line = (text ?? "").replace(/^\s*(#+|[-*>])\s+/gm, "").replace(/\s+/g, " ").trim();
  return line === "" ? null : line.length > TEXT ? `${line.slice(0, TEXT - 1)}…` : line;
}

const isAway = (code: string | undefined) => code === "unreachable" || code === "server_offline";
const of = (server: string | null) => (server === null ? {} : { server_id: server });
