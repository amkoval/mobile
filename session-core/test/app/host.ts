// The native host and the interface in a test: keeps what the core sends, answers what it asks, and checks each message.
import { isDeepStrictEqual } from "node:util";
import { type Event, Problem } from "../../src/contract.ts";
import { APP_CONTRACT, type Ask, type HostMessage, type Message, messages, type Platform, type ToHost, type ToInterface } from "../../src/app/contract.ts";
import type { Paseo } from "../../src/app/module.ts";
import { AppCore, type Options } from "../../src/app/shell.ts";
import { MODULES } from "../../src/app/registry.ts";
import { objectives } from "./objectives.ts";

type Without<C> = C extends { id: string } ? Omit<C, "id"> : never;
type Of<T> = Extract<ToInterface, { type: T }>;
export interface Line {
  from: "interface" | "host" | "core";
  message: unknown;
}

export class Host {
  readonly core: AppCore;
  readonly saved: Record<string, string> = {};
  readonly asked: { module: string; ask: Ask }[] = [];
  /** For the interface. */
  readonly shown: ToInterface[] = [];
  readonly results: Extract<ToHost, { type: "result" }>[] = [];
  /** The talk of the interface and of the services, in order. */
  readonly talk: Line[] = [];
  /** What this host can do; anything else is `unavailable`. One that throws a word answers with that problem. */
  services: Partial<Record<Ask["service"], (ask: Ask) => unknown>> = { objectives };
  private readonly schemas;
  private ids = 0;

  constructor(options: Options = {}) {
    this.schemas = messages(options.modules ?? MODULES);
    this.core = new AppCore((event) => this.take(JSON.parse(JSON.stringify(event))), options);
  }

  /** Started, with a window in front that an interface draws. */
  static async open(options: Options = {}, saved: Record<string, string> = {}, platform: Platform = "windows"): Promise<Host> {
    const host = new Host(options);
    Object.assign(host.saved, saved);
    await host.say({ do: "start", contract: APP_CONTRACT, platform, saved: { ...saved } });
    await host.do({ do: "attach", contract: APP_CONTRACT });
    await host.say({ do: "window", shown: true });
    await settled();
    return host;
  }

  /** As the interface. */
  async do(message: Without<Message>, again?: boolean) {
    return this.raw({ id: `i${++this.ids}`, ...message }, again);
  }

  async raw(message: { id: string } & Record<string, unknown>, again?: boolean) {
    this.talk.push({ from: "interface", message });
    await this.core.handle({ do: "interface", message, ...(again ? { again } : {}) });
    return this.shown.findLast((e): e is Of<"result"> => e.type === "result" && e.id === message.id)!;
  }

  act(module: string, action: { do: string } & Record<string, unknown>, again?: boolean) {
    return this.do({ do: "act", module, action }, again);
  }

  /** As the host. */
  async say(message: Without<HostMessage>) {
    const id = `h${++this.ids}`;
    await this.core.handle({ id, ...message });
    return this.results.find((r) => r.id === id)!;
  }

  shell(): Of<"shell"> {
    return this.shown.findLast((e): e is Of<"shell"> => e.type === "shell")!;
  }

  part(module: string, type: string): any {
    return this.shown.findLast((e): e is Of<"part"> => e.type === "part" && e.module === module && (e.part as { type: string }).type === type)?.part;
  }

  private take(event: ToHost): void {
    const known = this.schemas.HostEvent.parse(event);
    if (!isDeepStrictEqual(known, event)) throw new Error(`not in the contract: ${JSON.stringify(event)}`);
    if (event.type === "interface") {
      this.talk.push({ from: "core", message: event.message });
      this.shown.push(event.message);
    }
    if (event.type === "result") this.results.push(event);
    if (event.type === "save") {
      if (event.value === null) delete this.saved[event.key];
      else this.saved[event.key] = event.value;
    }
    if (event.type === "ask") {
      this.talk.push({ from: "core", message: event });
      this.asked.push({ module: event.module, ask: event.ask });
      const service = this.services[event.ask.service];
      let answer: HostMessage;
      try {
        answer = service
          ? { do: "answer", ask: event.id, ok: true, value: service(event.ask) }
          : { do: "answer", ask: event.id, ok: false, problem: "unavailable" };
      } catch (problem) {
        answer = { do: "answer", ask: event.id, ok: false, problem: problem as "low_memory" };
      }
      queueMicrotask(() => {
        this.talk.push({ from: "host", message: answer });
        void this.core.handle(answer);
      });
    }
  }
}

/** All that follows without waiting for a timer or the network has happened. */
export const settled = () => new Promise((resolve) => setImmediate(resolve));

const AT = "2027-01-04T08:00:00.000Z";

/** Sessions without a computer behind them, for tests of the shell: `a` with a question, `b` with a tool to allow. */
export class FakePaseo implements Paseo {
  readonly got: any[] = [];
  private readonly emit: (event: Event) => void;
  private readonly rows: any[];

  constructor(emit: (event: Event) => void) {
    this.emit = emit;
    const request = (id: string, kind: string, route = "here") => ({
      id, kind, title: "Bash", body: "rm x", actions: [], route,
      questions: kind === "question" ? [{ key: "q", text: "Which?", options: [], multiple: false, freeText: true, optional: false }] : [],
    });
    const row = (id: string, more: object) => ({
      id, title: `Session ${id}`, provider: "claude", model: null, state: "done", busy: false, modes: ["now"], waiting: false, waitingSince: null, labels: [],
      project: null, workspace: null, parent: null, hubTask: null, coordinator: false, internal: false, requests: [], error: null, createdAt: AT, activeAt: AT,
      children: [], draft: false, ...more,
    });
    this.rows = [
      row("a", { state: "needs_input", requests: [request("ask", "question")] }),
      row("b", { state: "needs_input", requests: [request("tool", "tool"), request("task", "question", "hub")], hubTask: "t1" }),
      row("boss", { coordinator: true }),
    ];
    emit({ type: "ready", contract: 1, paseo: "0" });
  }

  session = (id: string) => this.rows.find((r) => r.id === id);
  listed = () => ({ computer: null, current: false, sessions: [] });
  dictate = (): never => {
    throw new Problem("not_connected", "No computer here.");
  };
  providers = async (): Promise<never> => {
    throw new Problem("not_connected", "No computer here.");
  };
  coordinator = () => this.rows.find((r) => r.coordinator).id;

  async handle(command: any): Promise<void> {
    this.got.push(command);
    if (command.do === "open") {
      const session: string = command.session;
      this.emit({ type: "session", session, row: this.session(session) });
      this.emit({ type: "draft", session, text: "" });
      this.emit({
        type: "conversation", session, reset: true, removed: [], state: { sync: "live", older: false },
        items: [
          { seq: 1, at: AT, turn: null, kind: "me", text: "Build the pages." },
          { seq: 2, at: AT, turn: "t", kind: "agent", text: "Done.", blocks: [{ type: "text", spans: [{ text: "Done." }] }] },
        ],
      });
    }
    this.emit({ type: "result", id: command.id, ok: true });
  }
}
