// What the form for a new agent offers: the providers of the connected computer with their models and modes, which Paseo
// tells whoever may read, and the directories where agents work already.
import { trouble } from "../../contract.ts";
import type { Context, Paseo } from "../../module.ts";
import { AgentForm, type NewAgentChoicesPart, PROVIDER_STATES } from "./sources-contract.ts";

type Provider = Parameters<Parameters<Paseo["providers"]>[0]>[0][number];
type Shown = NonNullable<NewAgentChoicesPart["providers"]>;

/** Directories, the last used first. */
const MOST = 50;
const NONE: Omit<NewAgentChoicesPart, "type"> = { server: null, reading: false, problem: null, providers: null, directories: [] };

export class Choices {
  private readonly context: Context<NewAgentChoicesPart>;
  private readonly paseo: () => Pick<Paseo, "listed" | "providers">;
  private now = NONE;
  private reading: Promise<void> | null = null;
  private asked = false;

  constructor(context: Context<NewAgentChoicesPart>, paseo: () => Pick<Paseo, "listed" | "providers">) {
    this.context = context;
    this.paseo = paseo;
  }

  read(): Promise<void> {
    this.reading ??= this.load().finally(() => (this.reading = null));
    return this.reading;
  }

  /** `off`: there is none. One that cannot be reached for a while is still the same. */
  computer(off: boolean): void {
    const { server } = this.now;
    if (server !== null && (off || (this.server() ?? server) !== server)) this.show(NONE);
  }

  attach(): void {
    if (this.asked) this.show({});
  }

  private async load(): Promise<void> {
    const server = this.server();
    this.show({ ...(server === this.now.server ? {} : NONE), server, reading: true, problem: null, directories: this.directories() });
    let last: Provider[] = [];
    const mine = () => this.now.server === server;
    try {
      await this.paseo().providers((providers) => {
        last = providers;
        if (mine()) this.show({ providers: providers.map(shown) });
      });
      // What did not come in all this time does not come.
      if (mine()) this.show({ reading: false, providers: last.map((p) => shown(p.state === "loading" ? { ...p, state: "error" } : p)) });
    } catch (error) {
      const code = (error as { code?: unknown }).code === "not_connected" ? "not_connected" : "refused";
      if (mine()) this.show({ reading: false, problem: trouble(code) });
    }
  }

  private server(): string | null {
    return this.paseo().listed().computer?.server ?? null;
  }

  private directories(): string[] {
    const listed = this.paseo().listed().sessions.filter(({ session }) => !session.internal);
    listed.sort((a, b) => b.session.activeAt.localeCompare(a.session.activeAt));
    return [...new Set(listed.flatMap(({ directory }) => (directory !== null && fits("directory", directory) ? [directory] : [])))].slice(0, MOST);
  }

  private show(change: Partial<typeof NONE>): void {
    this.asked = true;
    this.now = { ...this.now, ...change };
    this.context.show({ type: "new_agent_choices", ...this.now });
  }
}

/** Whether the hub would take it. */
const fits = (field: "provider" | "model" | "mode" | "directory", value: string) => AgentForm.shape[field].safeParse(value).data === value;

function shown({ id, name, state, ...lists }: Provider): Shown[number] {
  const models = lists.models.filter((model) => fits("model", model.id));
  const modes = lists.modes.filter((mode) => fits("mode", mode.id));
  const code = state === "ready" && (models.length === 0 || modes.length === 0 || !fits("provider", id)) ? "incomplete" : state;
  return { id, name, state: { code, label: PROVIDER_STATES[code] }, models, modes };
}
