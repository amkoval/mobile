// What the module "sessions" says to an interface: the session contract (../../../contract.ts), without the parts that
// belong to the shell or the host. Which conversation is open follows from the path, so there is no `open` and `close`.
import * as z from "zod";
import { Command, ConnectionStatus, ConversationState, Event, Group, GroupBy, Item, named, Outgoing, ProblemCode, SendMode, SessionState, ViewOptions } from "../../../contract.ts";
import { AGENT_ACTIONS, type AgentAction, AgentsPart } from "./agents-contract.ts";
import { SCHEDULE_ACTIONS, type ScheduleAction, SchedulePart, SchedulesPart } from "./schedules-contract.ts";
import { NewAgentChoicesPart, NewAgentPart, OwnSource, SOURCE_ACTIONS, type SourceAction, SourcesPart } from "./sources-contract.ts";

const SHARED = ["view", "older", "detail", "speech", "find", "reveal", "draft", "send", "release", "resend", "discard", "stop", "seen"] as const;
type SharedCommand = Extract<Command, { do: (typeof SHARED)[number] }>;
type WithoutId<C> = C extends { id: string } ? Omit<C, "id" | "again"> : never;
const shared = Command.options
  .filter((o) => (SHARED as readonly string[]).includes(o.shape.do.value))
  .map((o) => {
    const { id: _, again: __, message, ...shape } = o.shape as z.ZodRawShape;
    // An interface always chooses the id of a message: that is what makes sending it a second time safe.
    const id = o.shape.do.value === "send" ? { message: z.uuid().describe("Its id, a random UUID, new for each message.") } : message ? { message } : {};
    return z.strictObject({ ...shape, ...id }).describe(o.description ?? "");
  }) as unknown as z.ZodType<WithoutId<SharedCommand>>[];

const session = z.string().describe("Session id.");
const request = z.string().describe("Id of an open request of this session.");
const own = [
  z.strictObject({
    do: z.literal("reply"),
    session,
    request,
    answers: z.record(z.string(), z.string()).describe('Per question key; several labels are joined with ", ".'),
  }).describe("Answers a request of the kind `question`, and no other: it never counts as an allow."),
  z.strictObject({ do: z.literal("deny"), session, request, note: z.string().optional().describe("The reason; the agent reads it.") }).describe("Refuses a request."),
  z.strictObject({ do: z.literal("review"), session, request }).describe("Opens the host's own window for a request. Only there it can be allowed."),
  z.strictObject({ do: z.literal("link"), url: z.string() }).describe("Opens a link of a text."),
  z.strictObject({ do: z.literal("dictate"), session }).describe(
    "Opens the microphone and has the speech written down by Paseo on the computer. The result comes when it is over: `text` belongs into the message field of this session, wherever the user is by then. " +
      "Nothing is sent, and a spoken word answers no request. One at a time. The sound is kept nowhere.",
  ),
  z.strictObject({ do: z.literal("dictated") }).describe("Ends the dictation: what was said becomes its text."),
  z.strictObject({ do: z.literal("undictate") }).describe("Drops the dictation. Its result has an empty `text`."),
];

export const Action = named("SessionsAction", z.union([...own, ...shared, ...(AGENT_ACTIONS as unknown as z.ZodType<AgentAction>[]), ...(SCHEDULE_ACTIONS as unknown as z.ZodType<ScheduleAction>[]), ...(SOURCE_ACTIONS as unknown as z.ZodType<SourceAction>[])]), "Actions of the module sessions. Those of the session contract mean the same as there.");
export type Action = z.infer<typeof Action>;

const texts = <T extends string>(codes: readonly T[], label: Record<T, string>) => ({
  schema: z.record(z.enum(codes as [T, ...T[]]), z.string()),
  label,
});
const states = texts(SessionState.options, { needs_input: "Waiting for you", failed: "Failed", running: "Working", attention: "Finished, not seen yet", done: "Done" });
const connection = texts(ConnectionStatus.shape.state.options, {
  off: "Not connected", connecting: "Connecting", online: "Connected", offline: "The computer cannot be reached", refused: "The computer refused the connection",
});
const sync = texts(ConversationState.shape.sync.options, { loading: "Loading", live: "Up to date", behind: "May be old", gone: "This session no longer exists" });
const modes = texts(SendMode.options, { now: "Send now", interrupt: "Stop and send", after: "Send after this turn" });
const outgoing = texts(Outgoing.shape.state.options, { waiting: "Waits for the connection", held: "Held", sending: "Sending", failed: "Not sent", unknown: "May have arrived" });
const tools = texts(Item.shape.tool.unwrap().shape.status.options, { running: "Running", completed: "Done", failed: "Failed", canceled: "Stopped" });
const groups = texts(Group.shape.kind.options, {
  waiting: "Waiting for you", label: "Without a label", workspace: "Without a workspace", project: "Without a project", state: "Others", none: "All sessions",
});
const groupBy = texts(GroupBy.options, { label: "Label", workspace: "Workspace", project: "Project", state: "Status", none: "No groups" });
const sort = texts(ViewOptions.shape.sort.unwrap().options, { activity: "Last activity", title: "Title", created: "Newest first" });
export const LABELS = { states: states.label, connection: connection.label, sync: sync.label, modes: modes.label, outgoing: outgoing.label, tools: tools.label, groups: groups.label, groupBy: groupBy.label, sort: sort.label };

