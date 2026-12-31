// The only file that touches Paseo. It uses the client library of the Paseo project (Apache-2.0) unchanged;
// an update of Paseo is a new version number in package.json and, at most, changes here.
import { DaemonAuthenticationError, DaemonClient, DaemonConnectionError } from "@getpaseo/client/internal/daemon-client";
import { deriveAgentStateBucket } from "@getpaseo/protocol/agent-state-bucket";
import { parseConnectionOfferFromUrl } from "@getpaseo/protocol/connection-offer";
import { buildRelayWebSocketUrl } from "@getpaseo/protocol/daemon-endpoints";
import type { AgentSnapshotPayload, ProjectPlacementPayload } from "@getpaseo/protocol/messages";
import own from "../package.json" with { type: "json" };
import { type ConnectionStatus, type ConnectOptions, type Image, type PermissionRequest, Problem, type Question, type Session } from "./contract.ts";
import { readLabels } from "./labels.ts";
import type { Entry, Page } from "./transcript.ts";

type TimelinePage = Awaited<ReturnType<DaemonClient["fetchAgentTimeline"]>>;
export type TimelineItem = TimelinePage["entries"][number]["item"];
type ScheduleReply = Awaited<ReturnType<DaemonClient["scheduleInspect"]>>;
export type PaseoScheduleRuns = NonNullable<ScheduleReply["schedule"]>;
export type PaseoSchedule = Omit<PaseoScheduleRuns, "runs">;
type RawPermission = AgentSnapshotPayload["pendingPermissions"][number];
export type PermissionAnswer = Parameters<DaemonClient["respondToPermission"]>[2];

export type Unsubscribe = () => void;

/** A session, and what the session contract does not say of it. */
export interface Listed {
  session: Session;
  /** Id of its folder at the hub, as its label says: the folder can be gone. */
  folder: string | null;
}

export const PASEO_VERSION = own.dependencies["@getpaseo/client"];

/** Everything this module is allowed to do. The daemon refuses the rest, whatever the credential could do. */
const READ = ["daemon.read", "workspace.read"] as const;
const PERMISSIONS = [...READ, "workspace.write"] as const;
/** The only right with which Paseo gives its schedules, also only to read them. It allows more than this module does. */
const SCHEDULES = "automation.manage";
const PAGE = 200;
/** One channel of 16-bit numbers, the lower byte first. Every piece has to name it as the start did. */
const SOUND = "audio/pcm;rate=16000;bits=16";

/** Speech that Paseo writes down on the computer. It is over with `finish`, `cancel` or when `failed` is rejected. */
export interface Dictation {
  /** Paseo listens. Rejected when it cannot. */
  ready: Promise<void>;
  /** Never resolved. */
  failed: Promise<never>;
  /** A piece of sound, base64: 16 kHz, 16 bit, one channel. Dropped once it is over. */
  add(sound: string): void;
  /** The whole text; empty when nothing was said. */
  finish(): Promise<string>;
  cancel(): void;
}

/** Why a call about schedules failed. */
export class ScheduleRefusal extends Error {
  readonly code: "not_allowed" | "already_running" | "schedule_finished" | "not_found" | "no_answer" | "failed";
  constructor(code: ScheduleRefusal["code"], message: string) {
    super(message);
    this.code = code;
  }
}

/** All there is for schedules: none is made, changed or deleted from here. */
export type ScheduleLink = Pick<PaseoLink, "online" | "schedules" | "schedule" | "pauseSchedule" | "resumeSchedule" | "runSchedule">;

export class PaseoLink {
  readonly readOnly: boolean;
  private readonly asksSchedules: boolean;
  private readonly client: DaemonClient;
  private readonly statusListeners = new Set<(status: ConnectionStatus) => void>();
  private refused: ConnectionStatus["problem"];
  /** Ends the dictation that runs: Paseo drops one whose connection is lost. */
  private cutDictation: () => void = () => {};
  /** The questions as the provider sent them; an answer returns them with the answers added. */
  private readonly questions = new Map<string, RawPermission[]>();

