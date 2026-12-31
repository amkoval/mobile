// Confirming this page or app as a source of the hub, the list of all sources, and a request for a new agent: what the
// module "sessions" adds to the session contract. The words of the hub are those of its document "confirmed sources".
// The key of this page or app stays in the host: it signs, and it makes both codes.
import * as z from "zod";
import { named } from "../../../contract.ts";
import { labelled, Trouble } from "../../contract.ts";

const time = z.string().describe("ISO 8601, UTC");
const text = z.string();

export const SOURCE_STATES = { active: "Active", expired: "Expired", suspended: "Paused", blocked: "Blocked" };
export const AGENT_STATES = {
  sending: "Being sent",
  unknown: "The request may have arrived. Send it again: it is never done twice.",
  waiting: "Waiting for your phone",
  created: "Created",
  refused: "It was refused on your phone.",
  expired: "It was not confirmed within 10 minutes. No agent was created.",
  cancelled: "Cancelled",
  failed: "The agent was not created.",
};
export const AGENT_REASONS = {
  bridge_restarted: "AI Hub on that computer started again. No agent was created.",
  changed: "The directory, the workspace or the access is no longer as on the card. No agent was created.",
  paseo_refused: "Paseo refused it.",
  uncertain: "The agent may exist. Look before you ask for it again.",
};
export const COMPARED = {
  same: "The request is as you wrote it.",
  directory: "The directory is written in another way. Compare both.",
  changed: "The hub changed this request. Refuse it on the phone.",
};
export const PROVIDER_STATES = {
  ready: "Ready",
  loading: "Its models are being read",
  incomplete: "It names no model or no mode, and AI Hub needs both.",
  unavailable: "Not set up on this computer",
  error: "It does not work on this computer now.",
};
const enumOf = <T extends string>(texts: Record<T, string>) => z.enum(Object.keys(texts) as [T, ...T[]]);
const codes = <T extends string>(texts: Record<T, string>) => labelled(enumOf(texts));

export const Source = named(
  "Source",
  z.object({
    id: text,
    type: text.describe("`page`, `app`, `phone-app`, `computer` or `chat`."),
    name: text,
    phone: text.nullable().describe("The same for all that run on one phone; null for what does not."),
    confirms: z.boolean().describe("It is on the phone that confirms new ones. Blocked, the paper code is needed."),
    addedAt: time.nullable(),
    expiresAt: time.nullable(),
    lastUsed: time.nullable().describe("As the hub tells it, about once a day."),
    state: codes(SOURCE_STATES),
    blockedAt: time.nullable(),
    blockedBy: text.nullable().describe("The name of a source, `phone` or `chat`."),
    thisOne: z.boolean(),
    blocking: z.boolean().describe("`source_block` was given and has no answer yet."),
  }),
);
export type Source = z.infer<typeof Source>;

export const SourcesPart = z.object({
  type: z.literal("sources"),
  own: z.object({
    state: z.enum(["unknown", "none", "confirmed", "expired", "suspended", "blocked"])
      .describe("unknown: it has a key, and `sources_read` tells the rest. none: not confirmed."),
    type: z.enum(["page", "app"]),
    name: text,
    expiresAt: time.nullable(),
    blockedAt: time.nullable(),
    blockedBy: text.nullable().describe("As in the list."),
    requiredFrom: time.nullable().describe("From then on the hub answers only what is confirmed. Null: no time is set, or it is not known. Read at the start, by `sources_read`, and again when it is 12 hours old; it only informs."),
    needed: z.boolean().describe("That time has passed, by the clock of the hub. The part comes again when it passes."),
  }).describe("This page or app itself. Once it is blocked, the host has deleted its key and its connection to the computer."),
  request: z.object({
    state: z.enum(["starting", "waiting", "confirmed", "refused", "expired", "failed"]),
    code: text.nullable().describe("What the user types on the phone. Null: while `starting`, and when it failed before there was one."),
    until: time.nullable(),
    problem: Trouble.nullable().describe("waiting: why the last repeat had no answer, such as `too_often` or `unreachable`; it goes on by itself. failed: why it ended."),
  }).nullable().describe("The request to be confirmed. It goes on in each place, and stays until `source_drop`."),
  list: z.object({
    seq: z.number().int().describe("Goes back with `source_block`."),
    sources: z.array(Source),
  }).nullable().describe("Null: not read yet. After a reading that failed, the one before stays."),
  reading: z.boolean(),
  problem: Trouble.nullable().describe("Why the list could not be read."),
}).describe("Only from a host that has a key of its own at the hub. Without this part, show nothing of it.");
export type SourcesPart = z.infer<typeof SourcesPart>;

/** Without control characters and line breaks. */
const line = (most: number) => z.string().trim().min(1).max(most).regex(/^\P{Cc}*$/u).regex(/^[^\u2028\u2029]*$/);
export const AgentForm = named(
  "AgentForm",
  z.strictObject({
    title: line(120),
    provider: line(100),
    model: line(100),
    mode: line(100),
    server: line(200).describe("The computer."),
    directory: line(500),
    folder: z.string().min(1).nullable().describe("Id of a folder, or null."),
    labels: z.array(line(40).regex(/^(?!none$)[^,]*$/)).max(20).describe("Not `none`: the card says that when there are no labels."),
    message: z.string().min(1).max(16_000).regex(/\S/).describe("The first message, sent as it is."),
  }),
  "The new agent as the user wrote it. All but the message are one line.",
);
export type AgentForm = z.infer<typeof AgentForm>;

