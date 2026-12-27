// The messages between an interface and the hub part of its host, version 1. This file is the source of
// v1.schema.json. How to use it, and what an interface can never do: README.md. A design: nothing implements it yet.
//
// Rules: plain JSON, no names of any interface technology. What is signed, by which key and when never appears in a
// command or an event.
import { writeFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import * as z from "zod";

export const CONTRACT = 1;

const time = z.string().describe("ISO 8601, UTC");
const named = <T extends z.ZodType>(id: string, schema: T, description?: string): T =>
  schema.meta({ id, ...(description ? { description } : {}) }) as T;

export const ProblemCode = named(
  "ProblemCode",
  z.enum([
    "not_paired",
    "offline",
    "unsure",
    "not_open",
    "phone_only",
    "no_key",
    "key_waiting",
    "no_prompt",
    "cancelled",
    "text_changed",
    "refused",
    "busy",
    "bad_command",
    "wrong_contract",
  ]),
  "What went wrong; the interface chooses its text by this code. " +
    "offline: nothing was sent. unsure: sent, but no reply came; the next inbox shows whether it counted. " +
    "not_open: answered elsewhere, expired or changed. no_key, key_waiting: the key it needs is not made, or not approved. " +
    "no_prompt: the system has no fingerprint, PIN or Windows Hello to ask for. text_changed: the text is not the one the home computer wrote. " +
    "refused: the hub said no. busy: another approval is open.",
);

export const Allow = named(
  "Allow",
  z.object({
    where: z.enum(["here", "phone", "nowhere"]).describe("here: `review` opens the host's approval window. phone: this device may only deny it. nowhere: see `problem`."),
    prompt: z.boolean().describe("The system asks for the fingerprint, PIN or Windows Hello."),
    problem: ProblemCode.optional().describe("With nowhere: why not."),
  }),
  "Whether and how the requester can allow this on this device. For showing only: the host and the hub check it again.",
);

export const Item = named(
  "Item",
  z.object({
    id: z.string().describe("Made by the host, meaningless to the interface. An item that changed has another id."),
    kind: z.enum(["request", "command", "question", "message"]).describe("request: an agent asks for permission. command: something that runs on the home computer after approval on the phone. message: kept by a session until the requester reacts."),
    title: z.string(),
    text: z.string().describe("The whole text. Show all of it; a command in a fixed-width font."),
    risk: z.enum(["low", "medium", "high"]).optional().describe("For request and command. What the hub does not name low or medium is high."),
    expiresAt: time.optional().describe("Without an answer by then it counts as a no."),
    can: z.array(z.enum(["review", "deny", "reply", "done"])).describe("The commands that apply to it now."),
    allow: Allow.optional().describe("For request and command."),
    replyMax: z.number().int().optional().describe("With reply: the most characters."),
    failed: z.object({ problem: ProblemCode, message: z.string().optional().describe("In the words of the hub.") }).optional().describe("The last answer did not count. Stays until the next try."),
  }),
  "One thing that waits for the requester.",
);

export const Run = named(
  "Run",
  z.object({
    id: z.string(),
    title: z.string(),
    command: z.string(),
    state: z.enum(["waiting", "allowed", "refused", "running", "done", "failed", "unknown"]).describe("unknown: a state this version has no name for."),
    askedBy: z.string(),
    requestedAt: time.optional(),
    outcome: z.string().optional(),
    output: z.string().optional().describe("Shortened, and secrets taken out, by the home computer."),
  }),
  "A command that needed the phone, and how it ended.",
);

export const KeyState = named("KeyState", z.enum(["approved", "waiting", "none"]), "waiting: made, but the requester has not approved it yet.");

export const Inbox = named(
  "Inbox",
  z.object({
    at: time.describe("When the hub wrote it."),
    items: z.array(Item).describe("In the order to show."),
    runs: z.array(Run).describe("The last ones, newest first."),
    running: z.array(z.object({ id: z.string(), title: z.string(), state: z.string(), progress: z.string().optional() })).describe("Tasks at work or queued."),
    homeOnline: z.boolean().describe("False: the home computer does not answer, so an answer has no effect for now."),
    automationsStopped: z.boolean(),
    handsFreeUntil: time.optional().describe("Hands-free mode is on. It is switched in the host's own window."),
    keys: z
      .object({ answers: KeyState, allows: KeyState })
      .describe("answers: signs deny, replies and done. allows: signs an allow and works only with the system's prompt. Their codes appear in the host's window only."),
  }),
);

const id = z.string().describe("Chosen by the interface; the `result` carries it.");
const item = z.string().describe("Id of an item in the last `inbox`.");
const command = <N extends string, S extends z.ZodRawShape>(name: N, about: string, shape: S) =>
  z.strictObject({ id, do: z.literal(name), ...shape }).describe(about);

/** Strict: a command with a field that is not named here, such as a text to sign, is refused with `bad_command`. */
export const Command = named(
  "Command",
  z.discriminatedUnion("do", [
    command("start", "First, once. `inbox` and `draft` follow.", { contract: z.number().int().describe("The version the interface was written for.") }),
    command("wake", "The app came to the front: reads the inbox now and keeps it fresh.", {}),
    command("background", "The app is no longer in front.", {}),
    command("review", "Opens the host's own approval window for this item. The result only says that it opened; how it goes comes as `approval`. There is no command that allows.", { item }),
    command("deny", "Refuses a request or a command.", { item }),
    command("reply", "Answers a question or a message with text. Never counts as an allow. The draft is cleared when it arrived.", { item, text: z.string().trim().min(1) }),
    command("done", "Closes a message without a reply.", { item }),
    command("draft", "The reply being typed. The host keeps it; it is never sent by itself.", { item, text: z.string() }),
    command("keys", "Opens the host's own window for the keys of this device: make them, see the code to approve.", {}),
  ]),
);

const event = <N extends string, S extends z.ZodRawShape>(name: N, about: string, shape: S) =>
  z.object({ type: z.literal(name), ...shape }).describe(about);

export const Event = named(
  "Event",
  z.union([
    event("ready", "The host waits for `start`.", { contract: z.number().int(), device: z.enum(["phone", "desktop"]) }),
    event("hub", "The connection to the hub changed.", { state: z.enum(["not_paired", "connecting", "online", "offline"]) }),
    event("inbox", "The whole inbox, on each change.", { inbox: Inbox, current: z.boolean().describe("False: kept from before; the hub has not been read since.") }),
    event("approval", "How the approval window goes on. The last step is allowed, denied or closed.", {
      item: z.string(),
      step: z.enum(["open", "prompt", "sending", "allowed", "denied", "closed"]).describe("prompt: the system asks for the fingerprint, PIN or Windows Hello. allowed: the hub accepted it; how a command ends comes in `runs`. closed: without an answer."),
      problem: ProblemCode.optional().describe("With closed: why it did not count."),
      message: z.string().optional().describe("In the words of the hub."),
    }),
    event("draft", "The text to put into the reply field: after `start` for each kept one, and empty after `reply`.", { item: z.string(), text: z.string() }),
    event("result", "A command was done. For deny, reply and done: the hub accepted it.", { id: z.string(), ok: z.literal(true) }),
    event("result", "A command failed. `message` is an addition in the words of the hub, not the text to show.", {
      id: z.string(),
      ok: z.literal(false),
      problem: ProblemCode,
      message: z.string().optional(),
    }),
  ]),
);

const signed = { v: z.literal(1), at: z.number().int().describe("Milliseconds since 1970, by the device's clock. The hub takes it for two minutes."), via: z.enum(["tap", "voice"]) };
const check = z.string().describe("From the hub; ties the answer to exactly this request or question.");
const decision = z.enum(["allow", "deny"]);

export const SignedAnswer = named(
  "SignedAnswer",
  z.union([
    z.object({ ...signed, kind: z.literal("permission"), id: z.string(), request_id: z.string(), check, decision }),
    z.object({ ...signed, kind: z.literal("claude_code"), id: z.string(), check, decision }),
    z.object({ ...signed, kind: z.literal("question"), id: z.string(), check, answer: z.string().min(1) }),
    z.object({ ...signed, kind: z.literal("message"), id: z.string(), check, answer: z.string().min(1) }),
    z.object({ ...signed, kind: z.literal("message"), id: z.string(), check, done: z.literal(true) }),
    z.object({ ...signed, kind: z.literal("hands_free"), on: z.boolean() }),
  ]),
  "Between host and hub only, as the text `payload` beside its `signature` (`POST /phone/answer`). An interface never sees or sends it.",
);

export function jsonSchema(): object {
  const { $schema, $defs } = z.toJSONSchema(z.object({ command: Command, event: Event, signed: SignedAnswer }), { io: "input" });
  return {
    $schema,
    title: "AI Hub: messages of the hub part",
    description: `Contract version ${CONTRACT}. Command goes to the host, Event comes from it. SignedAnswer goes from the host to the hub and never to an interface. Made from contract.ts; do not edit.`,
    $defs,
  };
}

if (process.argv[1] === fileURLToPath(import.meta.url)) writeFileSync(new URL(`v${CONTRACT}.schema.json`, import.meta.url), `${JSON.stringify(jsonSchema(), null, 2)}\n`);
