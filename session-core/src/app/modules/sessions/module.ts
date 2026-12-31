// Paseo sessions: the session core behind the shell. The path says which conversation is open.
import type { Event, Item, PermissionRequest, ProblemCode, Result, Session } from "../../../contract.ts";
import { CONTRACT, ProblemCode as Codes } from "../../../contract.ts";
import { AppProblem, trouble } from "../../contract.ts";
import { type Context, defineModule, type Done, type Module, type Place } from "../../module.ts";
import { Agents } from "./agents.ts";
import { isAgentAction } from "./agents-contract.ts";
import { Action, LABELS, Part, Told } from "./contract.ts";
import { Dictating } from "./dictation.ts";
import { SCHEDULE_ROUTES, Schedules } from "./schedules.ts";
import { isScheduleAction } from "./schedules-contract.ts";
import { Sources } from "./sources.ts";
import { isSourceAction } from "./sources-contract.ts";

type Talk = Extract<Event, { type: "conversation" }>;

export const sessions = defineModule({
  id: "sessions",
  title: "Sessions",
  icon: "chat",
  order: 30,
  platforms: ["android", "windows"],
  // `sessions/coordinator` is the session of the AI Hub coordinator, whichever it is now.
  routes: ["sessions", "sessions/coordinator", ...SCHEDULE_ROUTES, "sessions/:session"],
  services: ["paseo", "save", "link", "review", "microphone", "dictation", "hub", "source"],
  permissions: ["microphone"],
  // Not a change of a folder, which may have been made, nor `persistent` and `run_now`, which start something.
  repeat: ["view", "draft", "send", "agents", "filter", "fold", "folder_new", "move", "label", "keep", "schedules_filter", "schedules_reload", "pause", "resume", "sources_read", "source_drop", "new_agent_choices"],
  action: Action,
  part: Part,
  told: Told,
  create: (context) => new Sessions(context),
});

class Sessions implements Module<Action, Told> {
  private readonly context: Context<Part>;
  private readonly core;
  private readonly results = new Map<string, (result: Result) => void>();
  private ids = 0;
  /** The last state of each part, for a new window. */
  private readonly parts = new Map<string, Part>();
  private talk: Talk | null = null;
  private readonly items = new Map<number, Item>();
  /** What the path names, and what the core has open. */
  private wanted: string | null = null;
  private opened: string | null = null;
  private inFront = false;
  private readonly dictating: Dictating;
  private readonly agents: Agents;
  private readonly schedules: Schedules;
  private readonly sources: Sources;

  constructor(context: Context<Part>) {
    this.context = context;
    this.core = context.paseo((event) => this.take(event));
    this.dictating = new Dictating(context, this.core, (part) => this.keep(part));
    this.agents = new Agents(context, () => this.core);
    this.schedules = new Schedules(context, () => this.core, { mayChange: () => this.agents.mayChange(), reads: () => this.agents.reads });
    this.sources = new Sources(context, () => this.core, () => this.agents.mayChange());
    const problems = Object.fromEntries(Codes.options.map((code) => [code, trouble(code).label])) as Record<ProblemCode, string>;
    this.keep({ type: "labels", ...LABELS, problems });
    // Without a saved computer nothing else would say it. With one, `connect` comes before a window sees this.
    this.keep({ type: "connection", status: { state: "off" } });
    void this.run({ do: "start", contract: CONTRACT, saved: context.saved() }).catch(context.failed);
  }

  show(place: Place): void {
    const { route, params } = place;
    if (!this.inFront) void this.run({ do: "wake" }).catch(this.context.failed);
    this.inFront = true;
    this.agents.front(true);
    this.schedules.place(place);
    this.wanted = route === "sessions/coordinator" ? COORDINATOR : (params.session ?? null);
    this.follow();
  }

  hide(): void {
    this.inFront = false;
    this.agents.front(false);
    this.schedules.place(null);
    void this.run({ do: "background" }).catch(this.context.failed);
  }

  stop(): void {
    this.dictating.drop();
    this.agents.off();
    this.schedules.stop();
    this.sources.stop();
    void this.run({ do: "disconnect" }).catch(() => {});
  }

  attach(): void {
    this.agents.off();
    for (const part of this.parts.values()) this.context.show(part);
    if (this.talk) this.context.show({ ...this.talk, reset: true, items: [...this.items.values()], removed: [] });
    this.schedules.attach();
    this.sources.attach();
  }

