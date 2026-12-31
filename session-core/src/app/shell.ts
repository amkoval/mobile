// The shell: switches between modules, keeps where each one is, and hands out what a module declared. It knows no
// module by name.
import * as z from "zod";
import { CONTRACT, Problem } from "../contract.ts";
import { SessionCore } from "../core.ts";
import { PASEO_VERSION } from "../paseo.ts";
import {
  APP_CONTRACT, AppProblem, type AppProblemCode, type Ask, type HostMessage, type Message, messages, type Service, type ToHost, type ToInterface, trouble,
} from "./contract.ts";
import { type Context, type Definition, type Done, type Module, type Paseo, type Place, placeOf } from "./module.ts";
import { MODULES } from "./registry.ts";

const HISTORY = 50;
const SHELL = "shell";
/** Where the way came from when `go` led into another module: the visits and the history to put back. */
const Origin = z.object({
  visits: z.array(z.string()).min(1),
  history: z.array(z.string()).min(1),
  /** The length of the history of the module it led to; back at that length means back to here. */
  depth: z.number().int(),
});
const Kept = z.object({ visits: z.array(z.string()), histories: z.record(z.string(), z.array(z.string())), origins: z.array(Origin).default([]) });

export interface Options {
  modules?: readonly Definition[];
  /** The service `paseo`; a test can give its own. */
  paseo?: (...of: Parameters<Context["paseo"]>) => Paseo;
}

export class AppCore {
  private readonly post: (event: ToHost) => void;
  private readonly makePaseo: NonNullable<Options["paseo"]>;
  private readonly all: readonly Definition[];
  private readonly schemas: ReturnType<typeof messages>;
  /** Those of this platform, in order. */
  private modules: Definition[] = [];
  private readonly live = new Map<string, Module>();
  private readonly histories = new Map<string, string[]>();
  /** The modules as they were visited, each once, the one in front last. */
  private visits: string[] = [];
  /** From the first to the last. A `switch` or the host ends this way. */
  private origins: z.infer<typeof Origin>[] = [];
  private readonly saved = new Map<string, string>();
  private readonly asks = new Map<string, { resolve(value: unknown): void; reject(problem: AppProblem): void }>();
  private asked = 0;
  private started = false;
  private attached = false;
  private windowShown = false;
  /** What the module in front was told last. */
  private front: { id: string; path: string } | null = null;

  constructor(post: (event: ToHost) => void, options: Options = {}) {
    this.post = post;
    this.all = options.modules ?? MODULES;
    this.makePaseo = options.paseo ?? ((emit) => new SessionCore(emit));
    this.schemas = messages(this.all);
    this.post({ type: "ready", contract: APP_CONTRACT, sessions: CONTRACT, paseo: PASEO_VERSION });
  }

  /** Takes one message of the host, which can hold one of the interface. */
  async handle(input: unknown): Promise<void> {
    const raw = input as { do?: unknown; message?: unknown; again?: unknown } | null | undefined;
    if (raw?.do === "interface") {
      return this.answered(raw.message, (event) => this.post({ type: "interface", message: event }), () => {
        const message = this.read(this.schemas.AppCommand, raw.message) as Message;
        if (!this.started) throw new AppProblem("bad_command", "The host has not started the core.");
        return this.command(message, raw.again === true);
      });
    }
    if (raw?.do === "answer") {
      const { success, data } = this.schemas.HostCommand.safeParse(input);
      if (success) this.takeAnswer(data as Extract<HostMessage, { do: "answer" }>);
      return;
    }
    return this.answered(input, this.post, () => this.hostCommand(this.read(this.schemas.HostCommand, input) as HostMessage));
  }

  /** Runs one command and sends its one result. */
  private async answered(input: unknown, post: (event: Extract<ToInterface, { type: "result" }>) => void, run: () => unknown): Promise<void> {
    const given = (input as { id?: unknown } | null | undefined)?.id;
    const id = typeof given === "string" ? given : "";
    try {
      post({ type: "result", id, ok: true, ...((await run()) as Done | undefined) });
    } catch (error) {
      const { code, message } = problemOf(error);
      const refusal = error instanceof AppProblem ? error.refusal : undefined;
      post({ type: "result", id, ok: false, problem: trouble(code), message, ...(refusal ? { refusal } : {}) });
    }
  }

  private read(schema: z.ZodType, input: unknown): unknown {
    const { success, data } = schema.safeParse(input);
    // Without the text: it can hold a key.
    if (!success) throw new AppProblem("bad_command", "Not a message of this contract.");
    return data;
  }