  /** `schedules`: ask for the right to them. Never together with `readOnly`. */
  constructor(options: ConnectOptions, { schedules = false } = {}) {
    const target = targetOf(options);
    this.readOnly = options.readOnly === true;
    this.asksSchedules = schedules && !this.readOnly;
    this.client = new DaemonClient({
      ...target,
      clientId: options.clientId,
      clientType: options.clientType ?? "mobile",
      ...(options.password ? { password: options.password } : {}),
      sessionPermissions: [...(this.readOnly ? READ : PERMISSIONS), ...(this.asksSchedules ? [SCHEDULES] as const : [])],
      reconnect: { enabled: true, baseDelayMs: 1_000, maxDelayMs: 30_000 },
      suppressSendErrors: true,
      // The library logs addresses and message bodies; nothing of that belongs in an app log.
      logger: { debug() {}, info() {}, warn() {}, error() {} },
    });
    this.client.subscribeConnectionStatus(() => {
      const status = this.status();
      if (status.state !== "online") this.cutDictation();
      for (const listener of this.statusListeners) listener(status);
    });
  }

  connect(): void {
    this.refused = undefined;
    // The outcome comes as a status; a failed first attempt is retried like a lost connection.
    void this.client.connect().catch(() => {});
  }

  close(): Promise<void> {
    this.cutDictation();
    this.statusListeners.clear();
    return this.client.close();
  }

  /** Call when the app comes to the front: a connection that died in the background is found at once. */
  wake(): void {
    // The same password would be refused again.
    if (!this.client.authFailureReason) this.client.ensureConnected({ verify: true });
  }

  get online(): boolean {
    return this.client.isConnected;
  }

  /** The id and the name of the computer; null before the first connection. */
  get computer(): { server: string; name: string | null } | null {
    const info = this.client.getLastServerInfoMessage();
    return info ? { server: info.serverId, name: info.hostname ?? null } : null;
  }

  /** Whether the daemon recognises a message it already has, so that sending it again cannot repeat it. */
  get resendIsSafe(): boolean {
    return this.client.getLastServerInfoMessage()?.features?.agentRequestReceipts === true;
  }

  onStatus(listener: (status: ConnectionStatus) => void): Unsubscribe {
    this.statusListeners.add(listener);
    return () => this.statusListeners.delete(listener);
  }

  status(): ConnectionStatus {
    return { ...this.connection(), ...(this.readOnly ? { readOnly: true as const } : {}) };
  }

  private connection(): ConnectionStatus {
    const state = this.client.getConnectionState();
    if (state.status === "connected") {
      this.refused = undefined;
      const info = this.client.getLastServerInfoMessage();
      return { state: "online", host: { name: info?.hostname ?? null, version: info?.version ?? null } };
    }
    if (state.status === "disconnected") this.refused = this.refusal();
    // It stays "refused" during the next attempt, so that the text does not flicker.
    if (this.refused) return { state: "refused", problem: this.refused };
    if (state.status === "connecting") return { state: "connecting" };
    if (state.status === "disconnected") {
      return { state: "offline", problem: "not_connected", ...(state.nextRetryAt ? { retryAt: state.nextRetryAt } : {}) };
    }
    return { state: "off" };
  }

  private refusal(): ConnectionStatus["problem"] {
    const auth = this.client.authFailureReason;
    if (auth) return auth === "password_required" ? "password_required" : "wrong_password";
    const text = this.client.lastError ?? "";
    if (text.includes("only legacy endpoint security")) return "insecure";
    if (text.includes("Incompatible protocol")) return "incompatible";
    return undefined;
  }

