// The agents of a computer in the requester's folders: what the module "sessions" adds to the session contract. The
// folders, labels and what waits are at the hub (its contract, versions 1.27 and 1.28); the sessions come from Paseo.
import * as z from "zod";
import { named, Question } from "../../../contract.ts";
import { labelled, Trouble } from "../../contract.ts";

const time = z.string().describe("ISO 8601, UTC");
const text = z.string();

export const STATES = { waiting: "Waiting for you", working: "Working", failed: "Failed", done: "Finished, not seen yet", idle: "Idle" };
export const HOST_STATES = { running: "Running", not_answering: "Does not answer", unknown: "Not known" };
export const KINDS = {
  permission: "Permission", question: "Question", message: "Message", decision: "Decision", sign_in: "Sign-in", check: "Check",
  claude_code: "Claude Code request", blocked: "Cannot go on without you", other: "Waits for you",
};
export const OVERVIEW = { waiting: "Waiting for you", working: "Working now", failed: "Failed", rest: "Idle and done" };
const codes = <T extends string>(texts: Record<T, string>) => labelled(z.enum(Object.keys(texts) as [T, ...T[]]));
const label = <T extends string>(texts: Record<T, string>, code: T) => ({ code, label: texts[code] });
export const stateOf = (code: keyof typeof STATES) => label(STATES, code);
export const hostStateOf = (code: keyof typeof HOST_STATES) => label(HOST_STATES, code);
export const kindOf = (code: keyof typeof KINDS) => label(KINDS, code);

export const CAN = ["move", "label", "keep", "persistent", "archive"] as const;

export const WaitingFor = named(
  "WaitingFor",
  z.object({
    id: text.describe("Unique among what waits."),
    kind: codes(KINDS),
    text: text.describe("What is asked, in the words of who asks."),
    since: time.nullable(),
    server: text.nullable(),
    agent: text.nullable().describe("The session that asks: the agent itself, or a helper of it."),
    title: text.nullable().describe("The title of that session."),
    path: text.nullable().describe("The place to open; null when there is none in this app."),
    request: text.nullable().describe("For `reply` and `deny`, together with `agent` as the session."),
    questions: z.array(Question).describe("What `reply` answers."),
    can: z.array(z.enum(["reply", "deny", "refuse"])).describe("What can be done here. `refuse` is the action `deny` without a `note`, for a request at the hub: it has no way to give a reason. A permission can be refused, never given: that takes the AI Hub app on the phone, as does everything without an entry here."),
  }),
);
export type WaitingFor = z.infer<typeof WaitingFor>;

export const AgentRow = named(
  "AgentRow",
  z.object({
    key: text.describe("Unique over all computers. For `fold`, and as the key of the row."),
    server: text.nullable().describe("The computer. Null: not known, which does not mean this one."),
    id: text.describe("The session id; unique on its computer only."),
    title: text,
    path: text.describe("Opens the conversation."),
    folder: text.nullable().describe("Id of its folder; null: in none."),
    state: codes(STATES).describe("waiting: also when only a helper of it waits."),
    waiting: z.array(WaitingFor).describe("Its own and those of its helpers, the oldest first."),
    line: text.nullable().describe("One line on what it asks, or why it failed. Null when nothing is known, as for a working agent."),
    labels: z.array(text).describe("Its labels, without `keep` and `persistent`."),
    keep: z.boolean(),
    persistent: z.boolean(),
    activeAt: z.string().describe("ISO 8601, UTC, to the minute."),
    helpers: z.array(z.object({
      id: text,
      title: text,
      path: text,
      state: codes(STATES),
      parent: text.describe("The session that started it."),
      depth: z.number().int().describe("1: started by the agent itself."),
    })).describe("Agents it started, and those that they started, each after its parent."),
    can: z.array(z.enum(CAN)).describe("The actions its computer can do for it. Offer no other. `actions` of the computer tells why one is missing."),
    shown: z.boolean().describe("Passes the filter."),
    open: z.boolean().describe("Its helpers are shown."),
  }),
);
export type AgentRow = z.infer<typeof AgentRow>;

