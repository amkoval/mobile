// The message contract between the core and an interface, version 1. This file is the source: the types, the check of
// incoming commands and contract/v1.schema.json all come from it. How to use it: contract/README.md.
//
// Rules: plain JSON, no names of any interface technology, and nothing a screen has to work out by itself.
// Adding an optional field, an event or a command keeps the version; anything else needs a new one.
import * as z from "zod";

export const CONTRACT = 1;

const time = z.string().describe("ISO 8601, UTC");
export const named = <T extends z.ZodType>(id: string, schema: T, description?: string): T =>
  schema.meta({ id, ...(description ? { description } : {}) }) as T;

export const ProblemCode = named(
  "ProblemCode",
  z.enum([
    "not_connected",
    "bad_pairing",
    "password_required",
    "wrong_password",
    "insecure",
    "incompatible",
    "not_found",
    "refused",
    "use_hub",
    "bad_command",
    "wrong_contract",
  ]),
  "What went wrong. The interface chooses its text by this code.",
);
export type ProblemCode = z.infer<typeof ProblemCode>;

export const SessionState = named("SessionState",
  z.enum(["needs_input", "failed", "running", "attention", "done"]),
  "Paseo's own states. running: also for work left in the background. attention: finished and not looked at yet.",
);
export type SessionState = z.infer<typeof SessionState>;

export const SendMode = named("SendMode",
  z.enum(["now", "interrupt", "after"]),
  "now: joins the running turn, or starts one (a provider that cannot join stops the turn and starts again). " +
    "interrupt: stops the running turn and starts a new one. after: waits in the core until the turn has ended.",
);
export type SendMode = z.infer<typeof SendMode>;

export const Question = named(
  "Question",
  z.object({
    key: z.string().describe("The answer goes back under this name."),
    text: z.string(),
    options: z.array(z.object({ label: z.string(), description: z.string().optional() })),
    multiple: z.boolean(),
    freeText: z.boolean().describe("Free text is accepted besides, or instead of, the options."),
    optional: z.boolean().describe("It may stay without an answer."),
  }),
);
export type Question = z.infer<typeof Question>;

export const PermissionRequest = named(
  "PermissionRequest",
  z.object({
    id: z.string(),
    kind: z.enum(["tool", "plan", "question", "mode", "other"]),
    title: z.string(),
    body: z.string().describe("The whole text to decide on. Show all of it."),
    actions: z
      .array(z.object({ id: z.string(), label: z.string(), allow: z.boolean(), danger: z.boolean() }))
      .describe("The choices the provider offers. Empty: plain allow and deny."),
    questions: z.array(Question),
    route: z
      .enum(["here", "hub"])
      .describe("here: answer with the command `answer`. hub: belongs to an AI Hub task, answer on AI Hub's signed way."),
  }),
);
export type PermissionRequest = z.infer<typeof PermissionRequest>;

export const Session = named(
  "Session",
  z.object({
    id: z.string(),
    title: z.string(),
    provider: z.string(),
    model: z.string().nullable(),
    state: SessionState,
    busy: z.boolean().describe("A turn is running; the command `stop` applies."),
    modes: z.array(SendMode).describe("The ways a message can be sent now, the usual one first."),
    waiting: z.boolean().describe("Waits for the requester: an open request, or a persistent session blocked on them."),
    waitingSince: time.nullable(),
    labels: z.array(z.string()).describe("Every label, the system labels keep and persistent first."),
    project: z.object({ key: z.string(), name: z.string() }).nullable(),
    workspace: z.object({ id: z.string(), name: z.string() }).nullable(),
    parent: z.string().nullable().describe("The session that started this one."),
    hubTask: z.string().nullable().describe("The AI Hub task it was started for."),
    coordinator: z.boolean(),
    internal: z.boolean().describe("AI Hub's own helpers and Paseo's background agents. Never in the list."),
    requests: z.array(PermissionRequest),
    error: z.string().nullable(),
    createdAt: time,
    activeAt: time,
  }),
);
export type Session = z.infer<typeof Session>;

export const Row = named(
  "Row",
  Session.extend({
    children: z
      .array(z.object({ id: z.string(), title: z.string(), state: SessionState }))
      .describe("Sessions this one started that have no row of their own."),
    draft: z.boolean().describe("There is unsent text for it."),
  }),
);
export type Row = z.infer<typeof Row>;

export const GroupBy = named("GroupBy", z.enum(["label", "workspace", "project", "state", "none"]));
export type GroupBy = z.infer<typeof GroupBy>;

