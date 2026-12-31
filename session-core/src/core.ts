import * as z from "zod";
import { Command, CONTRACT, type Event, type Outgoing, Problem, type Result, type Row, Session, ViewOptions } from "./contract.ts";
import { Conversation, toItem } from "./conversation.ts";
import { buildView, rowOf } from "./grouping.ts";
import { Outbox } from "./outbox.ts";
import { type Dictation, type Listed, PASEO_VERSION, PaseoLink, problemOf, type ScheduleLink } from "./paseo.ts";

type Done = Omit<Extract<Result, { ok: true }>, "type" | "id" | "ok">;
type Do<N extends Command["do"]> = Extract<Command, { do: N }>;

/** Changes of the list are collected this long; a working session changes many times a second. */
const LIST_DELAY = 100;
const SAVE_LIST_DELAY = 3_000;
const WATCH_AGAIN = 5_000;

const VIEW = "view";
const LIST = "list";
const DRAFT = "draft:";

/** The core as an interface sees it: commands in, events out, as described in contract.ts. */
export class SessionCore {
  private readonly emit: (event: Event) => void;
  private started = false;
  private link: PaseoLink | null = null;
  /** The one place where the right to schedules is asked for. It stays off until the host says otherwise. */
  private asksSchedules = false;
  private stopList: () => void = () => {};
  private readonly outbox: Outbox;
  private conversation: Conversation | null = null;
  private opened: string | null = null;
  private shownRow = "";
  private readonly sessions = new Map<string, Session>();
  private readonly folders = new Map<string, string>();
  /** False until the list was read on this connection: what is shown may be old. */
  private current = false;
  private inFront = true;
  private view: ViewOptions = {};
  private readonly drafts = new Map<string, string>();
  private readonly savedKeys = new Set<string>();
  private listTimer: ReturnType<typeof setTimeout> | undefined;
  private saveTimer: ReturnType<typeof setTimeout> | undefined;
  private watchTimer: ReturnType<typeof setTimeout> | undefined;

  constructor(emit: (event: Event) => void) {
    this.emit = emit;
    this.outbox = new Outbox({
      link: () => this.link,
      session: (id) => (this.current ? this.sessions.get(id) : "unknown"),
      changed: (messages: Outgoing[]) => this.emit({ type: "outbox", messages }),
      save: (key, value) => this.save(key, value),
    });
    this.emit({ type: "ready", contract: CONTRACT, paseo: PASEO_VERSION });
  }

  /** Takes one command as it came from outside. */
  async handle(input: unknown): Promise<void> {
    const raw = input as { id?: unknown } | null | undefined;
    const id = typeof raw?.id === "string" ? raw.id : "";
    try {
      const { data: command, error } = Command.safeParse(input);
      // Only the place of the mistake: the command can hold a key.
      if (error) throw new Problem("bad_command", `Not a command of this contract: ${error.issues[0]?.path.join(".") || "do"}`);
      this.emit({ type: "result", id, ok: true, ...(await this.run(command)) });
    } catch (error) {
      const problem = problemOf(error);
      this.emit({ type: "result", id, ok: false, problem: problem.code, message: problem.message });
    }
  }

  /** A session of the last list, also one that the view leaves out. */
  session(id: string): Session | undefined {
    return this.sessions.get(id);
  }

  /** The whole list with the folders. A list from the last start has none, and no computer before the first connection. */
  listed(): { computer: PaseoLink["computer"]; current: boolean; sessions: Listed[] } {
    const sessions = [...this.sessions.values()].map((session) => ({ session, folder: this.folders.get(session.id) ?? null }));
    return { computer: this.link?.computer ?? null, current: this.current, sessions };
  }

  /** The session of the AI Hub coordinator, the one used last when there are several. */
  coordinator(): string | undefined {
    return [...this.sessions.values()].filter((s) => s.coordinator).sort((a, b) => b.activeAt.localeCompare(a.activeAt))[0]?.id;
  }

  /** Not a command: the sound goes straight through, and is kept nowhere. */
  dictate(heard: (text: string) => void): Dictation {
    return this.connected().dictate(heard);
  }

  /** Not a command. Holds from the next `connect` on, and never for one with `readOnly`. */
  askSchedules(on: boolean): void {
    this.asksSchedules = on;
  }

  scheduleRight(): PaseoLink["scheduleRight"] {
    return this.link?.scheduleRight ?? (this.asksSchedules ? "asked" : "not_asked");
  }

  scheduleLink(): ScheduleLink | null {
    return this.link;
  }

