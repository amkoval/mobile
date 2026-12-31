// The app contract, version 1: what an interface, the core and the native host say to each other about the whole app.
// This file and the contract.ts of each module are the source of contract/app/v1.schema.json. How to use it:
// contract/app/README.md.
//
// Rules: those of the session contract (../contract.ts), and: no message can allow a request, hand out a key or run a
// command. A status travels as a code with its text; no colour, size or name of an interface technology is in here.
import * as z from "zod";
import { named, PermissionRequest, ProblemCode, Result } from "../contract.ts";
import type { Definition } from "./module.ts";

export const APP_CONTRACT = 1;

export const PLATFORMS = ["android", "windows"] as const;
export type Platform = (typeof PLATFORMS)[number];

const PROBLEMS = {
  not_connected: "The computer is not connected.",
  bad_pairing: "This pairing link cannot be read.",
  password_required: "The computer asks for a password.",
  wrong_password: "The password is wrong.",
  insecure: "The connection would not be encrypted.",
  incompatible: "The computer runs a version of Paseo that does not fit.",
  not_found: "This no longer exists.",
  refused: "It was refused.",
  use_hub: "Answer this in AI Hub.",
  bad_command: "This does not work now.",
  wrong_contract: "Two parts of the app have different versions.",
  no_module: "This part of the app does not exist here.",
  no_place: "This place does not exist.",
  not_declared: "This part of the app may not do that.",
  unavailable: "Not available in this app yet.",
  no_hub: "AI Hub is not connected here yet.",
  unreachable: "AI Hub cannot be reached.",
  not_known: "AI Hub does not know this yet.",
  objectives_unknown: "The home computer has not sent the objectives yet.",
  bad_answer: "AI Hub sent something this version cannot read.",
  no_microphone: "No microphone can be used. Look whether one is connected, and whether the system lets apps use it.",
  no_sound: "The microphone gives no sound. It may be muted, or the system does not let apps use it.",
  no_dictation: "Paseo cannot take dictation now. Look in Paseo on the computer, under Settings, Voice.",
  no_words: "No words were heard.",
  low_memory: "This computer has too little free memory for dictation now; close a program and try again.",
  interrupted: "It may not have been done. Look before you try again.",
  invalid: "AI Hub does not take this name, label or directory.",
  folder_unknown: "This folder does not exist.",
  parent_unknown: "The folder it should go into does not exist.",
  agent_unknown: "This agent does not exist any more, or is archived.",
  folder_deleted: "This folder was deleted.",
  parent_deleted: "The folder it should go into was deleted.",
  stale: "The folder was changed elsewhere since you opened it.",
  name_taken: "A folder with this name is already there.",
  cycle: "A folder cannot go into itself or into a folder below it.",
  too_many: "There is no room for more.",
  too_large: "The folders take too much room.",
  agent_child: "A helper stays with the agent that started it.",
  agent_internal: "This agent belongs to AI Hub itself and cannot be moved.",
  server_not_supported: "AI Hub does not run on this computer.",
  not_supported: "AI Hub on this computer is too old for this.",
  server_offline: "The computer does not answer AI Hub.",
  already_running: "It is already running.",
  agent_busy: "Its agent is working now. Try again when it is done.",
  schedule_finished: "This schedule is finished and cannot run any more.",
  schedule_changed: "This schedule was changed elsewhere. Nothing was done; look at it and try again.",
  too_often: "That was asked for too often. Nothing was done; wait a while.",
  list_behind: "The computer does not have the newest list yet. Nothing was done; try again soon.",
  not_allowed: "AI Hub does not allow this here.",
  no_longer_open: "This was answered already, or has changed.",
  no_reason: "AI Hub gives no reason to the agent. Refuse without one.",
  no_answer: "The computer did not answer. It may have been done; look before you try again.",
  signature_invalid: "AI Hub does not accept the signature of this app.",
  clock_wrong: "The clock of this device is wrong.",
  source_unconfirmed: "This is not confirmed yet. Confirm it on your phone first.",
  source_expired: "This has expired. Renew it on your phone.",
  source_blocked: "This is blocked.",
  source_suspended: "This is paused. Lift it on your phone.",
  source_unknown: "This is no longer in the list.",
  needs_fingerprint: "This runs on a phone, so it cannot block. Use the main phone or a computer.",
  phone_needs_update: "Update AI Hub on your phone. Until then nothing can be confirmed.",
  another_request_open: "Another request is waiting, not from this page. Refuse it on the phone if you did not start it.",
  too_late: "It was already decided, or has ended.",
  list_changed: "The list has changed. Look at it again before you block.",
  failed: "Something went wrong.",
} satisfies Record<ProblemCode, string> & Record<string, string>;