  /**
   * Keeps the list of open sessions current. `replace` comes first and again after each reconnect.
   * After `failed` nothing more comes: watch again.
   */
  watchSessions(handler: {
    replace(sessions: Listed[]): void;
    change(session: Listed): void;
    remove(id: string): void;
    failed(problem: Problem): void;
  }): Unsubscribe {
    const projects = new Map<string, ProjectPlacementPayload | null>();
    let run = 0;
    let released = false;
    let touched = new Set<string>();
    const convert = (agent: AgentSnapshotPayload, project: ProjectPlacementPayload | null) => {
      const questions = agent.pendingPermissions.filter((p) => p.kind === "question");
      if (questions.length > 0) this.questions.set(agent.id, questions);
      else this.questions.delete(agent.id);
      return toSession(agent, project);
    };
    const subscription = this.client.observeAgents({ scope: "active", page: { limit: PAGE } });
    subscription.subscribe({
      snapshot: (first) => {
        const current = ++run;
        touched = new Set();
        projects.clear();
        this.questions.clear();
        const read = (entries: typeof first.entries) =>
          entries.flatMap(({ agent, project }) => {
            if (touched.has(agent.id)) return [];
            projects.set(agent.id, project);
            return isListed(agent) ? [convert(agent, project)] : [];
          });
        handler.replace(read(first.entries));
        void (async () => {
          let cursor = first.pageInfo.hasMore ? first.pageInfo.nextCursor : null;
          while (cursor) {
            const page = await this.client.fetchAgents({ scope: "active", page: { limit: PAGE, cursor } });
            if (released || current !== run) return;
            for (const listed of read(page.entries)) handler.change(listed);
            cursor = page.pageInfo.hasMore ? page.pageInfo.nextCursor : null;
          }
        })().catch((error: unknown) => {
          if (!released && current === run && this.online) handler.failed(problemOf(error));
        });
      },
      update: (message) => {
        if (message.type !== "agent_update") return;
        const { payload } = message;
        if (payload.kind === "remove") {
          touched.add(payload.agentId);
          projects.delete(payload.agentId);
          return handler.remove(payload.agentId);
        }
        const { agent } = payload;
        touched.add(agent.id);
        if (payload.project !== undefined) projects.set(agent.id, payload.project);
        if (isListed(agent)) handler.change(convert(agent, projects.get(agent.id) ?? null));
        else handler.remove(agent.id);
      },
      error: (error) => {
        if (!released) handler.failed(problemOf(error));
      },
    });
    return () => {
      released = true;
      void subscription.release().catch(() => {});
    };
  }

  /** Live events of one session. `lost`: events may be missing, read on from the last known one. */
  watchTimeline(
    id: string,
    handler: {
      event(epoch: string, seq: number, event: Pick<Entry, "item" | "turn" | "at">): void;
      lost(): void;
      rewritten(): void;
      failed(problem: Problem): void;
    },
  ): { ready: Promise<void>; stop: Unsubscribe } {
    const subscription = this.client.subscribeAgentTimeline(id, (message) => {
      if (message.type === "agent.timeline.subscription_restored") return handler.lost();
      if (message.type === "agent.timeline.replacement") return handler.rewritten();
      if (message.type === "agent.timeline.error") return handler.failed(problemOf(new Error(message.payload.error)));
      const { event, seq, epoch, timestamp } = message.payload;
      if (event.type !== "timeline" || seq === undefined || epoch === undefined) return;
      handler.event(epoch, seq, { item: event.item, turn: event.turnId ?? null, at: timestamp });
    });
    return { ready: subscription.ready.catch(rethrow), stop: () => void subscription.release().catch(() => {}) };
  }

  async readTimeline(id: string, from: { direction: "tail" | "before" | "after"; epoch?: string; seq?: number }): Promise<Page> {
    const page = await this.client
      .fetchAgentTimeline(id, {
        direction: from.direction,
        ...(from.epoch !== undefined ? { cursor: { epoch: from.epoch, seq: from.seq ?? 0 } } : {}),
        limit: from.direction === "after" ? PAGE : 60,
        projection: "projected",
        wholeTurns: from.direction !== "after",
      })
      .catch(rethrow);
    return {
      epoch: page.epoch,
      reset: page.reset,
      start: page.startCursor?.seq ?? null,
      end: page.endCursor?.seq ?? null,
      older: page.hasOlder,
      newer: page.hasNewer,
      entries: page.entries.map((entry) => ({
        item: entry.item,
        turn: entry.turnId ?? null,
        at: entry.timestamp,
        start: entry.seqStart,
        end: entry.seqEnd,
        ranges: entry.sourceSeqRanges,
      })),
    };
  }