export const NewAgentPart = z.object({
  type: z.literal("new_agent"),
  request: z.object({
    id: text,
    state: codes(AGENT_STATES),
    reason: codes(AGENT_REASONS).nullable().describe("Only when it failed; null when the hub gives none that is known here."),
    problem: Trouble.nullable().describe("While it is open: why there was no answer. It is asked again by itself, except in the state `unknown`."),
    until: time.nullable(),
    form: AgentForm,
    card: z.object({
      text: text.describe("What the phone shows, as the hub sent it. To show whole and as plain text."),
      compared: codes(COMPARED),
      code: text.nullable().describe("The user compares it with the one on the phone. Null with `changed`: then he refuses it there."),
      directory: text.nullable().describe("The one of the card, when only that differs. The one asked for is in `form`."),
    }).nullable().describe("Null: the hub has not answered yet."),
    cancelling: z.boolean(),
    path: text.nullable().describe("The place of the created agent. Null: it is on a computer that is not connected here."),
  }).nullable(),
}).describe("The request for a new agent, which only the phone can confirm. It stays until `new_agent_drop`, also when the app starts again. Comes when `sources` does.");
export type NewAgentPart = z.infer<typeof NewAgentPart>;

const choices = z.array(z.object({
  id: text.describe("What goes into the form."),
  name: text,
  description: text.nullable(),
  default: z.boolean().describe("The computer's own choice; at most one. When there is none, let the user choose."),
}));
export const NewAgentChoicesPart = z.object({
  type: z.literal("new_agent_choices"),
  server: text.nullable().describe("The connected computer: all here is about it, and nothing is known of another. Null: none was reached yet."),
  reading: z.boolean().describe("More comes by itself."),
  problem: Trouble.nullable().describe("Why the providers could not be read."),
  providers: z.array(z.object({
    id: text.describe("What goes into the form."),
    name: text,
    state: codes(PROVIDER_STATES),
    models: choices,
    modes: choices.describe("What the agent may do on its own."),
  })).nullable().describe("Only one that is `ready` can be chosen; it has at least one model and one mode. Null: not read yet."),
  directories: z.array(text).describe("Those of the agents on this computer, the last used first. The default of a folder is in the part `agents`."),
}).describe("What a new agent can run on. Only after `new_agent_choices`; null and empty again when another computer is connected.");
export type NewAgentChoicesPart = z.infer<typeof NewAgentChoicesPart>;

export const SOURCE_ACTIONS = [
  z.strictObject({ do: z.literal("sources_read") }).describe("Reads the list, and by it what this page or app is, and from when it has to be confirmed. Give it when a place of the sources opens; the list is never read by a timer."),
  z.strictObject({ do: z.literal("source_confirm") }).describe("Asks for this page or app to be confirmed, with a new code. Refused while it is confirmed, or while a request waits."),
  z.strictObject({ do: z.literal("source_drop") }).describe("Ends the request here, or forgets one that ended. The hub forgets it by itself."),
  z.strictObject({ do: z.literal("source_block"), source: text, seq: z.number().int().describe("Of the list that the user saw.") })
    .describe("`list_changed`: nothing was done, and the list comes again. `needs_fingerprint`: this runs on a phone and cannot block. After `no_answer` give it again: it is the same request."),
  z.strictObject({ do: z.literal("new_agent"), ...AgentForm.shape }).describe("Asks for a new agent, one at a time. Done: the hub took it, and what becomes of it is in the part `new_agent`. A refusal, such as `another_request_open`, leaves nothing there: keep what the user wrote. After `no_answer` it is there with the state `unknown`."),
  z.strictObject({ do: z.literal("new_agent_choices") }).describe("Reads the part `new_agent_choices`. Give it when the form opens, and after a problem; nothing is read by a timer. Changes nothing."),
  z.strictObject({ do: z.literal("new_agent_again") }).describe("Sends the one with the state `unknown` again, as the same request."),
  z.strictObject({ do: z.literal("new_agent_cancel") }).describe("`too_late`: it was already decided; its state comes."),
  z.strictObject({ do: z.literal("new_agent_drop") }).describe("Forgets one that has ended, or whose state is `unknown`."),
];
export type SourceAction =
  | { do: "sources_read" | "source_confirm" | "source_drop" | "new_agent_choices" | "new_agent_again" | "new_agent_cancel" | "new_agent_drop" }
  | { do: "source_block"; source: string; seq: number }
  | ({ do: "new_agent" } & AgentForm);
const NAMES: ReadonlySet<string> = new Set(SOURCE_ACTIONS.map((action) => action.shape.do.value));
export const isSourceAction = (action: { do: string }): action is SourceAction => NAMES.has(action.do);

const Pending = z.object({ code: text, until: time, left: z.number().int().describe("Milliseconds until it ends, by the clock of the hub.") });
export const OwnSource = z.strictObject({
  do: z.literal("source"),
  type: z.enum(["page", "app"]),
  name: text,
  id: text.nullable().describe("Its source id; null: it has no key."),
  blocked: z.object({ at: time.nullable(), by: text.nullable().describe("As in the list.") }).nullable(),
  pending: Pending.nullable().describe("A request that waited when the core before this one ended."),
}).describe("What this host is at the hub. Without it nothing of the sources is shown or sent. Again when it changed, such as after a block.");
export type OwnSource = z.infer<typeof OwnSource>;
/** The body of the host's answer to `new`. */
export const Made = Pending.extend({ id: text });
