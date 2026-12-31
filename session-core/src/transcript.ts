// One conversation as rows, built from history pages and live events. The merge rules are those of the
// Paseo daemon (server/src/server/agent/timeline-projection.ts, Apache-2.0), rewritten: a row keeps the number of its
// first event, text chunks are appended, and a tool call is one row that changes.
import type { TimelineItem } from "./paseo.ts";

export interface Entry {
  item: TimelineItem;
  turn: string | null;
  at: string;
  start: number;
  end: number;
  /** Event numbers this row was made from; events of other rows can lie in between. */
  ranges: { startSeq: number; endSeq: number }[];
  /** When its first event was. A page tells only the time of the last one, so this is known when that is the same event or was seen before. */
  began?: string | undefined;
  /** For a tool call that is over: milliseconds from its first event to the one that ended it, when both times are known. */
  took?: number | undefined;
}

export interface Page {
  epoch: string;
  /** The daemon answered with its latest page because the asked position no longer exists. */
  reset: boolean;
  start: number | null;
  end: number | null;
  older: boolean;
  newer: boolean;
  entries: Entry[];
}

export interface Changes {
  reset: boolean;
  changed: Entry[];
  removed: number[];
}

export class Transcript {
  epoch: string | null = null;
  /** Every event up to this number is in the rows. */
  end = 0;
  start: number | null = null;
  older = false;
  /** In order of `start`. */
  rows: Entry[] = [];
  private changed = new Set<number>();
  private removed = new Set<number>();
  private wasReset = false;

  load(page: Page): void {
    this.epoch = page.epoch;
    this.rows = [];
    this.changed.clear();
    this.removed.clear();
    this.wasReset = true;
    this.start = page.start;
    this.older = page.older;
    this.end = page.end ?? 0;
    for (const entry of page.entries) this.place(entry);
  }

  addNewer(page: Page): void {
    if (page.reset || page.epoch !== this.epoch) return this.load(page);
    for (const entry of page.entries) this.place(entry);
    this.end = Math.max(this.end, page.end ?? 0);
    this.start ??= page.start;
  }

  addOlder(page: Page): void {
    if (page.reset || page.epoch !== this.epoch) return this.load(page);
    // A row that is already here is the newer copy.
    for (const entry of page.entries) if (!this.rows.some((r) => r.start === entry.start)) this.place(entry);
    this.start = page.start ?? this.start;
    this.older = page.older;
  }

  /** Adds one live event. "gap": events before it are missing, or it belongs to another history. */
  addLive(epoch: string, seq: number, event: Pick<Entry, "item" | "turn" | "at">): "added" | "known" | "gap" {
    if (epoch !== this.epoch) return "gap";
    if (seq <= this.end) return "known";
    if (seq !== this.end + 1) return "gap";
    this.end = seq;
    const entry: Entry = { ...event, start: seq, end: seq, ranges: [{ startSeq: seq, endSeq: seq }] };
    const row = this.rowFor(entry);
    if (!row) this.place(entry);
    else {
      this.changed.add(row.start);
      const before = { ...row };
      row.item = merged(row.item, entry.item);
      row.at = entry.at;
      row.took = tookOf(before, row);
      row.end = seq;
      row.ranges.push(...entry.ranges);
    }
    return "added";
  }

  takeChanges(): Changes {
    const changes = {
      reset: this.wasReset,
      changed: this.rows.filter((r) => this.changed.has(r.start)),
      removed: this.wasReset ? [] : [...this.removed],
    };
    this.changed.clear();
    this.removed.clear();
    this.wasReset = false;
    return changes;
  }

  /** The row a live event continues. */
  private rowFor(entry: Entry): Entry | undefined {
    const { item } = entry;
    if (item.type === "tool_call") {
      const row = this.rows.findLast((r) => r.item.type === "tool_call" && r.item.callId === item.callId);
      return row?.turn === entry.turn ? row : undefined;
    }
    if (item.type === "plugin") {
      return this.rows.findLast((r) => r.item.type === "plugin" && r.item.pluginId === item.pluginId && r.item.id === item.id);
    }
    const last = this.rows.at(-1);
    if (!last || last.turn !== entry.turn || last.end + 1 !== entry.start) return undefined;
    if (item.type === "reasoning") return last.item.type === "reasoning" ? last : undefined;
    if (item.type !== "assistant_message" || last.item.type !== "assistant_message") return undefined;
    return item.messageId === undefined || item.messageId === last.item.messageId ? last : undefined;
  }

  /** Puts a finished row at its place, instead of every row it was made from. */
  private place(entry: Entry): void {
    const before = this.rows.find((r) => r.start === entry.start);
    entry.began = entry.start === entry.end ? entry.at : before?.began;
    entry.took = before && tookOf(before, entry);
    const covered = (r: Entry) => entry.ranges.some((range) => r.start >= range.startSeq && r.start <= range.endSeq);
    for (const row of this.rows.filter(covered)) {
      if (row.start !== entry.start) this.removed.add(row.start);
      this.changed.delete(row.start);
    }
    this.rows = this.rows.filter((r) => !covered(r));
    let index = this.rows.length;
    while (index > 0 && this.rows[index - 1]!.start > entry.start) index -= 1;
    this.rows.splice(index, 0, entry);
    this.removed.delete(entry.start);
    this.changed.add(entry.start);
  }
}

function tookOf(before: Entry, now: Entry): number | undefined {
  if (before.item.type !== "tool_call" || now.item.type !== "tool_call" || now.item.status === "running") return undefined;
  if (before.item.status !== "running") return before.took;
  const took = Date.parse(now.at) - Date.parse(before.began ?? "");
  return took >= 0 ? took : undefined;
}

function merged(old: TimelineItem, next: TimelineItem): TimelineItem {
  if (old.type === "reasoning" && next.type === "reasoning") return { ...old, text: old.text + next.text };
  if (old.type === "assistant_message" && next.type === "assistant_message") return { ...old, text: old.text + next.text };
  if (old.type === "tool_call" && next.type === "tool_call") {
    const detail = next.detail.type === "unknown" && old.detail.type !== "unknown" ? old.detail : next.detail;
    return { ...old, ...next, detail } as TimelineItem;
  }
  return next;
}
