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
  failed: "Something went wrong.",
} satisfies Record<ProblemCode, string> & Record<string, string>;

export type AppProblemCode = keyof typeof PROBLEMS;
export const AppProblemCode = named(
  "AppProblemCode",
  z.enum(Object.keys(PROBLEMS) as [AppProblemCode, ...AppProblemCode[]]),
  "What went wrong: the codes of the session contract, and those of the app. not_declared: the module did not declare the service. " +
    "unavailable: this host does not have it. no_hub: the user has not connected this app to the hub. not_known: the hub was reached, but has not been told yet. " +
    "no_microphone, no_sound, no_dictation, no_words: why a dictation gave no text. low_memory: the host does not let one start now. interrupted: the core ended before it was done; it was not tried again.",
);

/** A code with its text. */
export const labelled = <T extends z.ZodType>(code: T) => z.object({ code, label: z.string() });
export const Trouble = named("Trouble", labelled(AppProblemCode), "A problem, with the text to show.");
export type Trouble = z.infer<typeof Trouble>;
export const trouble = (code: AppProblemCode): Trouble => ({ code, label: PROBLEMS[code] });

/** An error for the interface. Its message is for a log: no addresses, keys or texts of a session. */
export class AppProblem extends Error {
  readonly code: AppProblemCode;
  constructor(code: AppProblemCode, message: string = code) {
    super(message);
    this.code = code;
  }
}

/** What a module can declare. The shell refuses everything else. */
export const Service = named(
  "Service",
  z.enum(["paseo", "save", "objectives", "inbox", "schedules", "workspaces", "link", "review", "interface", "microphone", "dictation"]),
  "paseo: the sessions of the computer, within the core. save: keep texts. The others are asked of the host, see Ask.",
);
export type Service = z.infer<typeof Service>;

export const Permission = named("Permission", z.enum(["microphone", "notifications"]), "A permission of the platform, asked for when the module needs it.");
export type Permission = z.infer<typeof Permission>;

const ask = <N extends string, S extends z.ZodRawShape>(service: N, about: string, shape: S) =>
  z.strictObject({ service: z.literal(service), ...shape }).describe(about);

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
  ]),
  "What a module asks of the host. Not in the list, and never to be added: allowing a request, a key, a command to run.",
);
export type Ask = z.infer<typeof Ask>;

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

const Done = Result.options[0].describe("A command was done. The fields beside `ok` belong to actions of the session contract.");
const Failed = event("result", "A command failed.", { id: z.string(), ok: z.literal(false), problem: Trouble, message: z.string().optional().describe("For a log, not to show.") });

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
