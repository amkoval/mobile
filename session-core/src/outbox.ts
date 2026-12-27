import { type Image, Outgoing, type SendMode, type Session } from "./contract.ts";
import { type PaseoLink, problemOf } from "./paseo.ts";

type Link = Pick<PaseoLink, "send" | "resendIsSafe">;
interface Entry extends Omit<Outgoing, "can"> {
  files: Image[];
  /** Send although a request is open. Paseo then drops the request. */
  overRequest: boolean;
  attempts: number;
  /** The daemon does not know what became of this id and will always refuse it. */
  spent: boolean;
}

export interface OutboxHost {
  link(): Link | null;
  /** The state of a session, or "unknown" while the computer is away or its list is not read yet. */
  session(id: string): Session | "unknown" | undefined;
  changed(messages: Outgoing[]): void;
  save(key: string, value: string | null): void;
}

/** A message that could not go out for this long may no longer fit the situation: the requester decides. */
const STALE_MS = 10 * 60_000;
const RETRY_MS = 5_000;
const ATTEMPTS = 5;

const MESSAGE = "message:";
const FILES = "files:";

/**
 * Messages on their way, in order per session. A message is never dropped, and never sent twice without a word:
 * each one is saved before it goes out, and a repeated one keeps its id, by which the daemon knows it.
 */
export class Outbox {
  private entries: Entry[] = [];
  private readonly host: OutboxHost;
  private timer: ReturnType<typeof setTimeout> | undefined;

  constructor(host: OutboxHost) {
    this.host = host;
  }

  /** Takes back what was saved before the app ended. */
  restore(saved: Readonly<Record<string, string>>): void {
    for (const [key, value] of Object.entries(saved)) {
      if (!key.startsWith(MESSAGE)) continue;
      try {
        const { attempts, spent, ...raw } = JSON.parse(value) as Entry;
        const entry = Outgoing.omit({ can: true }).parse(raw);
        const files = JSON.parse(saved[FILES + entry.id] ?? "[]") as Image[];
        const state = entry.state === "held" || entry.state === "sending" ? "waiting" : entry.state;
        // What was allowed for one open request is not allowed for the next one.
        this.entries.push({ ...entry, state, files, overRequest: false, attempts, spent });
      } catch {
        this.host.save(key, null);
      }
    }
    this.entries.sort((a, b) => a.at.localeCompare(b.at));
    if (this.entries.length > 0) this.publish();
  }

  /** `again`: an earlier core may have sent it already, so it counts as tried once. */
  add(id: string, session: string, text: string, mode: SendMode, files: Image[], again = false): void {
    if (this.entries.some((e) => e.id === id)) return;
    if (files.length > 0) this.host.save(FILES + id, JSON.stringify(files));
    const at = new Date().toISOString();
    const entry: Entry = { id, session, text, mode, images: files.length, state: "waiting", at, files, overRequest: false, attempts: again ? 1 : 0, spent: false };
    this.entries.push(entry);
    this.set(entry, "waiting");
    this.flush();
  }

  release(id: string): boolean {
    const entry = this.entries.find((e) => e.id === id && e.state === "held");
    if (!entry) return false;
    entry.overRequest = entry.reason === "request";
    if (entry.mode === "after") entry.mode = "now";
    this.restart(entry);
    return true;
  }

  resend(id: string): boolean {
    const entry = this.entries.find((e) => e.id === id && (e.state === "failed" || e.state === "unknown"));
    if (!entry) return false;
    if (entry.spent) {
      this.forget(entry);
      entry.id = crypto.randomUUID();
      entry.spent = false;
      if (entry.files.length > 0) this.host.save(FILES + entry.id, JSON.stringify(entry.files));
    }
    entry.attempts = 0;
    this.restart(entry);
    return true;
  }

  discard(id: string): boolean {
    if (!this.entries.some((e) => e.id === id && e.state !== "sending")) return false;
    this.confirmed(id);
    this.flush();
    return true;
  }

