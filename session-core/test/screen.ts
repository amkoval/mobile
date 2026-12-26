// The interface in a test: sends commands, keeps what the core shows, and checks each message against the contract.
import { isDeepStrictEqual } from "node:util";
import { expect } from "vitest";
import { CONTRACT, type Command, Event, type Item, type Result } from "../src/contract.ts";
import { SessionCore } from "../src/core.ts";

type Of<T extends Event["type"]> = Extract<Event, { type: T }>;
type Body = Command extends infer C ? (C extends Command ? Omit<C, "id"> : never) : never;

export class Screen {
  readonly events: Event[] = [];
  /** What the core asked to save. */
  readonly saved: Record<string, string> = {};
  readonly items = new Map<number, Item>();
  private readonly core: SessionCore;
  private readonly waiting = new Set<() => void>();
  private ids = 0;

  constructor() {
    this.core = new SessionCore((event) => this.take(JSON.parse(JSON.stringify(event))));
  }

  static async start(saved: Record<string, string> = {}): Promise<Screen> {
    const screen = new Screen();
    Object.assign(screen.saved, saved);
    expect((await screen.do({ do: "start", contract: CONTRACT, saved })).ok).toBe(true);
    return screen;
  }

  async do(command: Body): Promise<Result> {
    return this.raw({ id: `c${++this.ids}`, ...command });
  }

  async raw(command: { id: string } & Record<string, unknown>): Promise<Result> {
    await this.core.handle(command);
    return this.events.findLast((e): e is Result => e.type === "result" && e.id === command.id)!;
  }

  last<T extends Event["type"]>(type: T): Of<T> | undefined {
    return this.events.findLast((e): e is Of<T> => e.type === type);
  }

  /** The text of all shown items, in order. */
  texts(): string[] {
    return [...this.items.values()].sort((a, b) => a.seq - b.seq).map((i) => i.text);
  }

  async until(what: string, test: () => unknown, timeout = 8_000): Promise<void> {
    if (test()) return;
    await new Promise<void>((resolve, reject) => {
      const check = () => {
        if (!test()) return;
        clearTimeout(timer);
        this.waiting.delete(check);
        resolve();
      };
      const timer = setTimeout(() => {
        this.waiting.delete(check);
        reject(new Error(`never came: ${what}; last events: ${JSON.stringify(this.events.slice(-5)).slice(0, 1500)}`));
      }, timeout);
      this.waiting.add(check);
    });
  }

  listed = () => this.last("sessions")?.current === true;
  live = () => this.last("conversation")?.state.sync === "live";

  private take(event: Event): void {
    // Parsing drops what the contract does not name, so a difference is an undocumented field.
    const known = Event.parse(event);
    if (!isDeepStrictEqual(known, event)) throw new Error(`not in the contract: ${JSON.stringify(event)}`);
    this.events.push(event);
    if (event.type === "save") {
      if (event.value === null) delete this.saved[event.key];
      else this.saved[event.key] = event.value;
    }
    if (event.type === "conversation") {
      if (event.reset) this.items.clear();
      for (const item of event.items) this.items.set(item.seq, item);
      for (const seq of event.removed) this.items.delete(seq);
    }
    for (const check of [...this.waiting]) check();
  }
}