  async act(action: Action, again: boolean): Promise<Done | void> {
    if (isAgentAction(action)) return this.agents.act(action);
    if (isScheduleAction(action)) return this.schedules.act(action);
    if (isSourceAction(action)) return this.sources.act(action);
    // The computer refuses too, but a message would wait here, and go out with a later connection that may write.
    if (WRITES.has(action.do)) this.agents.mayChange();
    switch (action.do) {
      case "reply": {
        const request = this.request(action.session, action.request);
        if (request.route === "hub") throw new AppProblem("use_hub");
        if (request.kind !== "question" || request.questions.length === 0) throw new AppProblem("bad_command", "Only a question takes a reply.");
        return this.run({ do: "answer", session: action.session, request: action.request, allow: true, answers: action.answers });
      }
      case "deny": {
        const request = this.request(action.session, action.request);
        if (request.route === "hub") {
          const { hubTask } = this.core.session(action.session)!;
          if (!hubTask || request.kind === "question") throw new AppProblem("use_hub");
          if (action.note) throw new AppProblem("no_reason");
          return this.agents.refuse(hubTask, request.id);
        }
        return this.run({ do: "answer", session: action.session, request: action.request, allow: false, ...(action.note ? { note: action.note } : {}) });
      }
      case "review": {
        const request = this.request(action.session, action.request);
        const { title, hubTask } = this.core.session(action.session)!;
        if (request.route === "hub" && !hubTask) throw new AppProblem("use_hub");
        await this.context.ask({ service: "review", about: request.route === "hub" ? { where: "inbox", id: hubTask!, requestId: request.id } : { where: "session", session: action.session, title, request } });
        return;
      }
      case "link":
        if (!/^(https?:\/\/|mailto:)/i.test(action.url)) throw new AppProblem("bad_command", "Not a link that can be opened.");
        await this.context.ask({ service: "link", url: action.url });
        return;
      case "draft": {
        // Kept for a new window; the present one has it. Before the wait, in which the message can be sent.
        const draft = this.parts.get("draft") as Extract<Part, { type: "draft" }> | undefined;
        if (draft?.session === action.session) this.parts.set("draft", { ...draft, text: action.text });
        return this.run(action);
      }
      case "dictate":
        return this.dictating.run(action.session);
      case "dictated":
        return this.dictating.write();
      case "undictate":
        return this.dictating.drop();
      case "send":
        return this.run({ ...action, ...(again ? { again } : {}) });
      default:
        return this.run(action);
    }
  }

  async tell(command: Told): Promise<void> {
    if (command.do === "sound") return this.dictating.add(command.audio);
    if (command.do === "silent") return this.dictating.write();
    if (command.do === "read_only") {
      this.agents.readOnly("host", command.on);
      return this.schedules.rights();
    }
    if (command.do === "source") return this.sources.tell(command);
    if (command.do === "refuse") return this.agents.refuse(command.task, command.request, command.check);
    if (command.do === "connect") this.agents.readOnly("computer", command.readOnly === true);
    if (command.do === "answer") this.agents.mayChange();
    if (command.do === "forget") this.opened = null;
    // Before it: the lists are read again during the connect.
    if (command.do === "connect" || command.do === "forget") this.schedules.forget();
    await this.run(command);
    if (command.do === "forget") this.agents.forget();
    this.schedules.computer();
    this.follow();
  }

  /** Opens what the path names, as soon as that is possible. */
  private follow(): void {
    const next = this.wanted === COORDINATOR ? (this.core.coordinator() ?? null) : this.wanted;
    if (next === this.opened) return;
    const before = this.opened;
    this.opened = next;
    if (before) {
      this.talk = null;
      this.items.clear();
      for (const part of ["session", "draft"]) this.parts.delete(part);
    }
    if (!next) return void this.run({ do: "close" }).catch(this.context.failed);
    this.run({ do: "open", session: next }).catch((error) => {
      if (this.opened === next) this.opened = null;
      // Without a computer the part `connection` says why; `connect` brings it here again.
      if (error.code !== "not_connected") this.context.failed(error);
    });
  }

  private request(session: string, id: string): PermissionRequest {
    const found: Session | undefined = this.core.session(session);
    const request = found?.requests.find((r) => r.id === id);
    if (!request) throw new AppProblem("not_found", "This request is no longer open.");
    return request;
  }

  private async run(command: { do: string } & Record<string, unknown>): Promise<Done | void> {
    const id = `m${++this.ids}`;
    const result = new Promise<Result>((resolve) => this.results.set(id, resolve));
    void this.core.handle({ ...command, id });
    const { type: _, id: __, ...answer } = await result;
    if (!answer.ok) throw new AppProblem(answer.problem, answer.message);
    const { ok: ___, ...done } = answer;
    return done;
  }

  private keep(part: Part): void {
    this.parts.set(part.type, part);
    this.context.show(part);
  }

  private take(event: Event): void {
    switch (event.type) {
      case "ready":
        return;
      case "result":
        this.results.get(event.id)?.(event);
        this.results.delete(event.id);
        return;
      case "save":
        return this.context.save(event.key, event.value);
      case "conversation":
        if (event.session !== this.opened) return;
        if (event.reset) this.items.clear();
        for (const item of event.items) this.items.set(item.seq, item);
        for (const seq of event.removed) this.items.delete(seq);
        this.talk = event;
        return this.context.show(event);
      case "sessions":
        this.keep(event);
        this.agents.sessions();
        this.schedules.sessions();
        if (this.wanted === COORDINATOR && !this.opened) this.follow();
        return;
      case "connection":
        this.keep(event);
        this.agents.connection(event.status.state === "online");
        this.sources.computer(event.status.state);
        return this.schedules.computer();
      default:
        return this.keep(event);
    }
  }
}

const COORDINATOR = "\0coordinator";
const WRITES = new Set<string>(["reply", "deny", "send", "release", "resend", "stop"]);