export type AppProblemCode = keyof typeof PROBLEMS;
export const AppProblemCode = named(
  "AppProblemCode",
  z.enum(Object.keys(PROBLEMS) as [AppProblemCode, ...AppProblemCode[]]),
  "What went wrong: the codes of the session contract, and those of the app. not_declared: the module did not declare the service. " +
    "unavailable: this host does not have it. no_hub: the user has not connected this app to the hub. not_known: the hub was reached, but has not been told yet. " +
    "no_microphone, no_sound, no_dictation, no_words: why a dictation gave no text. low_memory: the host does not let one start now. interrupted: the core ended before it was done; it was not tried again. " +
    "invalid to no_answer: why the hub refused a change of a folder or an agent; see `refusal` of the result. already_running to not_allowed: why a schedule was not run, paused or resumed. no_longer_open, no_reason: why a request at the hub was not refused. signature_invalid to list_changed: why the hub refused a request that this app signed.",
);

/** A code with its text. */
export const labelled = <T extends z.ZodType>(code: T) => z.object({ code, label: z.string() });
export const Trouble = named("Trouble", labelled(AppProblemCode), "A problem, with the text to show.");
export type Trouble = z.infer<typeof Trouble>;
export const trouble = (code: AppProblemCode): Trouble => ({ code, label: PROBLEMS[code] });

export const Refusal = named(
  "Refusal",
  z.object({
    reason: z.string().optional().describe("Why, in the words of the hub or the computer. To show below the text of the problem."),
    folder: z.object({
      id: z.string(),
      name: z.string(),
      parent: z.string().nullable(),
      rev: z.number().int(),
      labels: z.array(z.string()),
      directories: z.array(z.object({ server: z.string(), path: z.string() })),
      updatedAt: z.string(),
    }).optional().describe("stale: the folder as it is now. name_taken: the one that has the name."),
    movedTo: z.string().nullable().optional().describe("folder_deleted, parent_deleted: the folder that has its content now; null: the top."),
    names: z.array(z.string()).optional().describe("name_taken by a deletion: the folders in it whose names are taken one level up."),
  }),
  "What is needed to go on after the hub refused a change.",
);
export type Refusal = z.infer<typeof Refusal>;

/** An error for the interface. Its message is for a log: no addresses, keys or texts of a session. */
export class AppProblem extends Error {
  readonly code: AppProblemCode;
  readonly refusal: Refusal | undefined;
  constructor(code: AppProblemCode, message: string = code, refusal?: Refusal) {
    super(message);
    this.code = code;
    this.refusal = refusal;
  }
}

/** What a module can declare. The shell refuses everything else. */
export const Service = named(
  "Service",
  z.enum(["paseo", "save", "objectives", "inbox", "schedules", "workspaces", "link", "review", "interface", "microphone", "dictation", "hub", "source"]),
  "paseo: the sessions of the computer, within the core. save: keep texts. The others are asked of the host, see Ask.",
);
export type Service = z.infer<typeof Service>;

export const Permission = named("Permission", z.enum(["microphone", "notifications"]), "A permission of the platform, asked for when the module needs it.");
export type Permission = z.infer<typeof Permission>;

const ask = <N extends string, S extends z.ZodRawShape>(service: N, about: string, shape: S) =>
  z.strictObject({ service: z.literal(service), ...shape }).describe(about);