  private async run(command: Command): Promise<Done | void> {
    if (command.do === "start") return this.start(command);
    if (!this.started) throw new Problem("bad_command", "The first command is `start`.");
    switch (command.do) {
      case "connect":
        return this.connect(command);
      case "disconnect":
        return this.disconnect();
      case "forget":
        return this.forget();
      case "wake":
        this.inFront = true;
        this.link?.wake();
        return this.seeOpened();
      case "background":
        this.inFront = false;
        return;
      case "view": {
        this.view = command.view;
        const { text: _, ...saved } = command.view;
        this.save(VIEW, JSON.stringify(saved));
        return this.publishList();
      }
      case "open":
        return this.open(command.session);
      case "close":
        this.conversation?.close();
        this.conversation = this.opened = null;
        return;
      case "older":
        return this.openedOne().loadOlder();
      case "detail":
        return { text: this.openedOne().detail(command.seq) };
      case "speech":
        return { text: this.openedOne().speech(command.seq) };
      case "find":
        return { found: await this.connected().search(this.openedOne().session, command.text) };
      case "reveal":
        return { seq: await this.openedOne().reveal(command.seq) };
      case "draft":
        return this.draft(command.session, command.text);
      case "send":
        if (!command.text.trim() && !command.images?.length) throw new Problem("bad_command", "The message is empty.");
        return this.send(command);
      case "release":
      case "resend":
      case "discard":
        if (!this.outbox[command.do](command.message)) throw new Problem("not_found", `\`${command.do}\` does not apply to this message now.`);
        return;
      case "answer":
        return this.answer(command);
      case "stop":
        return this.connected().stopTurn(command.session);
      case "seen":
        return this.connected().markSeen(command.session);
    }
  }

  private start({ contract, saved = {} }: Do<"start">): void {
    if (contract !== CONTRACT) throw new Problem("wrong_contract", `This core speaks contract ${CONTRACT}.`);
    if (this.started) throw new Problem("bad_command", "The core is already started.");
    this.started = true;
    for (const [key, value] of Object.entries(saved)) {
      this.savedKeys.add(key);
      if (key.startsWith(DRAFT)) this.drafts.set(key.slice(DRAFT.length), value);
    }
    this.view = read(ViewOptions, saved[VIEW]) ?? {};
    const list = read(z.array(Session), saved[LIST]) ?? [];
    for (const session of list) this.sessions.set(session.id, session);
    this.outbox.restore(saved);
    if (list.length > 0) this.publishList();
  }

  private connect(options: Do<"connect">): void {
    // Made first: a pairing link that cannot be read leaves the present connection alone.
    const link = new PaseoLink(options, { schedules: this.asksSchedules });
    this.dropLink();
    this.link = link;
    link.onStatus((status) => {
      if (status.state !== "online" && this.current) {
        this.current = false;
        this.publishList();
      }
      this.emit({ type: "connection", status });
      // On the way back the list comes first: whether a message may go out depends on it.
      if (status.state === "online") return;
      this.conversation?.cutOff();
      this.outbox.flush();
    });
    this.watchList(link);
    link.connect();
    if (this.opened) this.open(this.opened);
  }

  private watchList(link: PaseoLink): void {
    this.stopList = link.watchSessions({
      replace: (sessions) => {
        const before = new Map(this.sessions);
        this.sessions.clear();
        this.folders.clear();
        for (const listed of sessions) this.put(listed);
        this.current = true;
        this.publishList();
        this.outbox.flush();
        if (this.opened) this.seeIfNew(before.get(this.opened));
      },
      change: (listed) => {
        const { session } = listed;
        const before = this.sessions.get(session.id);
        this.put(listed);
        this.publishListSoon();
        this.outbox.flush();
        if (session.id === this.opened) this.seeIfNew(before);
      },
      remove: (id) => {
        if (!this.sessions.delete(id)) return;
        this.folders.delete(id);
        this.publishListSoon();
        this.outbox.flush();
      },
      failed: () => {
        this.stopList();
        this.current = false;
        this.publishList();
        this.watchTimer = setTimeout(() => this.watchList(link), WATCH_AGAIN);
      },
    });
  }

  private put({ session, folder }: Listed): void {
    this.sessions.set(session.id, session);
    if (folder) this.folders.set(session.id, folder);
    else this.folders.delete(session.id);
  }

  private disconnect(): void {
    this.dropLink();
    this.publishList();
    this.emit({ type: "connection", status: { state: "off" } });
  }

  private dropLink(): void {
    clearTimeout(this.watchTimer);
    this.conversation?.cutOff();
    this.conversation?.close();
    this.conversation = null;
    this.stopList();
    this.stopList = () => {};
    const link = this.link;
    this.link = null;
    this.current = false;
    void link?.close().catch(() => {});
  }

  private forget(): void {
    this.dropLink();
    clearTimeout(this.saveTimer);
    this.saveTimer = undefined;
    this.opened = null;
    this.sessions.clear();
    this.folders.clear();
    this.drafts.clear();
    this.view = {};
    this.outbox.clear();
    for (const key of [...this.savedKeys]) this.save(key, null);
    this.publishList();
    this.emit({ type: "connection", status: { state: "off" } });
  }

