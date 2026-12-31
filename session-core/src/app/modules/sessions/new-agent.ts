// The request for a new agent. The hub only passes it on: the agent is made after the user confirmed it on the phone, and
// what the phone shows is compared here with what the user wrote.
import * as z from "zod";
import { AppProblem, type AppProblemCode, type HubAnswer, type SourceCall, trouble } from "../../contract.ts";
import { type Context, type Paseo, pathOf } from "../../module.ts";
import { compareCard } from "./card.ts";
import { AGAIN, codeOf, isUnsure, readSigned } from "./hub.ts";
import { AGENT_REASONS, AGENT_STATES, AgentForm, COMPARED, type NewAgentPart, type OwnSource } from "./sources-contract.ts";

const SAVED = "new_agent";
/** The hub answers when the state changes, or after this many seconds. */
const WAIT = 45;
const PAUSE = 5_000;
/** An answer that nothing changed, sooner than this, was not waited for. */
const QUICK = 1_000;
/** Longer after its end than this, nothing more is asked. */
const LATE = 60_000;
/** After an earlier one had no answer, these do not say that it was not done. */
const OF_NOW: readonly AppProblemCode[] = ["server_offline", "list_behind", "too_often"];

type State = keyof typeof AGENT_STATES;
type Card = NonNullable<NonNullable<NewAgentPart["request"]>["card"]>;
const OPEN: readonly State[] = ["sending", "unknown", "waiting"];
const enumOf = <T extends string>(texts: Record<T, string>) => z.enum(Object.keys(texts) as [T, ...T[]]);
const time = z.string().nullable();
const Answer = z.object({
  request_id: z.string(),
  state: z.enum(["waiting", "created", "refused", "expired", "cancelled", "failed"]),
  reason: z.string().nullish(),
  agent_id: z.string().nullish(),
  card_text: z.string().nullish(),
  expires_at: time.nullish(),
});
const Saved = z.object({ id: z.uuid(), state: enumOf(AGENT_STATES), reason: enumOf(AGENT_REASONS).nullable(), until: time, form: AgentForm, agent: time });
interface Asked extends z.infer<typeof Saved> {
  card: Card | null;
  problem: AppProblemCode | null;
  cancelling: boolean;
}

export class NewAgent {
  private readonly context: Context<NewAgentPart>;
  private readonly paseo: () => Pick<Paseo, "listed">;
  private readonly ask: (call: SourceCall) => Promise<HubAnswer>;
  private own: OwnSource | null = null;
  private asked: Asked | null = null;
  /** The request whose state is being followed. */
  private following: Asked | null = null;
  private stopped = false;
  private shown = "";

  constructor(context: Context<NewAgentPart>, paseo: () => Pick<Paseo, "listed">, ask: (call: SourceCall) => Promise<HubAnswer>) {
    this.context = context;
    this.paseo = paseo;
    this.ask = ask;
    try {
      const saved = Saved.parse(JSON.parse(context.saved()[SAVED] ?? "null"));
      // Sent when the core before this one ended: only the user sends it again.
      this.asked = { ...saved, state: saved.state === "sending" ? "unknown" : saved.state, card: null, problem: null, cancelling: false };
    } catch {
      // None, or of another version.
    }
  }

  source(own: OwnSource): void {
    this.own = own;
    // The hub cancels what a blocked one asked for.
    if (own.blocked && this.asked && OPEN.includes(this.asked.state)) this.set(this.asked, { state: "cancelled", problem: null });
    this.show();
    this.follow();
  }

  attach(): void {
    this.shown = "";
    this.show();
  }

  stop(): void {
    this.stopped = true;
  }

  async start(action: { do: "new_agent" } & AgentForm): Promise<void> {
    if (this.asked && OPEN.includes(this.asked.state)) throw new AppProblem("bad_command");
    const { do: _, ...form } = action;
    this.asked = { id: crypto.randomUUID(), state: "sending", reason: null, until: null, form, agent: null, card: null, problem: null, cancelling: false };
    this.set(this.asked, {});
    await this.send(this.asked, false);
  }

  async again(): Promise<void> {
    if (this.asked?.state !== "unknown") throw new AppProblem("bad_command");
    this.set(this.asked, { state: "sending", problem: null });
    await this.send(this.asked, true);
  }

  drop(): void {
    if (this.asked && this.asked.state !== "unknown" && OPEN.includes(this.asked.state)) throw new AppProblem("bad_command");
    this.forget();
  }

  async cancel(): Promise<void> {
    const mine = this.asked;
    if (!mine || (mine.state !== "waiting" && mine.state !== "unknown") || mine.cancelling) throw new AppProblem("bad_command");
    this.set(mine, { cancelling: true });
    const send = async () => readSigned(z.object({ state: z.literal("cancelled") }), await this.ask({ do: "agent_cancel", request: mine.id }));
    try {
      await send().catch(async (error) => {
        if (!isUnsure(error)) throw error;
        await pause(AGAIN);
        await send();
      });
      if (OPEN.includes(mine.state)) this.set(mine, { state: "cancelled", problem: null });
    } catch (error) {
      const code = codeOf(error);
      // The hub does not know it: it never arrived.
      if (code === "no_longer_open" && mine.state === "unknown") return this.set(mine, { state: "cancelled", problem: null });
      if (code === "too_late") await this.look(mine, 0).catch(() => {});
      throw isUnsure(error) ? new AppProblem("no_answer") : error;
    } finally {
      this.set(mine, { cancelling: false });
    }
  }

