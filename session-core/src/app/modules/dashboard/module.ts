// The dashboard of the objectives: reads them while it is in front, filters and orders them.
import * as z from "zod";
import { AppProblem, type Trouble, trouble } from "../../contract.ts";
import { type Context, defineModule, type Module, type Place } from "../../module.ts";
import { Action, type Objective, Part, State, Who } from "./contract.ts";
import { aboutOf, type Read, readObjectives, STATES, WHO } from "./source.ts";

/** How often it is read while it is in front. */
const EVERY = 60_000;
const FILTER = "filter";
const LAST = "objectives";
const Filter = z.object({ who: Who.nullable(), state: State.nullable() });
const ALL: z.infer<typeof Filter> = { who: null, state: null };

export const dashboard = defineModule({
  id: "dashboard",
  title: "Dashboard",
  icon: "dashboard",
  order: 10,
  platforms: ["android", "windows"],
  routes: ["dashboard", "dashboard/:objective"],
  services: ["objectives", "save", "review"],
  permissions: [],
  repeat: ["filter", "reload"],
  action: Action,
  part: Part,
  create: (context) => new Dashboard(context),
});

class Dashboard implements Module<Action> {
  private readonly context: Context<Part>;
  private filter = ALL;
  private read: Read | null = null;
  private current = false;
  private problem: Trouble | null = null;
  private opened: string | null = null;
  private timer: ReturnType<typeof setInterval> | undefined;
  private reading: Promise<void> | null = null;

  constructor(context: Context<Part>) {
    this.context = context;
    const saved = context.saved();
    this.filter = Filter.safeParse(parsed(saved[FILTER])).data ?? ALL;
    try {
      if (saved[LAST]) this.read = readObjectives(parsed(saved[LAST]));
    } catch {
      // Saved by a version that read it in another way: it is read again.
    }
  }

  show({ params }: Place): void {
    this.opened = params.objective ?? null;
    this.attach();
    if (this.timer) return;
    this.timer = setInterval(() => this.load().catch(() => {}), EVERY);
    // The part shows the problem.
    this.load().catch(() => {});
  }

  hide(): void {
    clearInterval(this.timer);
    this.timer = undefined;
  }

  stop(): void {
    this.hide();
  }

  attach(): void {
    this.showList();
    this.showOpened();
  }

  async act(action: Action): Promise<void> {
    switch (action.do) {
      case "filter":
        this.filter = { who: action.who, state: action.state };
        this.context.save(FILTER, JSON.stringify(this.filter));
        return this.showList();
      case "reload":
        return this.load();
      case "review": {
        const all = [...(this.read?.unlinked ?? []), ...(this.read?.objectives ?? []).flatMap((o) => o.waiting)];
        if (!all.some((w) => w.id === action.item)) throw new AppProblem("not_found");
        const about = aboutOf(action.item);
        if (!about) throw new AppProblem("bad_command", "This is answered in its session.");
        await this.context.ask({ service: "review", about });
      }
    }
  }

  private load(): Promise<void> {
    this.reading ??= this.refresh().finally(() => {
      this.reading = null;
    });
    return this.reading;
  }

  private async refresh(): Promise<void> {
    try {
      const answer = await this.context.ask({ service: "objectives" });
      const read = readObjectives(answer);
      this.current = read.known;
      if (read.known) {
        this.read = read;
        this.problem = null;
        this.context.save(LAST, JSON.stringify(answer));
      } else {
        // Its empty list says nothing: the last ones stay, also in what is saved.
        this.read = this.read ? { ...this.read, stale: read.stale, unlinked: read.unlinked } : read;
        this.problem = trouble("objectives_unknown");
      }
    } catch (error) {
      this.current = false;
      this.problem = trouble(error instanceof AppProblem ? error.code : "failed");
      throw error;
    } finally {
      this.attach();
    }
  }

  private showList(): void {
    const all = this.read?.objectives ?? [];
    const count = <C extends string>(texts: Record<C, string>, of: (o: Objective) => C) =>
      (Object.entries(texts) as [C, string][]).map(([code, label]) => ({ code, label, count: all.filter((o) => of(o) === code).length }));
    const { who, state } = this.filter;
    this.context.show({
      type: "list",
      current: this.current,
      problem: this.problem,
      stale: this.read?.stale ?? false,
      at: this.read?.at ?? null,
      committedAt: this.read?.committedAt ?? null,
      filter: this.filter,
      choices: { who: count(WHO, (o) => o.who.code), state: count(STATES, (o) => o.state.code) },
      objectives: all.filter((o) => (!who || o.who.code === who) && (!state || o.state.code === state)).sort(inOrder),
      total: all.length,
      unlinked: { label: "Not linked to an objective", waiting: this.read?.unlinked ?? [] },
    });
  }

  private showOpened(): void {
    if (!this.opened) return;
    this.context.show({
      type: "objective",
      current: this.current,
      problem: this.problem,
      stale: this.read?.stale ?? false,
      at: this.read?.at ?? null,
      committedAt: this.read?.committedAt ?? null,
      id: this.opened,
      objective: this.read?.objectives.find((o) => o.id === this.opened) ?? null,
    });
  }
}

/** Who has to act comes first, then the state, both in the order of their texts. */
function inOrder(a: Objective, b: Objective): number {
  const rank = (o: Objective) => Object.keys(WHO).indexOf(o.who.code) * 10 + Object.keys(STATES).indexOf(o.state.code);
  return rank(a) - rank(b) || a.title.localeCompare(b.title, "en");
}

function parsed(text: string | undefined): unknown {
  try {
    return JSON.parse(text ?? "null");
  } catch {
    return null;
  }
}