  private open(session: string): void {
    const link = this.connected();
    this.conversation?.close();
    this.opened = session;
    this.conversation = new Conversation(link, session, (changes, state) => {
      this.emit({ type: "conversation", session, state, reset: changes.reset, items: changes.changed.map(toItem), removed: changes.removed });
      for (const { item } of changes.changed) {
        if (item.type === "user_message" && item.clientMessageId) this.outbox.confirmed(item.clientMessageId);
      }
    });
    this.shownRow = "";
    this.publishRow();
    this.emit({ type: "draft", session, text: this.drafts.get(session) ?? "" });
    this.seeOpened();
  }

  /** The open session has something new, and the requester is looking at it. */
  private seeOpened(): void {
    const state = this.opened ? this.sessions.get(this.opened)?.state : undefined;
    if (!this.inFront || !this.current || this.link?.readOnly || (state !== "attention" && state !== "failed")) return;
    // Not worth a message when it fails: the mark stays, and goes with the next look.
    void this.link?.markSeen(this.opened!).catch(() => {});
  }

  private seeIfNew(before: Session | undefined): void {
    if (before?.state !== this.sessions.get(this.opened!)?.state) this.seeOpened();
  }

  private draft(session: string, text: string): void {
    const had = this.drafts.has(session);
    if (text) this.drafts.set(session, text);
    else this.drafts.delete(session);
    this.save(DRAFT + session, text || null);
    if (had !== this.drafts.has(session)) this.publishListSoon();
  }

  /** The message is saved before its draft goes, so the end of the app between the two loses nothing. */
  private send({ session, text, mode = "now", images = [], message = crypto.randomUUID(), again = false }: Do<"send">): Done {
    this.outbox.add(message, session, text, mode, images, again);
    if (this.drafts.has(session)) {
      this.draft(session, "");
      this.emit({ type: "draft", session, text: "" });
    }
    return { message };
  }

  private async answer(command: Do<"answer">): Promise<void> {
    const link = this.connected();
    const request = this.sessions.get(command.session)?.requests.find((r) => r.id === command.request);
    if (!request) throw new Problem("not_found", "This request is no longer open.");
    if (request.route === "hub") throw new Problem("use_hub", "This request belongs to an AI Hub task.");
    const action = command.action ? request.actions.find((a) => a.id === command.action) : undefined;
    if (command.action && action?.allow !== command.allow) throw new Problem("bad_command", "This request has no such choice.");
    const selected = action ? { selectedActionId: action.id } : {};
    if (!command.allow) {
      return link.answer(command.session, request.id, { behavior: "deny", ...selected, ...(command.note ? { message: command.note } : {}) });
    }
    const answers = command.answers ?? {};
    const open = request.questions.find((q) => !q.optional && !answers[q.key]?.trim());
    if (open) throw new Problem("bad_command", `Not answered: ${open.text}`);
    await link.answer(command.session, request.id, {
      behavior: "allow",
      ...selected,
      ...(request.questions.length > 0 ? { updatedInput: link.answeredInput(command.session, request.id, answers) } : {}),
    });
  }

  private connected(): PaseoLink {
    if (!this.link) throw new Problem("not_connected", "No computer is connected.");
    return this.link;
  }

  private openedOne(): Conversation {
    if (!this.conversation) throw new Problem("not_found", "No conversation is open.");
    return this.conversation;
  }

  private publishListSoon(): void {
    this.listTimer ??= setTimeout(() => this.publishList(), LIST_DELAY);
  }

  private publishList(): void {
    clearTimeout(this.listTimer);
    this.listTimer = undefined;
    this.emit({ type: "sessions", view: buildView([...this.sessions.values()], this.view, new Set(this.drafts.keys())), current: this.current });
    this.publishRow();
    if (this.current) this.saveTimer ??= setTimeout(() => this.saveList(), SAVE_LIST_DELAY);
  }

  private publishRow(): void {
    if (!this.opened) return;
    const row: Row | null = rowOf([...this.sessions.values()], this.opened, new Set(this.drafts.keys()));
    const text = JSON.stringify(row);
    if (text === this.shownRow) return;
    this.shownRow = text;
    this.emit({ type: "session", session: this.opened, row });
  }

  private saveList(): void {
    this.saveTimer = undefined;
    this.save(LIST, JSON.stringify([...this.sessions.values()]));
  }

  private save(key: string, value: string | null): void {
    if (value === null && !this.savedKeys.delete(key)) return;
    if (value !== null) this.savedKeys.add(key);
    this.emit({ type: "save", key, value });
  }
}

/** Something saved by an earlier version of the app that no longer fits counts as not saved. */
function read<T>(schema: z.ZodType<T>, text: string | undefined): T | undefined {
  try {
    return schema.safeParse(JSON.parse(text ?? "null")).data;
  } catch {
    return undefined;
  }
}