  /** Messages with these words, the oldest first, also those not loaded. */
  async search(id: string, text: string): Promise<{ places: { seq: number; by: "me" | "agent" }[]; more: boolean }> {
    const places: { seq: number; by: "me" | "agent" }[] = [];
    let cursor: number | null = 0;
    for (let page = 0; page < 5 && cursor !== null; page += 1) {
      const found: Awaited<ReturnType<DaemonClient["searchAgentTimeline"]>> = await this.client
        .searchAgentTimeline({ agentId: id, query: text, ...(cursor ? { cursor } : {}) })
        .catch(rethrow);
      places.push(...found.locations.map(({ seq, role }) => ({ seq, by: role === "user" ? ("me" as const) : ("agent" as const) })));
      cursor = found.nextCursor;
    }
    return { places, more: cursor !== null };
  }

  async send(id: string, text: string, options: { messageId: string; mode: "steer" | "interrupt"; images: Image[] }): Promise<void> {
    // The mode is always named: without one, Paseo stops the running turn for a message of a person.
    await this.client
      .sendAgentMessage(id, text, {
        messageId: options.messageId,
        activeTurnBehavior: options.mode,
        ...(options.images.length > 0 ? { images: options.images } : {}),
      })
      .catch(rethrow);
  }

  async answer(id: string, request: string, answer: PermissionAnswer): Promise<void> {
    await this.client.respondToPermissionAndWait(id, request, answer).catch(rethrow);
  }

  /** What a question gets back: its own input with the answers, chosen labels joined with ", ". */
  answeredInput(id: string, request: string, answers: Record<string, string>): Record<string, unknown> {
    return { ...this.questions.get(id)?.find((q) => q.id === request)?.input, answers };
  }

  async stopTurn(id: string): Promise<void> {
    await this.client.cancelAgent(id).catch(rethrow);
  }

  /** Starts one; `heard` gets the text so far, now and then. */
  dictate(heard: (text: string) => void): Dictation {
    if (!this.online) throw new Problem("not_connected", "The computer cannot be reached.");
    // The daemon would not even answer.
    if (this.readOnly) throw new Problem("refused", "This connection may only read.");
    const id = crypto.randomUUID();
    let pieces = 0;
    let over = false;
    let reject!: (problem: Problem) => void;
    const failed = new Promise<never>((_, no) => (reject = no));
    failed.catch(() => {});
    const end = () => {
      over = true;
      listener();
      this.cutDictation = () => {};
    };
    const fail = (problem: Problem) => {
      end();
      reject(problem);
    };
    const listener = this.client.subscribeRawMessages((message) => {
      if (message.type === "dictation_stream_partial" && message.payload.dictationId === id) heard(message.payload.text);
      if (message.type === "dictation_stream_error" && message.payload.dictationId === id) fail(new Problem("refused", problemOf(new Error(message.payload.error)).message));
    });
    this.cutDictation = () => fail(new Problem("not_connected", "The computer cannot be reached."));
    // Not the function of the library for it, which leaves a failure to nobody.
    const say = (message: Parameters<DaemonClient["sendSessionMessageStrict"]>[0]) => {
      try {
        void Promise.resolve(this.client["sendSessionMessageStrict"](message)).catch(() => {});
      } catch {
        // Without a connection it is over anyway.
      }
    };
    const ready = Promise.race([this.client.startDictationStream(id, SOUND).catch(rethrow), failed]);
    ready.catch(() => {});
    const cancel = () => {
      if (over) return;
      end();
      say({ type: "dictation_stream_cancel", dictationId: id });
    };
    return {
      ready,
      failed,
      cancel,
      add: (sound) => {
        if (!over) say({ type: "dictation_stream_chunk", dictationId: id, seq: pieces++, audio: sound, format: SOUND });
      },
      finish: async () => {
        // Paseo takes one without any sound for a mistake.
        if (pieces === 0) {
          cancel();
          return "";
        }
        const last = pieces - 1;
        try {
          return (await Promise.race([this.client.finishDictationStream(id, last).catch(rethrow), failed])).text;
        } finally {
          if (!over) end();
        }
      },
    };
  }

