// This page or app as a confirmed source of the hub, and the list of all of them. The host has the key and signs; here is
// what is asked, when it is asked again, and what each answer means. Before the host told what it is, nothing is sent.
import * as z from "zod";
import type { ConnectionStatus } from "../../../contract.ts";
import { type AppProblemCode, AppProblem, HubAnswer, type SourceCall, trouble } from "../../contract.ts";
import type { Context, Paseo } from "../../module.ts";
import { Choices } from "./choices.ts";
import { AGAIN, codeOf, isUnsure, readSigned, waitOf } from "./hub.ts";
import { NewAgent } from "./new-agent.ts";
import { Made, type NewAgentChoicesPart, type NewAgentPart, type OwnSource, SOURCE_STATES, type SourceAction, type SourcesPart } from "./sources-contract.ts";

/** The hub keeps a request only for a while, so it is given again until it is decided. */
const REPEAT = 5_000;
/** After its end the hub still tells what became of it. */
const LATE = 10_000;
/** From when the hub answers only what is confirmed is set a week before, and a page can stay open for longer. */
const OLD = 12 * 60 * 60_000;
const RETRY = 10 * 60_000;
/** After these the next repeat can get an answer. */
const PASSING: readonly AppProblemCode[] = ["too_often", "unreachable", "no_answer", "bad_answer", "server_offline", "list_behind"];

const time = z.string().nullable();
const List = z.object({
  seq: z.number().int(),
  sources: z.array(z.object({
    id: z.string(),
    type: z.string(),
    name: z.string(),
    phone: time,
    confirms: z.boolean().nullable(),
    added_at: time,
    expires_at: time,
    last_used: time,
    state: z.enum(["active", "expired", "suspended", "blocked"]),
    blocked_at: time,
    blocked_by: time,
    this_one: z.boolean(),
  })),
});
type List = z.infer<typeof List>;
const Start = z.object({ now: z.number().optional().catch(undefined), required_from: z.string().nullish() });
const Requested = z.object({ state: z.enum(["waiting", "confirmed", "refused", "expired"]) });
const Blocked = z.object({ state: z.literal("blocked") });
type Block = Extract<SourceCall, { do: "block" }>;

export class Sources {
  private readonly context: Context<SourcesPart | NewAgentPart | NewAgentChoicesPart>;
  private readonly mayChange: () => void;
  private readonly agent: NewAgent;
  private readonly choices: Choices;
  private told: OwnSource | null = null;
  private state: SourcesPart["own"]["state"] = "none";
  private request: SourcesPart["request"] = null;
  /** By the clock here. */
  private ends = 0;
  private list: List | null = null;
  private reading: Promise<void> | null = null;
  private problem: SourcesPart["problem"] = null;
  /** `ahead`: how much the clock of the hub is before ours. */
  private required: { from: string; ahead: number } | null = null;
  /** Counts the readings of it: only the last one counts. */
  private starts = 0;
  /** When it is read again; never for a blocked source. */
  private due = Infinity;
  private clock: ReturnType<typeof setTimeout> | undefined;
  private readonly blocking = new Map<string, Promise<void>>();
  /** Those without an answer: given again, they are the same request. */
  private readonly unsure = new Map<string, Block>();
  /** Counts the requests to be confirmed: what an older one still gets is dropped. */
  private round = 0;
  private timer: ReturnType<typeof setTimeout> | undefined;
  private shown = "";

  constructor(context: Context<SourcesPart | NewAgentPart | NewAgentChoicesPart>, paseo: () => Pick<Paseo, "listed" | "providers">, mayChange: () => void) {
    this.context = context;
    this.mayChange = mayChange;
    this.agent = new NewAgent(context, paseo, (call) => this.signed(call));
    this.choices = new Choices(context, paseo);
  }

  /** Another one may be connected. After a sleep of this device the timer is late, so a new connection looks too. */
  computer(state: ConnectionStatus["state"]): void {
    this.choices.computer(state === "off");
    if (state === "online") this.look();
  }

  tell(source: OwnSource): void {
    const before = this.told;
    this.told = source;
    if (source.blocked) {
      this.state = "blocked";
      this.end();
      this.request = this.list = this.problem = null;
    } else if (before?.id !== source.id || this.state === "blocked") {
      this.state = source.id === null ? "none" : "unknown";
      this.list = this.problem = null;
    }
    if (source.pending && !this.request) this.follow(source.pending);
    this.show();
    this.agent.source(source);
    if (source.blocked) this.rest();
    else void this.start();
  }

  attach(): void {
    this.shown = "";
    this.show();
    this.agent.attach();
    this.choices.attach();
  }

  /** The host keeps the request that waits, so the next core goes on with it. */
  stop(): void {
    clearTimeout(this.timer);
    this.round += 1;
    this.rest();
    this.agent.stop();
  }