const directories = z.array(z.object({ server: text, path: text })).describe("The usual project directory for each computer.");
export const Folder = named(
  "Folder",
  z.object({
    id: text.nullable().describe("Null: the agents without a folder. It comes last, and cannot be changed."),
    key: text.describe("For `fold`."),
    name: text,
    parent: text.nullable(),
    depth: z.number().int().describe("0 at the top."),
    names: z.array(text).describe("The names from the top down to this one."),
    rev: z.number().int().describe("Goes back with a change, so that a newer one of somebody else is not lost."),
    labels: z.array(text),
    directories,
    updatedAt: time.nullable(),
    agents: z.array(text).describe("Keys of the agents directly in it that pass the filter, in order."),
    counts: z.object({ agents: z.number().int(), shown: z.number().int(), waiting: z.number().int(), working: z.number().int(), failed: z.number().int() })
      .describe("Of the agents in it and in the folders below. All but `shown` without the filter."),
    shown: z.boolean().describe("False: the filter leaves nothing of it."),
    colour: z.number().int().nullable().describe("Tells folders apart: take it modulo the number of colours there are for folders. It comes from the id alone, so it is the same on every device and stays whatever happens to other folders; two folders can have the same colour. Null for the agents without a folder."),
    open: z.boolean(),
  }),
);
export type Folder = z.infer<typeof Folder>;

export const Host = named(
  "Host",
  z.object({
    server: text.nullable(),
    name: text,
    here: z.boolean().describe("The computer these sessions come from."),
    state: codes(HOST_STATES),
    problem: Trouble.nullable(),
    lastSeen: time.nullable(),
    actions: z.array(z.enum(CAN)).nullable().describe("What it can do. Null: not known, which is not the same as nothing."),
    waitingKnown: z.boolean().describe("False: what waits there is not known. Never show it as nothing."),
  }),
);
export type Host = z.infer<typeof Host>;

export const Filter = z.strictObject({
  labels: z.array(text).describe("Agents with at least one of them, compared without case."),
  waiting: z.boolean().describe("Only agents that wait for the requester. With more than one state, an agent in any of them passes; `labels` have to fit as well."),
  working: z.boolean().optional().describe("Only agents that work. Not there: false."),
  failed: z.boolean().optional().describe("Only agents that failed. Not there: false."),
});
export type Filter = z.infer<typeof Filter>;

export const AgentsPart = z.object({
  type: z.literal("agents"),
  current: z.boolean().describe("False: the sessions, the folders or both are from before."),
  loading: z.boolean().describe("The hub is being asked."),
  problem: Trouble.nullable().describe("Why the hub could not be read. The connection to the computer has a part of its own."),
  at: time.nullable().describe("When the hub was read last."),
  lost: z.object({ since: time.nullable().describe("Null: not known.") }).nullable()
    .describe("Set when there is no connection to the computer, a few seconds after it was lost: the states of the agents are those of `since`. Say so, whatever the hub says about the computer."),
  readOnly: z.literal(true).optional()
    .describe("Set when nothing may be changed, neither at the hub nor on the computer. Every `can` is empty then and each change is refused: offer none, also not for folders, and say so."),
  foldersKnown: z.boolean().describe("False: the folders were never read. Then every agent seems to be in none: say that they are not known."),
  most: z.number().int().describe("How many folders there can be."),
  hosts: z.array(Host),
  filter: Filter,
  counts: z.object({
    agents: z.number().int(),
    shown: z.number().int(),
    waiting: z.number().int(),
    working: z.number().int(),
    failed: z.number().int(),
    waitingHidden: z.number().int().describe("Agents that wait and that the filter leaves out. Say so."),
  }).describe("Agents that nobody started, each with its helpers as one. All but `shown` without the filter."),
  labels: z.array(z.object({ label: text, count: z.number().int() })).describe("Every label of an agent, to filter by."),
  folders: z.array(Folder).describe("Each before the folders in it, in the order to show; the one for agents without a folder last."),
  agents: z.array(AgentRow).describe("All of them, also those the filter leaves out."),
  overview: z.array(z.object({ code: z.enum(Object.keys(OVERVIEW) as [keyof typeof OVERVIEW, ...(keyof typeof OVERVIEW)[]]), label: text, agents: z.array(text) }))
    .describe("The agents that pass the filter once more by state, as keys. Those that wait longest come first."),
  others: z.array(WaitingFor).describe("What waits and belongs to none of these agents."),
}).describe("The agents in their folders. Comes after the action `agents`, and then on each change. Holds everything the first screens need.");
export type AgentsPart = z.infer<typeof AgentsPart>;