  private hostCommand(command: HostMessage): unknown {
    if (command.do === "start") return this.start(command);
    if (!this.started) throw new AppProblem("bad_command", "The first command is `start`.");
    switch (command.do) {
      case "window":
        this.windowShown = command.shown;
        return this.present();
      case "open":
        // Whoever comes from a notification has not come from the place that happens to be in front.
        return this.enter(this.known(command.path), command.path);
      case "tell":
        return this.use(command.module).tell!(command.command);
      case "stop":
        for (const module of this.live.values()) this.guard(module, () => module.stop());
        this.live.clear();
        this.front = null;
        this.started = false;
        return;
    }
  }

  private start({ contract, platform, saved = {} }: Extract<HostMessage, { do: "start" }>): void {
    if (contract !== APP_CONTRACT) throw new AppProblem("wrong_contract", `This core speaks app contract ${APP_CONTRACT}.`);
    if (this.started) throw new AppProblem("bad_command", "The core is already started.");
    this.started = true;
    this.modules = this.all.filter((m) => m.platforms.includes(platform)).sort((a, b) => a.order - b.order);
    for (const [key, value] of Object.entries(saved)) this.saved.set(key, value);
    const kept = readKept(saved[SHELL]);
    for (const module of this.modules) {
      const paths = kept.histories[module.id]?.filter((path) => placeOf(path, module.routes)) ?? [];
      this.histories.set(module.id, paths[0] === module.id ? paths : [module.id, ...paths]);
    }
    this.visits = kept.visits.filter((id) => this.histories.has(id));
    if (this.visits.length === 0) this.visits = this.modules.slice(0, 1).map((m) => m.id);
    const exists = ({ visits, history }: z.infer<typeof Origin>) =>
      visits.every((id) => this.histories.has(id)) && history.every((path) => placeOf(path, this.definition(visits.at(-1)!).routes));
    if (kept.visits.length === this.visits.length && kept.origins.every(exists)) this.origins = kept.origins;
  }

  private command(command: Message, again: boolean): unknown {
    switch (command.do) {
      case "attach":
        if (command.contract !== APP_CONTRACT) throw new AppProblem("wrong_contract", `This core speaks app contract ${APP_CONTRACT}.`);
        this.attached = true;
        this.showShell(true);
        for (const module of this.live.values()) this.guard(module, () => module.attach());
        return;
      case "go":
        return this.go(command.path);
      case "switch":
        this.definition(command.module);
        if (command.module !== this.current()) this.origins = [];
        this.visit(command.module);
        return this.moved();
      case "back":
        // Where it led to was saved, but not whether it had been done.
        if (again) throw new AppProblem("interrupted");
        return this.back();
      case "act": {
        const definition = this.definition(command.module);
        if (again && !definition.repeat.includes(command.action.do)) throw new AppProblem("interrupted");
        return this.use(definition.id).act(command.action, again);
      }
    }
  }

  private definition(id: string): Definition {
    const found = this.modules.find((m) => m.id === id);
    if (!found) throw new AppProblem("no_module");
    return found;
  }

  /** The module of a path that exists. */
  private known(path: string): Definition {
    const definition = this.definition(path.split("/")[0]!);
    if (!placeOf(path, definition.routes)) throw new AppProblem("no_place");
    return definition;
  }

  private go(path: string): void {
    const definition = this.known(path);
    const before = this.current();
    if (before !== definition.id) {
      const origin = { visits: this.visits, history: [...this.histories.get(before)!], depth: path === definition.id ? 1 : 2 };
      return this.enter(definition, path, [...this.origins, origin].slice(-HISTORY));
    }
    const history = this.histories.get(before)!;
    if (path === definition.id) history.length = 1;
    else if (history.at(-1) !== path) history.push(path);
    if (history.length > HISTORY) history.splice(1, history.length - HISTORY);
    this.moved();
  }

  /** Opens a place with only the module's first screen behind it. */
  private enter(definition: Definition, path: string, origins: z.infer<typeof Origin>[] = []): void {
    this.origins = origins;
    this.histories.set(definition.id, path === definition.id ? [path] : [definition.id, path]);
    this.visit(definition.id);
    this.moved();
  }

  private back(): void {
    const history = this.histories.get(this.current())!;
    const origin = this.origins.at(-1);
    if (origin && history.length <= origin.depth) {
      this.origins = this.origins.slice(0, -1);
      this.visits = [...origin.visits];
      this.histories.set(this.current(), [...origin.history]);
    } else if (history.length > 1) history.pop();
    else if (this.visits.length > 1) this.visits.pop();
    else throw new AppProblem("no_place", "This is the first screen.");
    this.moved();
  }

  private current(): string {
    return this.visits.at(-1)!;
  }