export const ViewOptions = named(
  "ViewOptions",
  z.object({
    groupBy: GroupBy.optional().describe("Default: label."),
    sort: z.enum(["activity", "title", "created"]).optional().describe("Default: activity."),
    text: z.string().optional().describe("Search: words that must all be in the title, a label, the project or the workspace. Not saved."),
    labels: z.array(z.string()).optional().describe('Sessions with at least one of these labels. "" stands for sessions without one.'),
    states: z.array(SessionState).optional(),
    workspaces: z.array(z.string()).optional().describe("Workspace ids."),
    first: z.array(z.string()).optional().describe("Keys of groups to show first, in this order."),
    folded: z.array(z.string()).optional().describe("Keys of groups that are closed."),
  }),
);
export type ViewOptions = z.infer<typeof ViewOptions>;

export const Group = named(
  "Group",
  z.object({
    key: z.string().describe("Stable; used in `first` and `folded`."),
    kind: z.enum(["waiting", "label", "workspace", "project", "state", "none"]),
    title: z.string().nullable().describe("Null: the waiting group, or sessions without a label, workspace or project."),
    sessions: z.array(z.string()).describe("Ids of rows, in order."),
    waiting: z.number().int().describe("How many of them wait for the requester."),
    folded: z.boolean(),
  }),
);
export type Group = z.infer<typeof Group>;

export const View = named(
  "View",
  z.object({
    options: ViewOptions.describe("What this view was made with."),
    rows: z.array(Row).describe("Each session once; the groups refer to it."),
    groups: z.array(Group).describe("In the order to show. A session with several labels is in several groups."),
    total: z.number().int().describe("Sessions without any filter."),
    choices: z
      .object({
        labels: z.array(z.object({ label: z.string(), count: z.number().int() })),
        workspaces: z.array(z.object({ id: z.string(), name: z.string(), count: z.number().int() })),
      })
      .describe("What can be filtered by, counted without the filters."),
  }),
);
export type View = z.infer<typeof View>;

export const Span = named(
  "Span",
  z.object({
    text: z.string(),
    style: z.array(z.enum(["bold", "italic", "strike", "code"])).optional(),
    link: z.string().optional().describe("Only http, https and mailto."),
  }),
);
export type Span = z.infer<typeof Span>;

export type Block =
  | { type: "text"; spans: Span[] }
  | { type: "heading"; level: number; spans: Span[] }
  | { type: "code"; language: string; text: string }
  | { type: "list"; ordered: boolean; start: number; items: { checked?: boolean | undefined; blocks: Block[] }[] }
  | { type: "quote"; blocks: Block[] }
  | { type: "table"; align: ("left" | "center" | "right" | null)[]; head: Span[][]; rows: Span[][][] }
  | { type: "rule" };

export const Block: z.ZodType<Block> = named(
  "Block",
  z.lazy(() =>
    z.discriminatedUnion("type", [
      z.object({ type: z.literal("text"), spans: z.array(Span) }),
      z.object({ type: z.literal("heading"), level: z.number().int().min(1).max(6), spans: z.array(Span) }),
      z.object({ type: z.literal("code"), language: z.string(), text: z.string() }),
      z.object({
        type: z.literal("list"),
        ordered: z.boolean(),
        start: z.number().int(),
        items: z.array(z.object({ checked: z.boolean().optional(), blocks: z.array(Block) })),
      }),
      z.object({ type: z.literal("quote"), blocks: z.array(Block) }),
      z.object({
        type: z.literal("table"),
        align: z.array(z.enum(["left", "center", "right"]).nullable()),
        head: z.array(z.array(Span)),
        rows: z.array(z.array(z.array(Span))),
      }),
      z.object({ type: z.literal("rule") }),
    ]),
  ),
  "Formatted text, already read from Markdown.",
);

export const Item = named(
  "Item",
  z.object({
    seq: z.number().int().describe("Key and position in one conversation: show in rising order."),
    at: time.describe("When it was changed last, ISO 8601, UTC: for a tool call that is over, when it ended."),
    turn: z.string().nullable(),
    kind: z.enum(["me", "agent", "thinking", "tool", "message", "todo", "error", "notice", "compaction", "other"]),
    text: z.string().describe("Plain text; for a tool call one line on what it is about. The source text for copying."),
    blocks: z.array(Block).optional().describe("Set for agent and message: draw these instead of `text`."),
    from: z.string().optional().describe("For message: the title of the session that sent it."),
    tool: z
      .object({
        name: z.string(),
        status: z.enum(["running", "completed", "failed", "canceled"]),
        ms: z.number().int().optional().describe("How long it took, with the time it waited for a permission. Only when it is known: the history does not tell it, so most steps from before the conversation was opened have none. Show nothing then."),
      })
      .optional(),
    todo: z.array(z.object({ text: z.string(), done: z.boolean() })).optional(),
  }),
);
export type Item = z.infer<typeof Item>;