const folderId = z.string().describe("Id of a folder.");
const scheduleId = z.string().describe("Id of a schedule.");
const computer = z.string().optional().describe("Without it, and without the query: the home machine.");
const change = {
  labels: z.array(z.string()).optional(),
  directories: z.record(z.string(), z.string().nullable()).optional(),
};
const call = <N extends string, S extends z.ZodRawShape>(name: N, route: string, shape: S) => z.strictObject({ do: z.literal(name), ...shape }).describe(route);
export const HubCall = named(
  "HubCall",
  z.discriminatedUnion("do", [
    call("folders", "GET /phone/folders", {}),
    call("hosts", "GET /phone/hosts", {}),
    call("waiting", "GET /phone/waiting", {}),
    call("schedules", "GET /phone/schedules?ended=true: those of the AI Hub app. Only read: there is no request that changes one.", {}),
    call("agent_schedules", "GET /phone/agent-schedules?server_id={server_id}: those of the agents of one computer.", { server_id: computer }),
    call("agent_schedule", "GET /phone/agent-schedules/{schedule}?server_id={server_id}: one with its runs.", { schedule: scheduleId, server_id: computer }),
    call("schedule_act", "POST /phone/agent-schedules/{schedule}/act. There is no request that makes, changes or deletes one.", {
      schedule: scheduleId,
      body: z.strictObject({ request_id: z.uuid(), server_id: z.string(), action: z.enum(["pause", "resume", "run"]), check: z.string() }),
    }),
    call("inbox", "GET /phone/inbox", {}),
    call("permission_deny", "POST /permissions/{permission}/deny. It can only refuse; there is no request that allows.", {
      permission: z.string().describe("Id of an entry of the inbox."),
      body: z.strictObject({ request_id: z.uuid(), permission_id: z.string().optional().describe("`request_id` of the entry. One of the kind `claude_code` has none."), check: z.string() }),
    }),
    call("folder_new", "POST /phone/folders", { body: z.strictObject({ name: z.string(), parent: z.string().nullable().optional(), ...change, request_id: z.uuid() }) }),
    call("folder_change", "POST /phone/folders/{folder}", {
      folder: folderId,
      body: z.strictObject({ rev: z.number().int(), name: z.string().optional(), parent: z.string().nullable().optional(), order: z.number().optional(), ...change }),
    }),
    call("folder_delete", "POST /phone/folders/{folder}/delete", { folder: folderId, body: z.strictObject({ rev: z.number().int() }) }),
    call("move", "POST /phone/agents/move", { body: z.strictObject({ server_id: z.string(), agent_id: z.string(), folder_id: z.string().nullable() }) }),
    call("label", "POST /phone/sessions/label", { body: z.strictObject({ server_id: z.string(), session: z.string(), add: z.array(z.string()), remove: z.array(z.string()) }) }),
    call("keep", "POST /phone/sessions/keep", { body: z.strictObject({ server_id: z.string(), id: z.string(), keep: z.boolean() }) }),
    call("archive", "POST /phone/sessions/archive. One agent, by its id; the route's `force` and `dead` are not to be sent.", { body: z.strictObject({ server_id: z.string(), ids: z.array(z.string()).length(1) }) }),
  ]),
  "The requests to the hub there are, each with its route. The host adds the address and its key. There is no other way to a route.",
);
export type HubCall = z.infer<typeof HubCall>;

const requestId = z.uuid().describe("Of the `agent_new` it is about.");
export const SourceCall = named(
  "SourceCall",
  z.discriminatedUnion("do", [
    call("start", "GET /sources/start, not signed. It needs no key.", {}),
    call("new", "Reads /sources/start, and makes a request to confirm this page or app, with a new key when it has none. The request itself is not sent yet. The `body` is {id, code, until, left}: its source id, the code for the phone, and its end; or the hub's refusal, as it is.", {}),
    call("request", "POST /sources/request, with the body of the last `new`, unchanged.", {}),
    call("end", "Forgets the last `new`, so that no other core goes on with it. Nothing is sent, and there is no value.", {}),
    call("list", "GET /sources", {}),
    call("block", "POST /sources/{source}/block", { source: z.string().regex(/^[0-9a-f]{32}$/), body: z.strictObject({ request_id: z.uuid(), seq: z.number().int() }) }),
    call("agent_new", "POST /agents/root. It only asks: the agent is made after the user confirmed it on the phone.", {
      body: z.strictObject({
        request_id: z.uuid(), title: z.string(), provider: z.string(), model: z.string(), mode: z.string(), server_id: z.string(),
        directory: z.string(), folder: z.string().nullable(), labels: z.array(z.string()), first_message: z.string(),
      }),
    }),
    call("agent", "GET /agents/root/{request}?wait_s={wait}", { request: requestId, wait: z.number().int().min(0).max(45) }),
    call("agent_cancel", "POST /agents/root/{request}/cancel", { request: requestId }),
    call("code", "Makes the code of 12 characters over the text of a card. The value is the code. Nothing is sent.", { text: z.string() }),
  ]),
  "What the host does with its own key at the hub. The key never leaves the host, and nothing here confirms or allows anything.",
);
export type SourceCall = z.infer<typeof SourceCall>;