  async act(action: SourceAction): Promise<void> {
    if (!this.told) throw new AppProblem("unavailable");
    switch (action.do) {
      case "sources_read":
        await Promise.all([this.start(), this.read()]);
        return;
      case "source_confirm":
        this.mayChange();
        return this.confirm();
      case "source_drop":
        return this.drop();
      case "source_block":
        this.mayChange();
        return this.block(action.source, action.seq);
      case "new_agent":
        this.mayChange();
        if (this.state === "none") throw new AppProblem("source_unconfirmed");
        if (this.state === "expired" || this.state === "suspended" || this.state === "blocked") throw new AppProblem(`source_${this.state}`);
        return this.agent.start(action);
      case "new_agent_choices":
        return this.choices.read();
      case "new_agent_again":
        this.mayChange();
        return this.agent.again();
      case "new_agent_cancel":
        this.mayChange();
        return this.agent.cancel();
      case "new_agent_drop":
        return this.agent.drop();
    }
  }

  /** It only informs, so nobody hears when it cannot be read; what was known stays. */
  private async start(): Promise<void> {
    if (this.state === "blocked") return;
    const mine = ++this.starts;
    this.plan(RETRY);
    try {
      const { now, required_from } = readSigned(Start, await this.ask({ do: "start" }));
      if (mine !== this.starts) return;
      const from = Date.parse(required_from ?? "");
      this.required = Number.isNaN(from) ? null : { from: new Date(from).toISOString(), ahead: now === undefined ? 0 : now - Date.now() };
      this.plan(OLD);
    } catch {}
    // Also after a failure: the time that is known can have passed since.
    if (mine === this.starts) this.show();
  }

  private look(): void {
    if (this.due === Infinity) return;
    this.show();
    if (Date.now() >= this.due) void this.start();
    else this.plan(this.due - Date.now());
  }

  /** One timer for both: to read again, and for the time that passes before that. */
  private plan(wait: number): void {
    clearTimeout(this.clock);
    this.due = Date.now() + wait;
    const passes = this.required ? Date.parse(this.required.from) - this.required.ahead - Date.now() : 0;
    this.clock = setTimeout(() => this.look(), passes > 0 ? Math.min(passes, wait) : wait);
  }

  private rest(): void {
    clearTimeout(this.clock);
    this.starts += 1;
    this.due = Infinity;
  }

  private async confirm(): Promise<void> {
    if (this.state === "confirmed" || this.request?.state === "starting" || this.request?.state === "waiting") throw new AppProblem("bad_command");
    this.end();
    const round = this.round;
    this.request = { state: "starting", code: null, until: null, problem: null };
    this.show();
    try {
      const made = readSigned(Made, await this.ask({ do: "new" }));
      if (round !== this.round || !this.told) return;
      this.told = { ...this.told, id: made.id, blocked: null };
      this.state = "none";
      this.list = null;
      this.agent.source(this.told);
      this.follow(made);
      if (this.due === Infinity) void this.start();
    } catch (error) {
      if (round === this.round) this.failed(error);
    }
  }

  private follow({ code, until, left }: { code: string; until: string; left: number }): void {
    this.request = { state: "waiting", code, until, problem: null };
    this.ends = Date.now() + left;
    this.show();
    void this.repeat(++this.round);
  }

  private async repeat(round: number): Promise<void> {
    let wait = REPEAT;
    try {
      const answer = await this.ask({ do: "request" });
      if (round !== this.round) return;
      wait = Math.max(wait, waitOf(answer));
      const { state } = readSigned(Requested, answer);
      this.request = { ...this.request!, state, problem: null };
      if (state !== "waiting") {
        this.end();
        if (state === "confirmed") {
          this.state = "confirmed";
          void this.read();
        }
        return this.show();
      }
    } catch (error) {
      if (round !== this.round) return;
      const code = codeOf(error);
      if (!PASSING.includes(code)) {
        this.end();
        return this.failed(error);
      }
      this.request = { ...this.request!, problem: trouble(code) };
    }
    if (Date.now() > this.ends + LATE) {
      this.end();
      this.request = { ...this.request!, state: "expired", problem: null };
    } else this.timer = setTimeout(() => void this.repeat(round), wait);
    this.show();
  }

  private failed(error: unknown): void {
    this.request = { state: "failed", code: this.request?.code ?? null, until: this.request?.until ?? null, problem: trouble(codeOf(error)) };
    this.show();
  }

  /** No repeat after this, and the host does not go on with it in the next core. */
  private end(): void {
    clearTimeout(this.timer);
    this.round += 1;
    if (this.request) void this.context.ask({ service: "source", call: { do: "end" } }).catch(() => {});
  }