export const Outgoing = named(
  "Outgoing",
  z.object({
    id: z.string(),
    session: z.string(),
    text: z.string(),
    mode: SendMode,
    images: z.number().int(),
    state: z
      .enum(["waiting", "held", "sending", "failed", "unknown"])
      .describe(
        "waiting: goes out as soon as the computer can be reached. held: see `reason`. " +
          "failed: did not reach the session, `resend` is safe. unknown: may have reached it, `resend` can repeat it.",
      ),
    reason: z
      .enum(["turn", "request"])
      .optional()
      .describe("Why it is held. turn: until the turn has ended. request: until the open request is answered; `release` drops that request."),
    can: z.array(z.enum(["release", "resend", "discard"])).describe("The commands that apply to it now."),
    problem: z.string().optional().describe("Why it failed, in the words of the computer."),
    at: time,
  }),
);
export type Outgoing = z.infer<typeof Outgoing>;

export const ConnectionStatus = named(
  "ConnectionStatus",
  z.object({
    state: z.enum(["off", "connecting", "online", "offline", "refused"]),
    problem: ProblemCode.optional().describe("Set when offline or refused. offline is tried again at `retryAt`; after refused, `connect` again when the cause is gone."),
    retryAt: time.optional(),
    host: z.object({ name: z.string().nullable(), version: z.string().nullable() }).optional(),
    readOnly: z.literal(true).optional().describe("Set, in every state but off, when it was connected with `readOnly`. Without it an older core did not know that option and may write."),
  }),
);
export type ConnectionStatus = z.infer<typeof ConnectionStatus>;

export const ConversationState = named(
  "ConversationState",
  z.object({
    sync: z
      .enum(["loading", "live", "behind", "gone"])
      .describe("loading: nothing to show yet. behind: cut off or catching up, what is shown may be old. gone: the session no longer exists."),
    older: z.boolean().describe("There is more before the first item; `older` loads it."),
    problem: ProblemCode.optional(),
  }),
);
export type ConversationState = z.infer<typeof ConversationState>;

export const Image = named("Image", z.object({ data: z.string().describe("Base64, without a data: prefix."), mimeType: z.string() }));
export type Image = z.infer<typeof Image>;

export const ConnectOptions = z.object({
  offer: z.string().optional().describe("Secret. The pairing link of the computer; whoever has it can open the daemon."),
  url: z.string().optional().describe("Instead of `offer`: a direct address, for an app on the same computer."),
  password: z.string().optional().describe("Secret."),
  clientId: z.string().min(1).describe("Random, made once per installation and kept: the daemon knows the app again by it."),
  clientType: z.enum(["mobile", "browser", "cli"]).optional().describe("Default: mobile."),
  readOnly: z.boolean().optional().describe("Asks the computer for no right to change anything: it refuses to send, answer and stop, and nothing is marked as seen. Default: false."),
});
export type ConnectOptions = z.infer<typeof ConnectOptions>;

const id = z.string().describe("Chosen by the interface; the `result` carries it.");
const session = z.string().describe("Session id.");
const message = z.string().describe("Id of an outgoing message.");
const seq = z.number().int().describe("`seq` of an item.");
const command = <N extends string, S extends z.ZodRawShape>(name: N, about: string, shape: S) =>
  z.object({ id, do: z.literal(name), ...shape }).describe(about);

