import { type ConversationState, type Item, Problem } from "./contract.ts";
import { type PaseoLink, plainDetail, problemOf, type TimelineItem } from "./paseo.ts";
import { toBlocks, toSpeech } from "./text.ts";
import { type Changes, type Entry, Transcript } from "./transcript.ts";

type Link = Pick<PaseoLink, "watchTimeline" | "readTimeline">;
type Live = { epoch: string; seq: number; event: Pick<Entry, "item" | "turn" | "at"> };

const RETRY_MIN = 1_000;
const RETRY_MAX = 30_000;
const HELD_MAX = 2_000;
/** Live text comes in many small pieces; they are shown together this often. */
const LIVE_DELAY = 80;

/** One open conversation: history, live events, and the way back after a gap or a lost connection. */
export class Conversation {
  readonly session: string;
  private readonly link: Link;
  private readonly onChange: (changes: Changes, state: ConversationState) => void;
  private readonly transcript = new Transcript();
  private stopWatching: () => void = () => {};
  private state: ConversationState = { sync: "loading", older: false };
  private held: Live[] = [];
  private want: "load" | "newer" | null = "load";
  private working = false;
  private closed = false;
  private failures = 0;
  private retry: ReturnType<typeof setTimeout> | undefined;
  private soon: ReturnType<typeof setTimeout> | undefined;

  constructor(link: Link, session: string, onChange: (changes: Changes, state: ConversationState) => void) {
    this.link = link;
    this.session = session;
    this.onChange = onChange;
    this.watch();
  }

  close(): void {
    this.closed = true;
    clearTimeout(this.retry);
    clearTimeout(this.soon);
    this.stopWatching();
  }

  /** The connection is gone. When it is back, the watch says so and the rest is read. */
  cutOff(): void {
    if (this.state.sync === "live") this.setState("behind", "not_connected");
  }

  /** Reads the page before the oldest row. */
  async loadOlder(): Promise<void> {
    if (await this.readOlder()) this.publish();
  }

  /** Reads back until the event is loaded, and returns the number of its row. */
  async reveal(seq: number): Promise<number> {
    let read = false;
    try {
      while ((this.transcript.start ?? 0) > seq && (await this.readOlder())) read = true;
    } finally {
      if (read && !this.closed) this.publish();
    }
    const row = this.transcript.rows.find((r) => r.ranges.some((range) => range.startSeq <= seq && seq <= range.endSeq));
    if (!row) throw new Problem("not_found", "This place is not in the conversation.");
    return row.start;
  }

  private async readOlder(): Promise<boolean> {
    const { epoch, start, older } = this.transcript;
    if (!older || epoch === null || start === null) return false;
    const page = await this.link.readTimeline(this.session, { direction: "before", epoch, seq: start });
    if (this.closed || this.transcript.epoch !== epoch) return false;
    this.transcript.addOlder(page);
    return this.transcript.start !== start;
  }

  speech(seq: number): string {
    const row = this.transcript.rows.find((r) => r.start === seq);
    if (!row) throw new Problem("not_found", "This item is not loaded.");
    const { text, blocks } = toItem(row);
    return blocks ? toSpeech(blocks) : text;
  }

  /** The whole input and output of a tool call. */
  detail(seq: number): string {
    const item = this.transcript.rows.find((r) => r.start === seq)?.item;
    if (item?.type !== "tool_call") throw new Problem("not_found", "This step is not loaded.");
    return [plainDetail(item.detail), item.error ? `error: ${typeof item.error === "string" ? item.error : JSON.stringify(item.error)}` : ""]
      .filter(Boolean)
      .join("\n");
  }

  private watch(): void {
    // Watching starts before the first read, so nothing falls between the two.
    const watched = this.link.watchTimeline(this.session, {
      event: (epoch, seq, event) => this.live({ epoch, seq, event }),
      lost: () => this.sync("newer"),
      rewritten: () => {
        this.held = [];
        this.sync("load");
      },
      failed: (problem) => this.rewatch(problem),
    });
    this.stopWatching = watched.stop;
    watched.ready.then(
      () => this.sync(this.transcript.epoch === null ? "load" : "newer"),
      () => {},
    );
  }

  private rewatch(problem: Problem): void {
    if (this.closed) return;
    this.stopWatching();
    if (problem.code === "not_found") return this.setState("gone", problem.code);
    this.setState(this.transcript.epoch === null ? "loading" : "behind", problem.code);
    this.later(() => this.watch());
  }

  private live(live: Live): void {
    if (this.closed) return;
    if (!this.working && this.want === null) {
      const result = this.transcript.addLive(live.epoch, live.seq, live.event);
      if (result !== "gap") {
        if (result === "added") this.soon ??= setTimeout(() => this.publish(), LIVE_DELAY);
        return;
      }
    }
    if (this.held.length < HELD_MAX) this.held.push(live);
    if (!this.working && this.want === null) this.sync("newer");
  }

