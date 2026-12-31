// What the module "dashboard" says to an interface.
import * as z from "zod";
import { named } from "../../../contract.ts";
import { labelled, Trouble } from "../../contract.ts";

export const State = z.enum(["planned", "active", "implemented", "cancelled", "unknown"]);
export type State = z.infer<typeof State>;
export const Who = z.enum(["you", "agent", "outside", "none"]).describe("Who has to act, as the hub says. you: waiting on the requester. agent: one is running. outside: an agent recorded something else that it waits for.");
export type Who = z.infer<typeof Who>;

const path = z.string().describe("Where `go` leads.");

export const Waiting = named(
  "Waiting",
  z.object({
    id: z.string().describe("For `review`, as it is. Different for each one."),
    kind: labelled(z.enum(["permission", "claude_code", "question", "message", "decision", "sign_in", "check", "outside", "other"])),
    reason: z.string().describe("Short; for one line."),
    session: path.nullable().describe("The session it belongs to, such as to answer a question there."),
    since: z.string().nullable().optional().describe("ISO 8601. Null: not known."),
    server: z.string().nullable().optional().describe("The computer of the session. Null: not known, which does not mean this one."),
    agent: z.string().nullable().optional().describe("The id of the session. With `server` and `request` it finds the same thing in the part `agents` of the module sessions."),
    title: z.string().nullable().optional().describe("The title of the session, when it is one of the objective's own."),
    request: z.string().nullable().optional().describe("The request in the session."),
  }),
  "One open thing: for the requester, or, in `outside`, for something else.",
);

export const Objective = named(
  "Objective",
  z.object({
    id: z.string(),
    title: z.string(),
    path,
    folder: z.string().describe("Where it is written down, such as `objectives/<name>`."),
    state: labelled(State),
    next: z.string().nullable().describe("The next step, in the words of the objective."),
    who: labelled(Who),
    waiting: z.array(Waiting).describe("For the requester."),
    outside: z.array(Waiting).describe("Waits for something else. Not for `review`."),
    sessions: z.array(
      z.object({
        title: z.string(),
        state: labelled(z.enum(["running", "idle", "closed", "error", "unknown"])),
        path,
        server: z.string().nullable().optional().describe("Its computer. Null: not known."),
        activeAt: z.string().nullable().describe("ISO 8601."),
        children: z.object({ total: z.number().int(), running: z.number().int() }).describe("Agents it started."),
      }),
    ),
    main: z
      .object({
        state: labelled(z.enum(["assigned", "unassigned", "unavailable"])),
        checked: z.boolean().describe("False: the hub could not check that the agent is still there."),
        why: labelled(z.enum(["gone", "error"])).nullable().describe("Why it is unavailable, and what to do."),
        title: z.string().nullable(),
        path: path.nullable(),
      })
      .nullable()
      .describe("The agent the requester talks to about it. Null: no single one."),
    coordinator: path.describe("Where a message to the coordinator is written."),
  }),
);
export type Objective = z.infer<typeof Objective>;

const choice = <T extends z.ZodType>(code: T) => z.object({ code, label: z.string(), count: z.number().int() });
const fresh = {
  current: z.boolean().describe("False: the objectives are from before, or not read yet."),
  problem: Trouble.nullable().describe("Why it could not be read the last time."),
  stale: z.boolean().describe("The hub itself has no fresh news from the computer: what runs may be old. See `at`."),
  at: z.string().nullable().describe("The time of the hub's picture, ISO 8601. Null: there is none yet."),
  committedAt: z.string().nullable().describe("The time of the version the objectives were read from, ISO 8601. Null: not known."),
};

export const Part = named(
  "DashboardPart",
  z.discriminatedUnion("type", [
    z.object({
      type: z.literal("list"),
      ...fresh,
      filter: z.object({ who: Who.nullable(), state: State.nullable() }),
      choices: z.object({ who: z.array(choice(Who)), state: z.array(choice(State)) }).describe("What can be filtered by, counted without the filter."),
      objectives: z.array(Objective).describe("With the filter, in the order to show."),
      total: z.number().int().describe("Without the filter."),
      unlinked: z.object({ label: z.string(), waiting: z.array(Waiting) }).describe("Waits for the requester and belongs to no objective. Not touched by the filter. Fresh even when the problem is `objectives_unknown`."),
    }),
    z.object({
      type: z.literal("objective"),
      ...fresh,
      id: z.string(),
      objective: Objective.nullable().describe("Null: not read yet, or, when `current`, no longer there."),
    }).describe("The one the path names."),
  ]),
  "Parts of the module dashboard. Each one replaces the one before of its type.",
);
export type Part = z.infer<typeof Part>;

export const Action = named(
  "DashboardAction",
  z.discriminatedUnion("do", [
    z.strictObject({ do: z.literal("filter"), who: Who.nullable(), state: State.nullable() }).describe("Shows only these; null for all. Kept."),
    z.strictObject({ do: z.literal("reload") }).describe("Reads it now. Its result comes when it was read."),
    z.strictObject({ do: z.literal("review"), item: z.string() }).describe("Opens the host's own window for one thing that waits. `unavailable`: say that it is answered in AI Hub."),
  ]),
  "Actions of the module dashboard.",
);
export type Action = z.infer<typeof Action>;