  private drop(): void {
    this.end();
    this.request = null;
    this.show();
  }

  private read(): Promise<void> {
    if (!this.told?.id || this.told.blocked) return Promise.resolve();
    this.reading ??= this.load(this.told.id).finally(() => {
      this.reading = null;
      this.show();
    });
    this.show();
    return this.reading;
  }

  private async load(id: string): Promise<void> {
    try {
      const list = readSigned(List, await this.ask({ do: "list" }));
      if (this.told?.id !== id || this.told.blocked) return;
      this.list = list;
      this.problem = null;
      const own = list.sources.find((s) => s.this_one)?.state;
      this.state = own === "active" ? "confirmed" : (own ?? "none");
    } catch (error) {
      if (this.told?.id === id && !this.told.blocked && !this.isOwn(codeOf(error))) this.problem = trouble(codeOf(error));
    }
  }

  private async block(source: string, seq: number): Promise<void> {
    if (!/^[0-9a-f]{32}$/.test(source)) throw new AppProblem("source_unknown");
    const going = this.blocking.get(source);
    if (going) return going;
    if (this.list && this.list.seq !== seq) throw new AppProblem("list_changed");
    const now = this.sendBlock(source, seq).finally(() => {
      this.blocking.delete(source);
      this.show();
    });
    this.blocking.set(source, now);
    this.show();
    return now;
  }

  private async sendBlock(source: string, seq: number): Promise<void> {
    const key = `${source} ${seq}`;
    const call: Block = this.unsure.get(key) ?? { do: "block", source, body: { request_id: crypto.randomUUID(), seq } };
    const send = async () => readSigned(Blocked, await this.ask(call));
    try {
      await send().catch(async (error) => {
        if (!isUnsure(error)) throw error;
        await new Promise((resolve) => setTimeout(resolve, AGAIN));
        await send();
      });
      this.unsure.delete(key);
    } catch (error) {
      const code = codeOf(error);
      if (isUnsure(error)) {
        this.unsure.set(key, call);
        throw new AppProblem("no_answer");
      }
      this.unsure.delete(key);
      this.isOwn(code);
      if (code === "list_changed" || code === "source_unknown") await this.read();
      throw error;
    }
    if (this.list) this.list = { ...this.list, sources: this.list.sources.map((s) => (s.id === source ? { ...s, state: "blocked" as const } : s)) };
    // For the time and the name of who blocked it, and the number of the new list.
    await this.read();
  }

  private async ask(call: SourceCall): Promise<HubAnswer> {
    return HubAnswer.parse(await this.context.ask({ service: "source", call }));
  }

  /** For the new agent: a refusal can also tell what became of this page or app. */
  private async signed(call: SourceCall): Promise<HubAnswer> {
    const answer = await this.ask(call);
    try {
      if (answer.status >= 400) readSigned(z.unknown(), answer);
    } catch (error) {
      if (this.isOwn(codeOf(error))) this.show();
    }
    return answer;
  }

  /** Whether the code is about this page or app itself. That it is blocked, the host tells: it has the date. */
  private isOwn(code: AppProblemCode): boolean {
    const state = ({ source_unconfirmed: "none", source_expired: "expired", source_suspended: "suspended", source_blocked: "blocked" } as const)[code as "source_expired"];
    if (state === undefined) return false;
    this.state = state;
    this.list = null;
    return true;
  }

  private show(): void {
    if (!this.told) return;
    const own = this.list?.sources.find((s) => s.this_one);
    const part: SourcesPart = {
      type: "sources",
      own: {
        state: this.state, type: this.told.type, name: own?.name ?? this.told.name, expiresAt: own?.expires_at ?? null,
        blockedAt: this.told.blocked?.at ?? own?.blocked_at ?? null, blockedBy: this.told.blocked?.by ?? own?.blocked_by ?? null,
        requiredFrom: this.required?.from ?? null, needed: this.required !== null && Date.parse(this.required.from) <= Date.now() + this.required.ahead,
      },
      request: this.request,
      list: this.list && {
        seq: this.list.seq,
        sources: this.list.sources.map((s) => ({
          id: s.id, type: s.type, name: s.name, phone: s.phone, confirms: s.confirms === true, addedAt: s.added_at, expiresAt: s.expires_at, lastUsed: s.last_used,
          state: { code: s.state, label: SOURCE_STATES[s.state] }, blockedAt: s.blocked_at, blockedBy: s.blocked_by, thisOne: s.this_one, blocking: this.blocking.has(s.id),
        })),
      },
      reading: this.reading !== null,
      problem: this.problem,
    };
    const text = JSON.stringify(part);
    if (text === this.shown) return;
    this.shown = text;
    this.context.show(part);
  }
}