export const Command = named(
  "Command",
  z.discriminatedUnion("do", [
    command("start", "First, once. Gives back what the core asked to save.", {
      contract: z.number().int().describe("The version the interface was written for."),
      saved: z.record(z.string(), z.string()).optional(),
    }),
    command("connect", "Connects, and stays connected until `disconnect`. How it goes comes as `connection`. For another computer, `forget` first.", ConnectOptions.shape),
    command("disconnect", "Ends the connection. The list, drafts and waiting messages stay.", {}),
    command("forget", "Ends the connection and deletes everything saved, as when the computer is removed from the app.", {}),
    command("wake", "The app came to the front: checks the connection at once.", {}),
    command("background", "The app is no longer in front: nothing counts as seen until `wake`.", {}),
    command("view", "How to group, sort, search and filter the list. Replaces the options before and is saved.", { view: ViewOptions }),
    command("open", "Opens a conversation instead of the one before. Marks the session as seen.", { session }),
    command("close", "Closes the conversation.", {}),
    command("older", "Loads the items before the first one.", {}),
    command("detail", "The whole input and output of a tool call, as `text`.", { seq }),
    command("speech", "The text of an item for reading aloud, without code and signs, as `text`.", { seq }),
    command("find", "Searches the open conversation, also what is not loaded, as `found`.", { text: z.string().min(1) }),
    command("reveal", "Loads back to a place that was found. The result's `seq` is the item to show.", { seq }),
    command("draft", "The text being typed. Saved; send it on each change.", { session, text: z.string() }),
    command("send", "Sends a message and clears the draft. The result's `message` is its id; how it goes comes as `outbox`.", {
      session,
      text: z.string(),
      mode: SendMode.optional().describe("Default: now."),
      images: z.array(Image).optional(),
      message: z.uuid().optional().describe("Its id, a random UUID. With it, a host can give the same `send` again after the core ended without a result."),
      again: z.boolean().optional().describe("This `send` was given before, to a core that ended without a result. The message is not delivered twice."),
    }),
    command("release", "Sends a held message now. When a request is open, Paseo drops that request.", { message }),
    command("resend", "Sends a failed or unknown message again.", { message }),
    command("discard", "Takes back a message that is not being sent.", { message }),
    command("answer", "Answers a request. Fails with `use_hub` when its route is hub.", {
      session,
      request: z.string(),
      allow: z.boolean(),
      action: z.string().optional().describe("Id of the chosen action, when the request has actions."),
      note: z.string().optional().describe("Reason for a no; the agent reads it."),
      answers: z.record(z.string(), z.string()).optional().describe('Per question key; several labels are joined with ", ".'),
    }),
    command("stop", "Stops the running turn.", { session }),
    command("seen", "Marks a session as seen without opening it.", { session }),
  ]),
);
export type Command = z.infer<typeof Command>;

const event = <N extends string, S extends z.ZodRawShape>(name: N, about: string, shape: S) =>
  z.object({ type: z.literal(name), ...shape }).describe(about);

export const Result = z.union([
  event("result", "A command was done.", {
    id: z.string(),
    ok: z.literal(true),
    text: z.string().optional(),
    message: z.string().optional(),
    seq: z.number().int().optional(),
    found: z
      .object({
        places: z.array(z.object({ seq: z.number().int(), by: z.enum(["me", "agent"]) })),
        more: z.boolean().describe("There are more than these."),
      })
      .optional(),
  }),
  event("result", "A command failed. `message` is for a log or as an addition, not as the text to show.", {
    id: z.string(),
    ok: z.literal(false),
    problem: ProblemCode,
    message: z.string(),
  }),
]);
export type Result = z.infer<typeof Result>;

export const Event = named(
  "Event",
  z.union([
    event("ready", "The core is loaded and waits for `start`.", {
      contract: z.number().int(),
      paseo: z.string().describe("Version of Paseo's client inside."),
    }),
    event("connection", "The connection changed.", { status: ConnectionStatus }),
    event("sessions", "The whole list, on each change (at most ten times a second).", {
      view: View,
      current: z.boolean().describe("False: from before the connection was lost, or not read yet."),
    }),
    event("session", "The session of the open conversation, also when the list filters it out. Null: closed or not known.", {
      session: z.string(),
      row: Row.nullable(),
    }),
    event("conversation", "Items of the open conversation to add or replace by `seq`.", {
      session: z.string(),
      state: ConversationState,
      reset: z.boolean().describe("Drop all items shown before."),
      items: z.array(Item),
      removed: z.array(z.number().int()).describe("`seq` of items to take away."),
    }),
    event("draft", "The text to put into the entry field: after `open`, and empty after `send`.", { session: z.string(), text: z.string() }),
    event("outbox", "All messages on their way. Show those of a session after its last item.", { messages: z.array(Outgoing) }),
    event("save", "Keep this text under this key, or delete the key when null, and give all of it back with `start`. It can hold private text, never keys.", {
      key: z.string(),
      value: z.string().nullable(),
    }),
    Result,
  ]),
);
export type Event = z.infer<typeof Event>;

/** contract/v1.schema.json: the definitions `Command` (to the core) and `Event` (from the core). */
export function jsonSchema(): object {
  // As input: a reader has to accept fields it does not know, so none are forbidden.
  const { $schema, $defs } = z.toJSONSchema(z.object({ command: Command, event: Event }), { io: "input" });
  return {
    $schema,
    title: "AI Hub session core: messages",
    description: `Contract version ${CONTRACT}. Command goes to the core, Event comes from it. Made from src/contract.ts; do not edit.`,
    $defs,
  };
}

/** An error for the interface: a code to choose the text by, and a message without addresses or keys. */
export class Problem extends Error {
  readonly code: ProblemCode;
  constructor(code: ProblemCode, message: string) {
    super(message);
    this.name = "Problem";
    this.code = code;
  }
}