  get scheduleRight(): "not_asked" | "not_given" | "asked" {
    if (!this.asksSchedules) return "not_asked";
    const given = this.client.getLastServerInfoMessage()?.permissions;
    return given && !given.includes(SCHEDULES) ? "not_given" : "asked";
  }

  async schedules(): Promise<PaseoSchedule[]> {
    const { schedules, error } = await this.askSchedules(() => this.client.scheduleList());
    if (error) throw refusalOf(error);
    return schedules;
  }

  /** One with its runs. */
  async schedule(id: string): Promise<PaseoScheduleRuns> {
    const { schedule, error } = await this.askSchedules(() => this.client.scheduleInspect({ id }));
    if (error || !schedule) throw refusalOf(error ?? "Schedule not found");
    return schedule;
  }

  async pauseSchedule(id: string): Promise<void> {
    const { error } = await this.askSchedules(() => this.client.schedulePause({ id }));
    if (error) throw refusalOf(error);
  }

  async resumeSchedule(id: string): Promise<void> {
    const { error } = await this.askSchedules(() => this.client.scheduleResume({ id }));
    if (error) throw refusalOf(error);
  }

  /** Answered when the run is over; `no_answer` after a minute, while it goes on. */
  async runSchedule(id: string): Promise<void> {
    const { error } = await this.askSchedules(() => this.client.scheduleRunOnce({ id }));
    if (error) throw refusalOf(error);
  }

  private async askSchedules<T>(call: () => Promise<T>): Promise<T> {
    if (!this.asksSchedules) throw new ScheduleRefusal("not_allowed", "This connection did not ask for the right to schedules.");
    return call().catch((error: unknown) => {
      throw refusalOf(error);
    });
  }

  async markSeen(id: string): Promise<void> {
    await this.client.clearAgentAttention(id).catch(rethrow);
  }
}

function refusalOf(error: unknown): ScheduleRefusal {
  if ((error as { code?: unknown } | null)?.code === "access_denied") return new ScheduleRefusal("not_allowed", "The computer does not give the right to schedules.");
  const { code, message } = problemOf(typeof error === "string" ? new Error(error) : error);
  if (code === "not_connected") return new ScheduleRefusal("no_answer", message);
  const found = /already running/i.test(message) ? "already_running" : /already completed/i.test(message) ? "schedule_finished" : code === "not_found" ? code : "failed";
  return new ScheduleRefusal(found, message);
}