  /** `before`: it was sent already, and nobody knows whether it arrived. */
  private async send(mine: Asked, before: boolean): Promise<void> {
    const { title, provider, model, mode, server, directory, folder, labels, message } = mine.form;
    const body = { request_id: mine.id, title, provider, model, mode, server_id: server, directory, folder, labels, first_message: message };
    const send = async () => this.take(mine, await this.ask({ do: "agent_new", body }));
    let unsure = before;
    try {
      await send().catch(async (error) => {
        if (!isUnsure(error)) throw error;
        unsure = true;
        await pause(AGAIN);
        await send();
      });
    } catch (error) {
      const code = codeOf(error);
      if (isUnsure(error) || (unsure && OF_NOW.includes(code))) {
        this.set(mine, { state: "unknown", problem: code });
        throw new AppProblem("no_answer");
      }
      // Nothing was made, and the form is still with the user.
      if (this.asked === mine) this.forget();
      throw error;
    }
    this.follow();
  }

  private forget(): void {
    this.asked = null;
    this.context.save(SAVED, null);
    this.show();
  }

  private follow(): void {
    const mine = this.asked;
    if (!this.own || !mine || mine.state !== "waiting" || this.following === mine) return;
    this.following = mine;
    void this.wait(mine).finally(() => {
      if (this.following === mine) this.following = null;
    });
  }

  private async wait(mine: Asked): Promise<void> {
    // With one that was taken up again, the card is there at once.
    let wait = mine.card ? WAIT : 0;
    while (!this.stopped && this.asked === mine && mine.state === "waiting") {
      const began = Date.now();
      try {
        await this.look(mine, wait);
        if (wait > 0 && Date.now() - began < QUICK && mine.state === "waiting") await pause(PAUSE);
        wait = WAIT;
      } catch (error) {
        const code = codeOf(error);
        if (mine.state !== "waiting") return;
        if (code === "no_longer_open") return this.set(mine, { state: "failed", reason: "uncertain", problem: null });
        if (code === "source_blocked") return this.set(mine, { state: "cancelled", problem: null });
        const goesOn = isUnsure(error) || OF_NOW.includes(code);
        if (!goesOn || (mine.until !== null && Date.now() > Date.parse(mine.until) + LATE)) return this.set(mine, { state: "unknown", problem: code });
        this.set(mine, { problem: code });
        await pause(PAUSE);
      }
    }
  }

  private async look(mine: Asked, wait: number): Promise<void> {
    await this.take(mine, await this.ask({ do: "agent", request: mine.id, wait }));
  }

  private async take(mine: Asked, answer: HubAnswer): Promise<void> {
    const said = readSigned(Answer, answer);
    if (said.request_id !== mine.id) throw new AppProblem("bad_answer", "The answer is about another request.");
    const card = said.card_text == null || said.card_text === mine.card?.text ? mine.card : await this.compare(mine, said.card_text);
    // Decided in the meantime, by an answer that came sooner.
    if (!OPEN.includes(mine.state)) return;
    const reason = said.state === "failed" ? (enumOf(AGENT_REASONS).safeParse(said.reason).data ?? null) : null;
    this.set(mine, { state: said.state, reason, card, until: said.expires_at ?? mine.until, agent: said.agent_id ?? null, problem: null });
  }

  private async compare(mine: Asked, text: string): Promise<Card> {
    const { result, directory } = compareCard(text, mine.form, this.own?.id ?? "", mine.id);
    const code = result === "changed" ? null : z.string().parse(await this.context.ask({ service: "source", call: { do: "code", text } }));
    return { text, compared: { code: result, label: COMPARED[result] }, code, directory };
  }

  private set(mine: Asked, change: Partial<Asked>): void {
    Object.assign(mine, change);
    if (this.asked !== mine) return;
    const { id, state, reason, until, form, agent } = mine;
    const kept = JSON.stringify({ id, state, reason, until, form, agent });
    if (this.context.saved()[SAVED] !== kept) this.context.save(SAVED, kept);
    this.show();
  }

  private show(): void {
    if (!this.own) return;
    const a = this.asked;
    const here = a?.agent && this.paseo().listed().computer?.server === a.form.server;
    const part: NewAgentPart = {
      type: "new_agent",
      request: a && {
        id: a.id, state: { code: a.state, label: AGENT_STATES[a.state] }, reason: a.reason && { code: a.reason, label: AGENT_REASONS[a.reason] },
        problem: a.problem && trouble(a.problem), until: a.until, form: a.form, card: a.card, cancelling: a.cancelling, path: here ? pathOf("sessions", a.agent!) : null,
      },
    };
    const text = JSON.stringify(part);
    if (text === this.shown) return;
    this.shown = text;
    this.context.show(part);
  }
}

const pause = (time: number) => new Promise<void>((resolve) => setTimeout(resolve, time));