export const Ask = named(
  "Ask",
  z.discriminatedUnion("service", [
    ask("objectives", "Reads the objectives. The value is the hub's answer to GET /phone/objectives, unchanged.", {}),
    ask("inbox", "Reads what waits for the requester. The value is an `Inbox` of the hub contract.", {}),
    ask("schedules", "Reads reminders and scheduled tasks. The value is the hub's answer, unchanged.", {}),
    ask("workspaces", "Reads the workspaces and their main agents. The value is the hub's answer, unchanged.", {}),
    ask("link", "Opens a link outside the app.", { url: z.string().regex(/^(https?:\/\/|mailto:)/i) }),
    ask("review", "Opens the host's own window for one thing that waits. The answer only says that it opened, never how the requester decided. For what is at the hub, the host reads itself what it is about.", {
      about: z.discriminatedUnion("where", [
        z.strictObject({
          where: z.literal("inbox"),
          id: z.string(),
          requestId: z.string().nullable().describe("One entry can have the same `id` as another: both together name it."),
        }).describe("An entry of the hub's inbox."),
        z.strictObject({ where: z.literal("item"), id: z.string() }).describe("A recorded item of the hub, which is not in its inbox."),
        z.strictObject({ where: z.literal("session"), session: z.string(), title: z.string(), request: PermissionRequest }).describe("A request that a provider asks within a session. The host gives the decision to the module `sessions` with `tell`."),
      ]),
    }),
    ask("permission", "Asks the platform for a permission. The value is {granted}. Only for a module that declared this permission.", { permission: Permission }),
    ask("interface", "Reads which interface draws the app, and with `next` chooses the one for the next window. The value is an `InterfaceChoice`.", { next: z.string().optional() }),
    ask("microphone", "Opens the microphone, after asking the platform for it if necessary, or closes it. While it is open, the host gives the sound to the module `sessions` with `tell`. " +
      "Only for a module that declared the permission `microphone`. The host shows no window for it: the interface says that it is open.", { open: z.boolean() }),
    ask("dictation", "Reads whether the computer can take a dictation now, before anything is started for it. No value: it can. Otherwise the problem says why, such as `low_memory`; `unavailable` means that the host cannot tell, and keeps nothing from starting.", {}),
    ask("hub", "Makes one of these requests to the hub. The value is a `HubAnswer`, also when the hub refuses: a problem only says that there was no answer.", { call: HubCall }),
    ask("source", "Signs one of these requests with the key of this page or app, and makes it. The value is a `HubAnswer`, except where the call names another. Only a host that told the module `sessions` what it is has it.", { call: SourceCall }),
  ]),
  "What a module asks of the host. Not in the list, and never to be added: allowing a request, a key, a command to run.",
);
export type Ask = z.infer<typeof Ask>;

export const HubAnswer = named(
  "HubAnswer",
  z.object({ status: z.number().int().describe("The HTTP status."), body: z.unknown().describe("The JSON of the answer, unchanged; null when it is none.") }),
  "The value of the service `hub`.",
);
export type HubAnswer = z.infer<typeof HubAnswer>;

export const InterfaceChoice = named(
  "InterfaceChoice",
  z.object({
    choices: z.array(z.object({ id: z.string(), title: z.string() })),
    now: z.string().describe("The one this window is drawn with."),
    next: z.string().describe("The one the next window is drawn with. When it differs from `now`, the window has to be opened again."),
  }),
  "The host keeps the setting; the core and the modules do not depend on it.",
);

const id = z.string().describe("Chosen by the sender; the `result` carries it.");
const path = z.string().describe("Such as `sessions/<id>`: the module first, each part percent-encoded.");
const module = z.string().describe("Id of a module.");
/** Strict: a field that is not named here is refused. */
const command = <N extends string, S extends z.ZodRawShape>(name: N, about: string, shape: S) =>
  z.strictObject({ id, do: z.literal(name), ...shape }).describe(about);
const event = <N extends string, S extends z.ZodRawShape>(name: N, about: string, shape: S) =>
  z.object({ type: z.literal(name), ...shape }).describe(about);

const Done = Result.options[0].extend({ folder: z.string().optional().describe("Id of the folder that `folder_new` made.") }).describe("A command was done. The fields beside `ok` belong to actions of the session contract.");
const Failed = event("result", "A command failed.", { id: z.string(), ok: z.literal(false), problem: Trouble, message: z.string().optional().describe("For a log, not to show."), refusal: Refusal.optional() });

export const Shell = event("shell", "Where the app is: after `attach` and on each change.", {
  modules: z.array(z.object({ id: z.string(), title: z.string(), icon: z.string().describe("A name; each interface has its own drawing for it.") })).describe("To switch between, in this order."),
  module: z.string().describe("The one in front."),
  path,
  route: z.string().describe("Which screen: the path with the names of its parameters, such as `sessions/:session`."),
  params: z.record(z.string(), z.string()).describe("The parameters by name, decoded."),
  back: z.boolean().describe("`back` leads somewhere. When false, leave the key to the system."),
  reset: z.boolean().optional().describe("The answer to `attach`: forget every part from before. What still holds comes again."),
});
export type Shell = z.infer<typeof Shell>;