  private visit(id: string): void {
    this.visits = [...this.visits.filter((other) => other !== id), id];
  }

  private place(): Place {
    const definition = this.definition(this.current());
    return placeOf(this.histories.get(definition.id)!.at(-1)!, definition.routes)!;
  }

  private moved(): void {
    this.save(SHELL, JSON.stringify({ visits: this.visits, histories: Object.fromEntries(this.histories), origins: this.origins }));
    this.showShell();
    this.present();
  }

  private showShell(reset = false): void {
    this.tellInterface({
      type: "shell",
      modules: this.modules.map(({ id, title, icon }) => ({ id, title, icon })),
      module: this.current(),
      ...this.place(),
      back: this.origins.length > 0 || this.visits.length > 1 || this.histories.get(this.current())!.length > 1,
      ...(reset ? { reset } : {}),
    });
  }

  /** Shows the module in front where it should be, and hides the one before. */
  private present(): void {
    const next = this.windowShown ? { id: this.current(), path: this.place().path } : null;
    const before = this.front;
    if (before?.id === next?.id && before?.path === next?.path) return;
    this.front = next;
    if (before && before.id !== next?.id) {
      // It is missing when it could not even be made.
      const module = this.live.get(before.id);
      if (module) this.guard(module, () => module.hide());
    }
    if (next) {
      const place = this.place();
      try {
        this.use(next.id).show(place);
      } catch (error) {
        this.failed(next.id, error);
      }
    }
  }

  /** The module, made when it is needed for the first time. */
  private use(id: string): Module {
    const definition = this.definition(id);
    let module = this.live.get(id);
    if (!module) this.live.set(id, (module = definition.create(this.contextOf(definition))));
    return module;
  }

  private contextOf(definition: Definition): Context {
    const { id } = definition;
    const own = `${id}/`;
    const need = (service: Service) => {
      if (!definition.services.includes(service)) throw new AppProblem("not_declared", `${id} did not declare ${service}.`);
    };
    return {
      show: (part) => this.tellInterface({ type: "part", module: id, part }),
      failed: (error) => this.failed(id, error),
      ask: async (ask) => {
        if (ask.service !== "permission") need(ask.service);
        const permission = ask.service === "permission" ? ask.permission : ask.service === "microphone" ? "microphone" : null;
        if (permission && !definition.permissions.includes(permission)) throw new AppProblem("not_declared", `${id} did not declare ${permission}.`);
        return this.ask(id, ask);
      },
      saved: () => {
        need("save");
        return Object.fromEntries([...this.saved].flatMap(([key, value]) => (key.startsWith(own) ? [[key.slice(own.length), value]] : [])));
      },
      save: (key, value) => {
        need("save");
        this.save(own + key, value);
      },
      paseo: (emit) => {
        need("paseo");
        return this.makePaseo(emit);
      },
    };
  }

  private ask(module: string, ask: Ask): Promise<unknown> {
    const id = `ask${++this.asked}`;
    return new Promise((resolve, reject) => {
      this.asks.set(id, { resolve, reject });
      this.post({ type: "ask", id, module, ask });
    });
  }

  private takeAnswer(answer: Extract<HostMessage, { do: "answer" }>): void {
    const asked = this.asks.get(answer.ask);
    this.asks.delete(answer.ask);
    if (answer.ok) asked?.resolve(answer.value);
    else asked?.reject(new AppProblem(answer.problem, "The host could not do it."));
  }

  private save(key: string, value: string | null): void {
    if (value === null ? !this.saved.delete(key) : this.saved.get(key) === value) return;
    if (value !== null) this.saved.set(key, value);
    this.post({ type: "save", key, value });
  }

  private tellInterface(message: ToInterface): void {
    if (this.attached) this.post({ type: "interface", message });
  }

  /** A mistake in one module leaves the others and the shell alone. */
  private guard(module: Module, work: () => void): void {
    try {
      work();
    } catch (error) {
      for (const [id, one] of this.live) if (one === module) this.failed(id, error);
    }
  }

  private failed(module: string, error: unknown): void {
    this.tellInterface({ type: "trouble", module, problem: trouble(problemOf(error).code) });
  }
}

function problemOf(error: unknown): { code: AppProblemCode; message: string } {
  if (error instanceof AppProblem || error instanceof Problem) return { code: error.code, message: error.message };
  // The text of an unexpected error can hold anything.
  return { code: "failed", message: error instanceof Error ? error.name : "unknown" };
}

function readKept(text: string | undefined): z.infer<typeof Kept> {
  try {
    return Kept.parse(JSON.parse(text ?? ""));
  } catch {
    return { visits: [], histories: {}, origins: [] };
  }
}