function targetOf(options: ConnectOptions) {
  if (options.offer) {
    let offer: ReturnType<typeof parseConnectionOfferFromUrl>;
    try {
      offer = parseConnectionOfferFromUrl(options.offer);
    } catch {
      offer = null;
    }
    if (!offer) throw new Problem("bad_pairing", "This is not a Paseo pairing link.");
    return {
      url: buildRelayWebSocketUrl({
        endpoint: offer.relay.endpoint,
        useTls: offer.relay.useTls ?? true,
        serverId: offer.serverId,
        role: "client",
      }),
      // Never the older encryption, which a relay could replay.
      e2ee: { enabled: true, daemonPublicKeyB64: offer.daemonPublicKeyB64, minimumMode: "protected" as const },
    };
  }
  if (!options.url || !/^wss?:\/\//.test(options.url)) throw new Problem("bad_pairing", "A pairing link or an address is needed.");
  return { url: options.url };
}

function isListed(agent: AgentSnapshotPayload): boolean {
  return !agent.archivedAt && agent.internal !== true;
}

function toSession(agent: AgentSnapshotPayload, project: ProjectPlacementPayload | null): Listed {
  const own = readLabels(agent.labels);
  const state = deriveAgentStateBucket({
    status: agent.status,
    pendingPermissionCount: agent.pendingPermissions.length,
    requiresAttention: agent.requiresAttention ?? false,
    attentionReason: agent.attentionReason,
    backgroundWork: agent.backgroundWork,
  });
  const waiting = state === "needs_input" || own.blocked;
  const busy = agent.status === "running" || agent.status === "initializing";
  const session: Session = {
    id: agent.id,
    title: agent.title?.trim() || project?.workspaceName || agent.cwd.split(/[\\/]/).filter(Boolean).at(-1) || agent.provider,
    provider: agent.provider,
    model: agent.model,
    state,
    busy,
    modes: busy ? ["now", "interrupt", "after"] : ["now"],
    waiting,
    waitingSince: waiting ? (agent.attentionTimestamp ?? agent.updatedAt) : null,
    labels: own.labels,
    project: project ? { key: project.projectKey, name: project.projectName } : null,
    workspace: agent.workspaceId
      ? { id: agent.workspaceId, name: project?.workspaceName || project?.projectName || agent.cwd }
      : null,
    parent: own.parent,
    hubTask: own.hubTask,
    coordinator: own.coordinator,
    internal: own.internal || agent.background === true,
    requests: agent.pendingPermissions.map((raw) => toRequest(raw, own.hubTask ? "hub" : "here")),
    error: agent.lastError ?? null,
    createdAt: agent.createdAt,
    activeAt: agent.updatedAt,
  };
  return { session, folder: own.folder };
}

function toRequest(raw: RawPermission, route: PermissionRequest["route"]): PermissionRequest {
  const questions = raw.kind === "question" ? readQuestions(raw.input) : [];
  const detail = raw.detail && raw.detail.type !== "unknown" ? raw.detail : raw.input;
  const body = [raw.description, questions.length > 0 || !detail ? undefined : plainDetail(detail)];
  return {
    id: raw.id,
    kind: raw.kind,
    title: raw.title || raw.name,
    body: body.filter(Boolean).join("\n\n"),
    actions: (raw.actions ?? []).map((a) => ({ id: a.id, label: a.label, allow: a.behavior === "allow", danger: a.variant === "danger" })),
    questions,
    route,
  };
}

function readQuestions(input: Record<string, unknown> | undefined): Question[] {
  if (!Array.isArray(input?.questions)) return [];
  return (input.questions as Record<string, unknown>[]).flatMap((q) => {
    if (typeof q?.question !== "string" || typeof q.header !== "string" || !Array.isArray(q.options)) return [];
    const options = (q.options as Record<string, unknown>[]).flatMap((o) =>
      typeof o?.label === "string" ? [{ label: o.label, ...(typeof o.description === "string" ? { description: o.description } : {}) }] : [],
    );
    return [
      {
        key: q.header,
        text: q.question,
        options,
        multiple: q.multiSelect === true,
        freeText: options.length === 0 || q.allowOther === true || q.isOther === true,
        optional: q.allowEmpty === true,
      },
    ];
  });
}

/** Every field of a tool call as text, one per line; new kinds of details need no change here. */
export function plainDetail(detail: unknown): string {
  if (typeof detail !== "object" || detail === null) return String(detail ?? "");
  return Object.entries(detail)
    .filter(([key, value]) => key !== "type" && key !== "icon" && value !== undefined && value !== null && value !== "")
    .map(([key, value]) => `${key}: ${typeof value === "string" ? value : JSON.stringify(value, null, 2)}`)
    .join("\n");
}

function rethrow(error: unknown): never {
  throw problemOf(error);
}

export function problemOf(error: unknown): Problem {
  if (error instanceof Problem) return error;
  if (error instanceof DaemonAuthenticationError) {
    return new Problem(error.reason === "password_required" ? "password_required" : "wrong_password", error.message);
  }
  const text = error instanceof Error ? error.message : String(error);
  if (error instanceof DaemonConnectionError || /transport not connected|timed out|timeout|client (is )?closed|subscription released/i.test(text)) {
    return new Problem("not_connected", "The computer cannot be reached.");
  }
  const clean = text.replace(/wss?:\/\/\S+/g, "the computer").slice(0, 500);
  return new Problem(/not found|unknown agent/i.test(text) ? "not_found" : "refused", clean);
}
