// The schedules of the agents and of the hub in one list: what the module "sessions" adds to the session contract. Both
// come through the hub; its reminders and tasks at home are only read here.
import * as z from "zod";
import { named } from "../../../contract.ts";
import { labelled, Trouble } from "../../contract.ts";

const time = z.string().describe("ISO 8601, UTC");
const text = z.string();

export const SOURCES = { paseo: "Your agents", hub: "AI Hub app" };
export const DOES = { wakes: "Wakes an agent", starts: "Starts a new agent", reminds: "Reminds you", home: "Task at home", chat: "Handed to a chat" };
export const SCHEDULE_STATES = { active: "Active", paused: "Paused", finished: "Finished" };
export const RUN_STATES = { running: "Running", succeeded: "Succeeded", failed: "Failed" };
export const SHOWN_STATES = { active: "Active", failed: "Last run failed", paused: "Paused", finished: "Finished" };
export const WHY = {
  not_yet: "The schedules of your agents are not shown: AI Hub is too old to give them.",
  not_here: "The schedules of your agents are not shown: AI Hub does not run on that computer.",
};
const enumOf = <T extends string>(texts: Record<T, string>) => z.enum(Object.keys(texts) as [T, ...T[]]);
const codes = <T extends string>(texts: Record<T, string>) => labelled(enumOf(texts));
export type Does = keyof typeof DOES;
export type Why = keyof typeof WHY;

export const CAN_SCHEDULE = ["run_now", "pause", "resume"] as const;

export const ScheduleFilter = z.object({
  source: enumOf(SOURCES).nullable(),
  does: enumOf(DOES).nullable(),
  state: enumOf(SHOWN_STATES).nullable(),
});
export type ScheduleFilter = z.infer<typeof ScheduleFilter>;

const RunStateLabel = codes(RUN_STATES);

export const Schedule = named(
  "Schedule",
  z.object({
    id: text,
    path: text.describe("The place that opens it."),
    source: codes(SOURCES),
    title: text,
    state: codes(SCHEDULE_STATES),
    does: codes(DOES),
    agent: z.object({ path: text, title: text.nullable().describe("Null: not in the list of agents.") }).nullable().describe("The agent it wakes."),
    rule: text.describe("When it runs, in words."),
    zone: text.nullable().describe("The time zone of the rule."),
    next: time.nullable(),
    startsNothing: z.boolean().describe("A task at home while the automatic work of AI Hub is stopped."),
    last: z.object({
      known: z.boolean().describe("False: the hub does not tell it here."),
      at: time.nullable(),
      state: RunStateLabel.nullable().describe("Null: not read, or not read yet. The list comes first."),
    }).nullable().describe("The last run. Null: none yet."),
    can: z.array(z.enum(CAN_SCHEDULE)).describe("What can be done now. Nothing for one of the AI Hub app, with `readOnly`, or while `doing` is there."),
    runNote: text.nullable().describe("To say before `run_now`: that it uses up one of a limited number of runs."),
    doing: z.object({ action: z.enum(CAN_SCHEDULE), state: z.enum(["sending", "unknown"]) }).nullable()
      .describe("unknown: there was no answer, so it may have been done. The same request is given once more, which the hub never does twice; then the schedule is read."),
  }),
);
export type Schedule = z.infer<typeof Schedule>;

const choice = <T extends string>(texts: Record<T, string>) => z.array(z.object({ code: enumOf(texts), label: z.string(), count: z.number().int() }));

export const SchedulesPart = z.object({
  type: z.literal("schedules"),
  sources: z.array(z.object({
    source: codes(SOURCES),
    current: z.boolean().describe("False: not read yet, or the last reading failed."),
    at: time.nullable().describe("When it was read."),
    problem: Trouble.nullable(),
    why: codes(WHY).nullable().describe("Set when its schedules cannot be shown there. To show as one line; it is no error."),
  })),
  loading: z.boolean(),
  readOnly: z.literal(true).optional(),
  stopped: z.boolean().describe("The automatic work of AI Hub is stopped: its tasks at home start nothing."),
  total: z.number().int().describe("Without the filter."),
  filter: ScheduleFilter,
  choices: z.object({ source: choice(SOURCES), does: choice(DOES), state: choice(SHOWN_STATES) }),
  schedules: z.array(Schedule).describe("Those of the filter: the next run first, then the paused ones, then the finished ones, the newest first."),
}).describe("The list. Comes while the place is `sessions/schedules` or a schedule of it.");
export type SchedulesPart = z.infer<typeof SchedulesPart>;

export const SchedulePart = z.object({
  type: z.literal("schedule"),
  path: text,
  loading: z.boolean(),
  problem: Trouble.nullable().describe("Its runs could not be read."),
  schedule: Schedule.nullable().describe("Null when not `loading`: it does not exist, or cannot be read; see `sources`."),
  message: text.nullable().describe("What the agent gets, or the text of the reminder or task. Null: not read yet."),
  ends: z.object({ at: time.nullable(), times: z.number().int().nullable() }).nullable().describe("Null: never."),
  runs: z.array(z.object({
    id: text,
    at: time,
    ended: time.nullable(),
    state: RunStateLabel,
    text: text.nullable().describe("The first 200 characters of its result, or of the reason why it failed."),
    session: text.nullable().describe("The place of its conversation."),
    archived: z.boolean().describe("The agent is no longer in the list. Paseo archives one that a schedule started after its run, unless told otherwise."),
  })).describe("The newest first, at most 20. Empty for one of the hub."),
  hub: z.object({
    activeHours: text.nullable(),
    runsAs: text.nullable(),
    missed: z.object({ run: z.enum(["latest", "all"]), maxLateMin: z.number().int() }).nullable(),
    labels: z.array(text),
    madeBy: text.nullable(),
    changedBy: text.nullable(),
  }).nullable().describe("Only for one of the AI Hub app. It is changed in the AI Hub app."),
}).describe("The opened schedule.");
export type SchedulePart = z.infer<typeof SchedulePart>;

const id = text.describe("`id` of a schedule of the source `paseo`.");
export const SCHEDULE_ACTIONS = [
  z.strictObject({ do: z.literal("schedules_filter"), ...ScheduleFilter.shape }).describe("Filters the part `schedules`. Null: all. Not kept."),
  z.strictObject({ do: z.literal("schedules_reload") }).describe("Reads the schedules again. Opening the place reads them anyway. While another place is in front, the list is sent once, without the state of the last runs that were not read yet."),
  z.strictObject({ do: z.literal("run_now"), id })
    .describe("Runs a schedule once, now. Done means started, not finished. `agent_busy`: its agent works, and nothing was sent. `no_answer`: it may have started."),
  z.strictObject({ do: z.literal("pause"), id }).describe("A run that goes on is not stopped."),
  z.strictObject({ do: z.literal("resume"), id }),
];
export type ScheduleAction =
  | ({ do: "schedules_filter" } & ScheduleFilter)
  | { do: "schedules_reload" }
  | { do: (typeof CAN_SCHEDULE)[number]; id: string };

const NAMES: ReadonlySet<string> = new Set(SCHEDULE_ACTIONS.map((action) => action.shape.do.value));
export const isScheduleAction = (action: { do: string }): action is ScheduleAction => NAMES.has(action.do);