const server = text.describe("`server` of the agent.");
const agent = text.describe("Its `id`.");
const folder = text.describe("Id of a folder.");
const rev = z.number().int().describe("`rev` of the folder as it was shown.");
const name = text.min(1).max(80);
const labels = z.array(text.max(40)).max(20);
const change = {
  labels: labels.optional(),
  directories: z.array(z.strictObject({ server: text, path: text.nullable() })).optional().describe("Only the computers to change; null takes the directory away."),
};
const parent = text.nullable().optional().describe("Null: at the top.");

export const AGENT_ACTIONS = [
  z.strictObject({ do: z.literal("agents") }).describe("Reads the folders and what waits, and from now on shows the part `agents`. Once per window, and to read again. The result comes when it was read."),
  z.strictObject({ do: z.literal("filter"), ...Filter.shape }).describe("Filters the part `agents`. Kept."),
  z.strictObject({ do: z.literal("fold"), row: text.describe("`key` of the folder or agent."), open: z.boolean() }).describe("Opens or closes a folder, or the helpers of an agent. Kept."),
  z.strictObject({ do: z.literal("folder_new"), name, parent, ...change, request: z.uuid().describe("New for each folder, the same when it is tried again: then it is not made twice.") })
    .describe("Makes a folder. The result has its id as `folder`."),
  z.strictObject({ do: z.literal("folder_change"), folder, rev, name: name.optional(), parent, order: z.number().optional().describe("Its place among the folders beside it."), ...change })
    .describe("Changes a folder: only the fields that are there."),
  z.strictObject({ do: z.literal("folder_delete"), folder, rev }).describe("Deletes a folder. The folders and agents in it move one level up."),
  z.strictObject({ do: z.literal("move"), server, agent, folder: text.nullable().describe("Null: into none.") }).describe("Puts an agent into a folder."),
  z.strictObject({ do: z.literal("label"), server, agent, add: labels, remove: labels }).describe("Changes the labels of an agent. `keep` and `persistent` have actions of their own."),
  z.strictObject({ do: z.literal("keep"), server, agent, on: z.boolean() }).describe("Keeps an agent from being cleaned up."),
  z.strictObject({ do: z.literal("archive"), server, agent })
    .describe("Archives an agent and its helpers: they leave the lists, their history stays. Ask the user before. While one of them is active, or the agent is kept, all of it is refused as `refused`, with the hub's words in `refusal`. It cannot be taken back here."),
  z.strictObject({ do: z.literal("persistent"), server, agent, on: z.boolean() })
    .describe("Has an agent woken every 30 minutes until its work is done, which uses what its provider allows. Ask the user before it is switched on."),
];
export type AgentAction =
  | { do: "agents" }
  | ({ do: "filter" } & Filter)
  | { do: "fold"; row: string; open: boolean }
  | ({ do: "folder_new"; name: string; request: string } & Change)
  | ({ do: "folder_change"; folder: string; rev: number; name?: string; order?: number } & Change)
  | { do: "folder_delete"; folder: string; rev: number }
  | { do: "move"; server: string; agent: string; folder: string | null }
  | { do: "label"; server: string; agent: string; add: string[]; remove: string[] }
  | { do: "archive"; server: string; agent: string }
  | { do: "keep" | "persistent"; server: string; agent: string; on: boolean };
type Change = { parent?: string | null; labels?: string[]; directories?: { server: string; path: string | null }[] };

const NAMES: ReadonlySet<string> = new Set(AGENT_ACTIONS.map((action) => action.shape.do.value));
export const isAgentAction = (action: { do: string }): action is AgentAction => NAMES.has(action.do);
