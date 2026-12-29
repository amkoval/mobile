// Speech into the message field of a session: the microphone of the host, written down by Paseo on the computer. The
// text goes back as the result of the action and nowhere else, so nothing spoken can send a message or answer a request.
import { Problem } from "../../../contract.ts";
import { AppProblem } from "../../contract.ts";
import type { Context, Done, Paseo } from "../../module.ts";
import type { Part } from "./contract.ts";

/** Then it ends as if the user had ended it: a microphone that was forgotten does not stay open. */
const LONGEST = 5 * 60_000;
/** Three seconds of nothing but zeros, in base64. A microphone that works always has some noise. */
const DEAD = (3 * 16_000 * 2 * 4) / 3;

type Shown = Extract<Part, { type: "dictation" }>;
/** Why it is over: the user wants the text, or not, or it cannot go on. */
type Why = "write" | "drop" | AppProblem;

interface Now {
  session: string;
  text: string;
  state: Shown["state"];
  stream?: ReturnType<Paseo["dictate"]>;
  /** The host was asked for the microphone. */
  opening?: Promise<unknown>;
  zeros: number;
  ended: boolean;
  end(why: Why): void;
}

export class Dictating {
  private readonly context: Context<Part>;
  private readonly paseo: Paseo;
  private readonly keep: (part: Part) => void;
  private now: Now | null = null;
  /** The microphone of the one before is closed. */
  private closed: Promise<unknown> = Promise.resolve();

  constructor(context: Context<Part>, paseo: Paseo, keep: (part: Part) => void) {
    this.context = context;
    this.paseo = paseo;
    this.keep = keep;
  }

  async run(session: string): Promise<Done> {
    if (this.now) throw new AppProblem("bad_command", "A dictation is running.");
    let ends!: (why: Why) => void;
    const over = new Promise<Why>((resolve) => (ends = resolve));
    let drops!: () => void;
    const dropped = new Promise<null>((resolve) => (drops = () => resolve(null)));
    const now: Now = {
      session, text: "", state: "starting", zeros: 0, ended: false,
      end: (why) => {
        now.ended = true;
        ends(why);
        if (why === "drop") drops();
      },
    };
    this.now = now;
    this.show(now);
    let limit: ReturnType<typeof setTimeout> | undefined;
    try {
      // Before Paseo hears of it, which loads its speech model at once.
      await Promise.race([this.allowed(), over]);
      if (now.ended) return { text: "" };
      const stream = (now.stream = this.paseo.dictate((text) => {
        now.text = text;
        this.show(now);
      }));
      stream.failed.catch((error) => now.end(reason(error, "no_dictation")));
      const opened = this.open(now, stream);
      limit = setTimeout(() => now.end("write"), LONGEST);
      const why = (await Promise.race([over, opened])) ?? (await over);
      const listened = now.state === "listening";
      this.close(now);
      if (why === "drop" || !listened) {
        if (why instanceof AppProblem) throw why;
        return { text: "" };
      }
      this.show(now, "writing");
      return { text: why === "write" ? await this.finish(now, stream, dropped) : this.rest(now, why) };
    } catch (error) {
      throw reason(error, "no_dictation");
    } finally {
      clearTimeout(limit);
      now.ended = true;
      now.stream?.cancel();
      this.now = null;
      this.show(now, "off");
    }
  }

  add(sound: string): void {
    const now = this.now;
    if (!now?.opening) return;
    now.stream?.add(sound);
    if (now.zeros < 0) return;
    now.zeros = /^A*=*$/.test(sound) ? now.zeros + sound.length : -1;
    if (now.zeros >= DEAD) now.end(new AppProblem("no_sound"));
  }

  write(): void {
    this.now?.end("write");
  }

  drop(): void {
    this.now?.end("drop");
  }

  /** Only a host that knows of too little memory stops it. One that cannot tell does not. */
  private async allowed(): Promise<void> {
    try {
      await this.context.ask({ service: "dictation" });
    } catch (error) {
      if (error instanceof AppProblem && error.code === "low_memory") throw error;
    }
  }

  /** Paseo first: nobody should speak into a microphone that leads nowhere. Gives the problem, if there is one. */
  private async open(now: Now, stream: NonNullable<Now["stream"]>): Promise<Why | undefined> {
    try {
      await stream.ready;
    } catch (error) {
      return reason(error, "no_dictation");
    }
    await this.closed;
    if (now.ended) return;
    try {
      now.opening = this.context.ask({ service: "microphone", open: true });
      await now.opening;
    } catch (error) {
      return reason(error, "no_microphone");
    }
    if (!now.ended) this.show(now, "listening");
    return;
  }

  /** After the opening, however long that takes, so that it cannot stay open. */
  private close({ opening }: Now): void {
    if (opening) this.closed = opening.then(() => this.context.ask({ service: "microphone", open: false })).catch(() => {});
  }

  private async finish(now: Now, stream: NonNullable<Now["stream"]>, dropped: Promise<null>): Promise<string> {
    // The host gives the last piece before it says that the microphone is closed.
    if ((await Promise.race([this.closed.then(() => true), dropped])) === null) return "";
    let text: string | null;
    try {
      text = await Promise.race([stream.finish(), dropped]);
    } catch (error) {
      return this.rest(now, reason(error, "no_dictation"));
    }
    if (text === null) return "";
    if (!text.trim()) throw new AppProblem("no_words");
    return text.trim();
  }

  /** What was understood before something went wrong. */
  private rest(now: Now, problem: AppProblem): string {
    if (!now.text.trim()) throw problem;
    this.context.failed(problem);
    return now.text.trim();
  }

  private show(now: Now, state = now.state): void {
    now.state = state;
    this.keep({ type: "dictation", session: now.session, state, text: state === "off" ? "" : now.text });
  }
}

const OWN: ReadonlySet<string> = new Set(["no_microphone", "no_sound", "no_dictation", "no_words", "low_memory", "not_connected"]);

/** A lost connection says so itself. Everything else is about what was `missing`. */
function reason(error: unknown, missing: "no_dictation" | "no_microphone"): AppProblem {
  if (error instanceof AppProblem && OWN.has(error.code)) return error;
  if (error instanceof Problem && error.code === "not_connected") return new AppProblem("not_connected", error.message);
  return new AppProblem(missing, error instanceof AppProblem || error instanceof Problem ? error.message : missing);
}