  /** The conversation shows the message, so it arrived, whatever the answer to the request says. */
  confirmed(id: string): void {
    const entry = this.entries.find((e) => e.id === id);
    if (!entry) return;
    this.entries = this.entries.filter((e) => e !== entry);
    this.forget(entry);
    this.publish();
  }

  clear(): void {
    clearTimeout(this.timer);
    for (const entry of this.entries) this.forget(entry);
    this.entries = [];
    this.publish();
  }

  /** Call when the connection or a session changed. */
  flush(): void {
    const seen = new Set<string>();
    for (const entry of [...this.entries]) {
      // Only the first of a session moves; a failed one does not hold up the rest.
      if (entry.state === "failed" || entry.state === "unknown" || seen.has(entry.session)) continue;
      seen.add(entry.session);
      if (entry.state === "sending") continue;
      if (entry.state === "waiting" && Date.now() - Date.parse(entry.at) > STALE_MS) {
        this.giveUp(entry, "It could not be sent for 10 minutes.");
        continue;
      }
      const session = this.host.session(entry.session);
      const link = this.host.link();
      if (session === "unknown" || !link) {
        if (entry.state === "held") this.restart(entry);
      } else if (session === undefined) this.giveUp(entry, "This session is no longer open.");
      else if (session.requests.length > 0 && !entry.overRequest) this.hold(entry, "request");
      else if (entry.mode === "after" && session.busy) this.hold(entry, "turn");
      else if (entry.attempts > 0 && !link.resendIsSafe) this.set(entry, "unknown");
      else void this.send(link, entry);
    }
  }

  private async send(link: Link, entry: Entry): Promise<void> {
    entry.attempts += 1;
    this.set(entry, "sending");
    try {
      // The mode stays the same on a retry: the daemon compares the whole message with the first one.
      await link.send(entry.session, entry.text, {
        messageId: entry.id,
        mode: entry.mode === "interrupt" ? "interrupt" : "steer",
        images: entry.files,
      });
      this.confirmed(entry.id);
    } catch (error) {
      if (!this.entries.includes(entry)) return this.flush();
      const problem = problemOf(error);
      if (/agent_request_(outcome_unknown|key_conflict)/.test(problem.message)) {
        entry.spent = true;
        this.set(entry, "unknown");
      } else if (problem.code !== "not_connected") {
        entry.attempts = 0;
        this.set(entry, "failed", problem.message);
      } else if (entry.attempts >= ATTEMPTS) this.set(entry, "unknown");
      else {
        this.set(entry, "waiting");
        clearTimeout(this.timer);
        this.timer = setTimeout(() => this.flush(), RETRY_MS);
        return;
      }
    }
    this.flush();
  }

  private giveUp(entry: Entry, problem: string): void {
    this.set(entry, entry.attempts > 0 ? "unknown" : "failed", problem);
  }

  private hold(entry: Entry, reason: "turn" | "request"): void {
    if (entry.state === "held" && entry.reason === reason) return;
    entry.reason = reason;
    this.set(entry, "held");
  }

  private restart(entry: Entry): void {
    entry.at = new Date().toISOString();
    this.set(entry, "waiting");
    this.flush();
  }

  private set(entry: Entry, state: Outgoing["state"], problem?: string): void {
    entry.state = state;
    if (state !== "held") delete entry.reason;
    if (problem) entry.problem = problem;
    else delete entry.problem;
    const { files: _, ...saved } = entry;
    this.host.save(MESSAGE + entry.id, JSON.stringify(saved));
    this.publish();
  }

  private forget(entry: Entry): void {
    this.host.save(MESSAGE + entry.id, null);
    if (entry.files.length > 0) this.host.save(FILES + entry.id, null);
  }

  private publish(): void {
    this.host.changed(this.entries.map(({ files: _, overRequest: __, attempts: ___, spent: ____, ...entry }) => ({ ...entry, can: CAN[entry.state] })));
  }
}

const CAN: Record<Outgoing["state"], Outgoing["can"]> = {
  waiting: ["discard"],
  held: ["release", "discard"],
  sending: [],
  failed: ["resend", "discard"],
  unknown: ["resend", "discard"],
};