/** All messages for a set of modules. Each module brings its own actions and parts. */
export function messages(modules: readonly Definition[]) {
  const several = (list: z.ZodType[]) => (list.length === 1 ? list[0]! : z.union(list));
  const AppCommand = named(
    "AppCommand",
    z.union([
      command("attach", "First, once per window. `shell` and all parts of the modules in use follow.", { contract: z.number().int().describe("The version the interface was written for.") }),
      command("go", "Opens a place, also in another module.", { path }),
      command("switch", "Brings a module to the front, at the place where it was left.", { module }),
      command("back", "One step back: in the module, to the place in another module that `go` came from, or from the first screen to the module before.", {}),
      ...modules.map((m) => command("act", `An action of the module ${m.id}.`, { module: z.literal(m.id), action: m.action })),
    ]),
    "From an interface to the core.",
  );
  const AppEvent = named(
    "AppEvent",
    z.union([
      Shell,
      ...modules.map((m) => event("part", `A part of what the module ${m.id} shows. Keep the parts of every module, also of one that is not in front.`, { module: z.literal(m.id), part: m.part })),
      event("trouble", "A module could not do something nobody asked for by a command.", { module, problem: Trouble }),
      Done,
      Failed,
    ]),
    "From the core to an interface.",
  );
  const told = modules.filter((m) => m.told);
  const HostCommand = named(
    "HostCommand",
    z.union([
      command("start", "First, once.", {
        contract: z.number().int(),
        platform: z.enum(PLATFORMS),
        saved: z.record(z.string(), z.string()).optional().describe("Everything the core asked to `save`."),
      }),
      command("window", "The window came to the front, or left it. Until the first one nothing is in front.", { shown: z.boolean() }),
      command("open", "Opens a place, such as from a notification.", { path }),
      command("stop", "The host is about to end the core.", {}),
      ...told.map((m) => command("tell", `What only the host may say to the module ${m.id}.`, { module: z.literal(m.id), command: m.told! })),
      z.strictObject({
        do: z.literal("interface"),
        message: AppCommand,
        again: z.boolean().optional().describe("Given before, to a core that ended without a result."),
      }).describe("A message of the interface. The host always wraps it like this, so an interface can never speak as the host."),
      z.strictObject({ do: z.literal("answer"), ask: z.string(), ok: z.literal(true), value: z.unknown().optional() }).describe("The answer to an `ask`. Each one gets exactly one."),
      z.strictObject({ do: z.literal("answer"), ask: z.string(), ok: z.literal(false), problem: z.enum(["unavailable", "no_hub", "unreachable", "not_known", "refused", "low_memory", "failed"]) }).describe("The host could not do it."),
    ]),
    "From the native host to the core.",
  );
  const HostEvent = named(
    "HostEvent",
    z.union([
      event("ready", "The core is loaded and waits for `start`.", { contract: z.number().int(), sessions: z.number().int().describe("Version of the session contract."), paseo: z.string() }),
      event("interface", "For the interface, unchanged. Without a window it can be dropped: `attach` brings everything again.", { message: AppEvent }),
      event("ask", "A module needs the host.", { id: z.string(), module, ask: Ask }),
      event("save", "Keep this text under this key, or delete it when null, at once and in order. It can hold private text, never keys.", { key: z.string(), value: z.string().nullable() }),
      Done,
      Failed,
    ]),
    "From the core to the native host.",
  );
  return { AppCommand, AppEvent, HostCommand, HostEvent };
}

export type Message =
  | { id: string; do: "attach"; contract: number }
  | { id: string; do: "go"; path: string }
  | { id: string; do: "switch"; module: string }
  | { id: string; do: "back" }
  | { id: string; do: "act"; module: string; action: { do: string } };
export type HostMessage =
  | { id: string; do: "start"; contract: number; platform: Platform; saved?: Record<string, string> }
  | { id: string; do: "window"; shown: boolean }
  | { id: string; do: "open"; path: string }
  | { id: string; do: "stop" }
  | { id: string; do: "tell"; module: string; command: { do: string } }
  | { do: "answer"; ask: string; ok: true; value?: unknown }
  | { do: "answer"; ask: string; ok: false; problem: AppProblemCode };
export type AppResult = z.infer<typeof Done> | z.infer<typeof Failed>;
export type ToInterface = Shell | AppResult | { type: "part"; module: string; part: unknown } | { type: "trouble"; module: string; problem: Trouble };
export type ToHost =
  | { type: "ready"; contract: number; sessions: number; paseo: string }
  | { type: "interface"; message: ToInterface }
  | { type: "ask"; id: string; module: string; ask: Ask }
  | { type: "save"; key: string; value: string | null }
  | AppResult;