const PARTS = ["connection", "sessions", "session", "conversation", "draft", "outbox"] as const;
type SharedPart = Extract<Event, { type: (typeof PARTS)[number] }>;
const parts = Event.options.filter((o) => "shape" in o && (PARTS as readonly string[]).includes(o.shape.type.value)) as unknown as z.ZodType<SharedPart>[];

export const Part = named(
  "SessionsPart",
  z.union([
    z.object({
      type: z.literal("labels"),
      states: states.schema,
      connection: connection.schema,
      sync: sync.schema,
      modes: modes.schema,
      outgoing: outgoing.schema,
      tools: tools.schema,
      groups: groups.schema.describe("For a group without a `title`."),
      groupBy: groupBy.schema,
      sort: sort.schema,
      problems: z.record(ProblemCode, z.string()),
    }).describe("The texts for the codes of the session contract. Comes before the others."),
    ...parts,
    z.object({
      type: z.literal("dictation"),
      session: z.string().describe("Where it was started."),
      state: z.enum(["starting", "listening", "writing", "off"]).describe("listening: the microphone is open, which has to be visible on every screen. writing: it is closed, the text comes."),
      text: z.string().describe("What was understood so far, to show only. The text itself comes as the result of `dictate`."),
    }).describe("The dictation that runs. Never comes before the first one."),
    AgentsPart,
    SchedulesPart,
    SchedulePart,
    SourcesPart,
    NewAgentPart,
    NewAgentChoicesPart,
  ]),
  "Parts of the module sessions: events of the session contract. `conversation` adds to the one before, as described there; the others replace it.",
);
export type Part = z.infer<typeof Part>;

const HOST = ["connect", "disconnect", "forget", "answer"] as const;
type HostOnly = Extract<Command, { do: (typeof HOST)[number] }>;
type Own = { do: "sound"; audio: string } | { do: "silent" } | { do: "read_only"; on: boolean } | { do: "refuse"; task: string; request: string | null; check: string } | OwnSource;
type NoId<C> = C extends { id: string } ? Omit<C, "id"> : never;
export const Told = named(
  "SessionsTold",
  z.union(
    Command.options
      .filter((o) => (HOST as readonly string[]).includes(o.shape.do.value))
      .map((o) => {
        const { id: _, ...shape } = o.shape as z.ZodRawShape;
        return z.strictObject(shape).describe(o.description ?? "");
      })
      .concat([
        z.strictObject({ do: z.literal("sound"), audio: z.base64().describe("16 kHz, 16 bit, lower byte first, one channel.") }).describe("A piece from the open microphone, in order. Never saved."),
        z.strictObject({ do: z.literal("silent") }).describe("The host closed the microphone by itself, such as when the window left or the device was unplugged. What was said becomes the text."),
        z.strictObject({ do: z.literal("read_only"), on: z.boolean() })
          .describe("Whether the user asked that nothing is changed. Holds for the hub too, also without a computer; `connect` with `readOnly` does the same while it is connected so. Before `connect`. Not sent: false."),
        z.strictObject({ do: z.literal("refuse"), task: z.string(), request: z.string().nullable(), check: z.string() })
          .describe("The user refused a request for a permission in the host's own window: `id`, `request_id` and `check` of the entry of `GET /phone/inbox` that the window showed; `request` is null for one of the kind `claude_code`. Nothing here allows one."),
        OwnSource,
      ] as never) as unknown as z.ZodType<NoId<HostOnly> | Own>[],
  ),
  "From the host only, as in the session contract. `connect` carries the secrets; `answer` carries what the requester decided in the host's own window. `sound` and `silent` belong to the service `microphone`.",
);
export type Told = z.infer<typeof Told>;