  private sync(want: "load" | "newer"): void {
    if (this.closed) return;
    clearTimeout(this.retry);
    this.want = want === "load" || this.want === "load" || this.transcript.epoch === null ? "load" : "newer";
    if (!this.working) void this.work();
  }

  private async work(): Promise<void> {
    this.working = true;
    try {
      while (this.want !== null) {
        const want = this.want;
        this.want = null;
        try {
          if (want === "load") await this.load();
          else await this.readNewer();
          if (this.closed) return;
          this.addHeld();
          this.failures = 0;
        } catch (error) {
          if (this.closed) return;
          this.want = this.want === "load" ? "load" : want;
          const problem = problemOf(error);
          if (problem.code === "not_found") {
            this.want = null;
            this.stopWatching();
            this.setState("gone", problem.code);
            return;
          }
          this.setState(this.transcript.epoch === null ? "loading" : "behind", problem.code);
          this.later(() => this.sync(want));
          return;
        }
      }
      this.state = { sync: "live", older: this.transcript.older };
      this.publish();
    } finally {
      this.working = false;
    }
  }

  private async load(): Promise<void> {
    const page = await this.link.readTimeline(this.session, { direction: "tail" });
    if (!this.closed) this.transcript.load(page);
  }

  private async readNewer(): Promise<void> {
    for (;;) {
      const { epoch, end } = this.transcript;
      const page = await this.link.readTimeline(this.session, { direction: "after", epoch: epoch!, seq: end });
      if (this.closed) return;
      this.transcript.addNewer(page);
      if (!page.newer || page.reset) return;
      if (this.transcript.end <= end) throw new Error("the history does not continue");
    }
  }

  /** Adds what arrived during the read. An event of another history belongs to one already replaced. */
  private addHeld(): void {
    const held = this.held.filter((l) => l.epoch === this.transcript.epoch);
    this.held = [];
    for (const [index, live] of held.entries()) {
      if (this.transcript.addLive(live.epoch, live.seq, live.event) !== "gap") continue;
      this.held = held.slice(index);
      throw new Error("events are still missing");
    }
  }

  private later(action: () => void): void {
    clearTimeout(this.retry);
    const delay = Math.min(RETRY_MIN * 2 ** this.failures++, RETRY_MAX);
    this.retry = setTimeout(action, delay);
  }

  private setState(sync: ConversationState["sync"], problem?: Problem["code"]): void {
    this.state = { sync, older: this.transcript.older, ...(problem ? { problem } : {}) };
    this.publish();
  }

  private publish(): void {
    clearTimeout(this.soon);
    this.soon = undefined;
    this.state = { ...this.state, older: this.transcript.older };
    this.onChange(this.transcript.takeChanges(), this.state);
  }
}

export function toItem(entry: Entry): Item {
  const base = { seq: entry.start, at: entry.at, turn: entry.turn };
  const item: TimelineItem = entry.item;
  switch (item.type) {
    case "user_message":
      return { ...base, kind: "me", text: item.text };
    case "assistant_message":
      return { ...base, kind: "agent", text: item.text, blocks: toBlocks(item.text) };
    case "reasoning":
      return { ...base, kind: "thinking", text: item.text };
    case "tool_call": {
      if (item.agentMessage) {
        const { text, sender } = item.agentMessage;
        return { ...base, kind: "message", text, blocks: toBlocks(text), ...(sender.title ? { from: sender.title } : {}) };
      }
      const ms = item.status === "running" ? undefined : (ownDuration(item.detail) ?? entry.took);
      return { ...base, kind: "tool", text: firstLine(item.detail), tool: { name: item.name, status: item.status, ...(ms === undefined ? {} : { ms }) } };
    }
    case "todo":
      return { ...base, kind: "todo", text: "", todo: item.items.map((t) => ({ text: t.text, done: t.completed })) };
    case "error":
      return { ...base, kind: "error", text: item.message };
    case "notification":
      return { ...base, kind: item.level === "error" ? "error" : "notice", text: item.message };
    case "compaction":
      return { ...base, kind: "compaction", text: "" };
    default:
      return { ...base, kind: "other", text: "" };
  }
}

/** Some tools say themselves how long they took. */
function ownDuration(detail: object): number | undefined {
  const { durationMs, durationSeconds } = detail as { durationMs?: unknown; durationSeconds?: unknown };
  const ms = typeof durationMs === "number" ? durationMs : typeof durationSeconds === "number" ? durationSeconds * 1000 : -1;
  return ms >= 0 ? Math.round(ms) : undefined;
}

/** What a tool call is about, in one line; the rest comes with `detail`. */
function firstLine(detail: object): string {
  const fields = detail as Record<string, unknown>;
  const names = ["description", "command", "filePath", "query", "url", "label", "text"];
  const text = names.map((name) => fields[name]).find((value) => typeof value === "string" && value.trim());
  const line = String(text ?? "").trim().split("\n")[0] ?? "";
  return line.length > 200 ? `${line.slice(0, 199)}…` : line;
}
