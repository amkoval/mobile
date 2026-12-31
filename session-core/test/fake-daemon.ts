// A daemon for the tests: Paseo's wire messages over a real socket, with invented sessions and no agent behind it.
import type { AddressInfo } from "node:net";
import { exportPublicKey, generateKeyPair, createDaemonChannel, openDaemonSecureChannel } from "@getpaseo/relay/e2ee";
import { type WebSocket, WebSocketServer } from "ws";

type Json = Record<string, any>;
interface Event {
  item: Json;
  turnId?: string;
  timestamp: string;
}
interface Peer {
  socket: WebSocket;
  send(message: Json): void;
  /** Subscription id of the list, and of each watched timeline. */
  list?: string;
  /** Of the one subscription to the changes of the providers. */
  events?: string;
  timelines: Map<string, string>;
  /** What `hello` asked for. Not set: everything. */
  permissions?: string[];
}
export interface Options {
  password?: string;
  /** Reached as through the relay, with Paseo's real encryption. "old": only the unprotected kind. */
  encrypted?: "protected" | "old";
  receipts?: boolean;
  /** A message that arrives is shown in the conversation, as Paseo does. */
  echo?: boolean;
  /** What it understands of any speech. Not set: it cannot take dictation. */
  dictation?: string;
  /** Sessions per page of the list. */
  page?: number;
}

const WRITES = ["send_agent_message_request", "agent_permission_response", "cancel_agent_request", "clear_agent_attention"];
const NO_DICTATION = "Dictation is unavailable: speech-to-text service is not ready.";
const AT = "2026-01-01T10:00:00.000Z";
const project = (name: string) => ({
  projectKey: name,
  projectName: name,
  workspaceName: name,
  checkout: { cwd: `/work/${name}`, isGit: false, currentBranch: null, remoteUrl: null, worktreeRoot: null, isPaseoOwnedWorktree: false, mainRepoRoot: null },
});

export class FakeDaemon {
  readonly agents = new Map<string, Json>();
  readonly timelines = new Map<string, { epoch: string; events: Event[] }>();
  /** Every request that came in, in order. */
  readonly requests: Json[] = [];
  /** Texts that reached a session, once per delivery. */
  readonly delivered: { agentId: string; text: string; mode: string }[] = [];
  readonly receipts = new Map<string, "pending" | "completed">();
  connections = 0;
  /** What an agent can run on; `provide` changes it. */
  providers: Json[] = [];
  /** Cuts the connection after taking the next message, before saying so. */
  cutAfterSend = false;
  /** Called before a history page is answered. */
  beforePage: ((request: Json) => void) | null = null;
  url = "";
  /** The time of what is said next. */
  now = AT;
  offer = "";
  private readonly peers = new Set<Peer>();
  private readonly options: Options;
  private readonly keys = generateKeyPair();
  private server: WebSocketServer | undefined;
  private port = 0;
  private ids = 0;

  constructor(options: Options = {}) {
    this.options = options;
  }

  async start(): Promise<this> {
    const server = new WebSocketServer({ host: "127.0.0.1", port: this.port });
    this.server = server;
    await new Promise((resolve, reject) => server.once("listening", resolve).once("error", reject));
    this.port = (server.address() as AddressInfo).port;
    server.on("connection", (socket) => void this.accept(socket));
    this.url = `ws://127.0.0.1:${this.port}/ws`;
    const offer = { v: 2, serverId: "srv_test", daemonPublicKeyB64: exportPublicKey(this.keys.publicKey), relay: { endpoint: `127.0.0.1:${this.port}`, useTls: false } };
    this.offer = `https://app.paseo.sh/#offer=${Buffer.from(JSON.stringify(offer)).toString("base64url")}`;
    return this;
  }

  /** Ends all connections; without `stay`, nobody can connect until `start`. */
  async stop(stay = false): Promise<void> {
    for (const { socket } of this.peers) socket.terminate();
    this.peers.clear();
    if (stay || !this.server) return;
    const server = this.server;
    this.server = undefined;
    for (const socket of server.clients) socket.terminate();
    await new Promise((resolve) => server.close(resolve));
  }

  agent(id: string, change: Json = {}): Json {
    const old = this.agents.get(id);
    const agent = {
      id,
      provider: "claude",
      cwd: "/work/hub",
      workspaceId: "w-hub",
      model: null,
      createdAt: AT,
      updatedAt: AT,
      lastUserMessageAt: null,
      status: "idle",
      capabilities: {
        supportsStreaming: true,
        supportsSessionPersistence: true,
        supportsDynamicModes: true,
        supportsMcpServers: true,
        supportsReasoningStream: true,
        supportsToolInvocations: true,
      },
      currentModeId: null,
      availableModes: [],
      pendingPermissions: [],
      persistence: null,
      title: id,
      labels: {},
      ...old,
      ...change,
    };
    this.agents.set(id, agent);
    for (const peer of this.peers) {
      if (peer.list) peer.send({ type: "agent_update", payload: { subscriptionId: peer.list, kind: "upsert", agent, project: this.projectOf(agent) } });
    }
    return agent;
  }

  /** `cwd`: for somebody who asked for that directory. */
  provide(providers: Json[], cwd?: string): void {
    if (cwd === undefined) this.providers = providers;
    for (const peer of this.peers) {
      if (peer.events) peer.send({ type: "providers_snapshot_update", payload: { subscriptionId: peer.events, entries: providers, generatedAt: AT, ...(cwd === undefined ? {} : { cwd }) } });
    }
  }

  remove(id: string): void {
    this.agents.delete(id);
    for (const peer of this.peers) if (peer.list) peer.send({ type: "agent_update", payload: { subscriptionId: peer.list, kind: "remove", agentId: id } });
  }

  /** Adds an event to a history. `quiet`: the watchers do not hear of it, as when a message was lost. */
  say(id: string, item: Json, turnId = "t1", quiet = false): number {
    const timeline = this.timeline(id);
    const event = { item, turnId, timestamp: this.now };
    timeline.events.push(event);
    const seq = timeline.events.length;
    if (quiet) return seq;
    for (const peer of this.peers) {
      const subscriptionId = peer.timelines.get(id);
      if (!subscriptionId) continue;
      peer.send({
        type: "agent_stream",
        payload: { subscriptionId, agentId: id, event: { type: "timeline", provider: "claude", item, turnId }, timestamp: this.now, seq, epoch: timeline.epoch },
      });
    }
    return seq;
  }

  /** The history was written anew, as after a rewind. */
  rewrite(id: string, epoch: string, items: Json[]): void {
    this.timelines.set(id, { epoch, events: items.map((item) => ({ item, turnId: "t1", timestamp: AT })) });
    for (const peer of this.peers) {
      const subscriptionId = peer.timelines.get(id);
      if (subscriptionId) peer.send({ type: "agent.timeline.replacement", payload: { subscriptionId, agentId: id, epoch } });
    }
  }

  asked(type: string): Json[] {
    return this.requests.filter((r) => r.type === type);
  }

  private timeline(id: string) {
    const timeline = this.timelines.get(id) ?? { epoch: "e1", events: [] };
    this.timelines.set(id, timeline);
    return timeline;
  }

  private projectOf(agent: Json): Json {
    return project(String(agent.workspaceId ?? "hub").replace(/^w-/, ""));
  }

  private async accept(socket: WebSocket): Promise<void> {
    this.connections += 1;
    if (!this.options.encrypted) {
      const peer: Peer = { socket, timelines: new Map(), send: (m) => socket.send(JSON.stringify({ type: "session", message: m })) };
      socket.on("message", (data) => this.receive(peer, JSON.parse(String(data)), (m) => socket.send(JSON.stringify(m))));
      return;
    }
    const early: string[] = [];
    let channel: { send(text: string): unknown } | undefined;
    const post = (message: Json) => {
      if (channel) void channel.send(JSON.stringify(message));
      else early.push(JSON.stringify(message));
    };
    const peer: Peer = { socket, timelines: new Map(), send: (message) => post({ type: "session", message }) };
    const wire: any = { send: (data: string | ArrayBuffer) => socket.send(data), close: (code?: number, reason?: string) => socket.close(code, reason) };
    socket.on("message", (data: Buffer, isBinary) => {
      const bytes = data.buffer.slice(data.byteOffset, data.byteOffset + data.byteLength);
      wire.onmessage?.({ data: isBinary ? bytes : data.toString(), isBinary });
    });
    socket.on("close", (code, reason) => wire.onclose?.(code, reason.toString()));
    const events: any = { onmessage: (data: unknown) => this.receive(peer, JSON.parse(String(data)), post) };
    try {
      channel =
        this.options.encrypted === "old"
          ? await createDaemonChannel(wire, this.keys, events)
          : ((await openDaemonSecureChannel(wire, { daemonKeyPair: this.keys, minimumMode: "protected", events } as any)) as any);
      for (const text of early.splice(0)) void channel!.send(text);
    } catch {
      socket.close();
    }
  }

  private receive(peer: Peer, message: Json, post: (message: Json) => void): void {
    if (message.type === "ping") return post({ type: "pong" });
    if (message.type === "hello") {
      const given = message.auth?.password;
      if (this.options.password !== undefined && given !== this.options.password) {
        post({ type: "hello.rejected", reason: given === undefined ? "password_required" : "incorrect_password", accepts: ["password"] });
        return peer.socket.close(4401);
      }
      this.peers.add(peer);
      peer.permissions = message.sessionPermissions;
      peer.socket.on("close", () => this.peers.delete(peer));
      return peer.send({
        type: "status",
        payload: {
          status: "server_info",
          serverId: "srv_test",
          hostname: "test-pc",
          version: "0.18.1",
          features: { ownedSubscriptions: true, agentRequestReceipts: this.options.receipts !== false, wholeTurnTimeline: true },
        },
      });
    }
    if (message.type === "session") {
      this.requests.push(message.message);
      this.answer(peer, message.message);
    }
  }

  private answer(peer: Peer, r: Json): void {
    const reply = (type: string, payload: Json) => peer.send({ type, payload: { requestId: r.requestId, ...payload } });
    // As the real one: it does not say that it is not allowed.
    if (r.type.startsWith("dictation_") && peer.permissions && !peer.permissions.includes("workspace.write")) return;
    if (WRITES.includes(r.type) && peer.permissions && !peer.permissions.includes("workspace.write")) {
      return reply("rpc_error", { requestType: r.type, error: `Session is not authorized for ${r.type}`, code: "access_denied" });
    }
    switch (r.type) {
      case "ping":
        return reply("pong", { clientSentAt: r.clientSentAt, serverReceivedAt: Date.now(), serverSentAt: Date.now() });
      case "fetch_agents_request": {
        if (r.subscribe) peer.list = `list-${++this.ids}`;
        const all = [...this.agents.values()];
        const start = Number(r.page?.cursor ?? 0);
        const end = start + (this.options.page ?? r.page?.limit ?? 200);
        const more = end < all.length;
        return reply("fetch_agents_response", {
          ...(r.subscribe ? { subscriptionId: peer.list } : {}),
          entries: all.slice(start, end).map((agent) => ({ agent, project: this.projectOf(agent) })),
          pageInfo: { nextCursor: more ? String(end) : null, prevCursor: null, hasMore: more },
        });
      }
      case "agent.timeline.set_subscription.request": {
        const subscriptionId = `timeline-${++this.ids}`;
        for (const id of r.agentIds) peer.timelines.set(id, subscriptionId);
        return reply("agent.timeline.set_subscription.response", { subscriptionId, agentIds: r.agentIds });
      }
      case "subscription.release.request": {
        for (const [id, own] of peer.timelines) if (own === r.subscriptionId) peer.timelines.delete(id);
        if (peer.list === r.subscriptionId) delete peer.list;
        if (peer.events === r.subscriptionId) delete peer.events;
        return reply("subscription.release.response", { subscriptionId: r.subscriptionId });
      }
      case "session.events.set_subscription.request":
        peer.events = `events-${++this.ids}`;
        return reply("session.events.set_subscription.response", { subscriptionId: peer.events });
      case "get_providers_snapshot_request":
        if (peer.permissions && !peer.permissions.includes("daemon.read")) return reply("rpc_error", { requestType: r.type, error: `Session is not authorized for ${r.type}`, code: "access_denied" });
        return reply("get_providers_snapshot_response", { entries: this.providers, generatedAt: AT });
      case "fetch_agent_timeline_request":
        this.beforePage?.(r);
        return reply("fetch_agent_timeline_response", this.pageOf(r));
      case "agent.timeline.search.request": {
        const { epoch, events } = this.timeline(r.agentId);
        const locations = rowsOf(events)
          .filter(({ item }) => /^(user|assistant)_message$/.test(item.type) && item.text.toLowerCase().includes(r.query.toLowerCase()))
          .map((row) => ({ seq: row.seqEnd, role: row.item.type === "user_message" ? "user" : "assistant" }));
        return reply("agent.timeline.search.response", { agentId: r.agentId, epoch, locations, nextCursor: null, error: null });
      }
      case "send_agent_message_request": {
        const key = `${r.agentId}:${r.messageId}`;
        const known = this.receipts.get(key);
        if (known === "pending") return reply("send_agent_message_response", { agentId: r.agentId, accepted: false, error: "agent_request_outcome_unknown" });
        if (!known) this.delivered.push({ agentId: r.agentId, text: r.text, mode: r.activeTurnBehavior });
        if (!known && this.options.echo) this.say(r.agentId, me(r.text, r.messageId));
        if (this.options.receipts !== false) this.receipts.set(key, "completed");
        if (this.cutAfterSend) {
          this.cutAfterSend = false;
          return peer.socket.terminate();
        }
        return reply("send_agent_message_response", { agentId: r.agentId, accepted: true, error: null });
      }
      case "agent_permission_response": {
        const agent = this.agents.get(r.agentId)!;
        this.agent(r.agentId, { pendingPermissions: agent.pendingPermissions.filter((p: Json) => p.id !== r.requestId) });
        return peer.send({ type: "agent_permission_resolved", payload: { agentId: r.agentId, requestId: r.requestId, resolution: r.response } });
      }
      case "cancel_agent_request":
        return reply("cancel_agent_response", { agentId: r.agentId, agent: null, error: null });
      case "clear_agent_attention":
        this.agent(r.agentId, { requiresAttention: false });
        return reply("clear_agent_attention_response", { agentId: r.agentId, agents: [] });
      case "dictation_stream_start":
      case "dictation_stream_chunk":
      case "dictation_stream_finish": {
        const tell = (type: string, payload: Json) => peer.send({ type, payload: { dictationId: r.dictationId, ...payload } });
        const text = this.options.dictation;
        if (text === undefined) return tell("dictation_stream_error", { error: NO_DICTATION, retryable: true });
        if (r.type === "dictation_stream_start") return tell("dictation_stream_ack", { ackSeq: -1 });
        if (r.type === "dictation_stream_chunk") {
          tell("dictation_stream_ack", { ackSeq: r.seq });
          return tell("dictation_stream_partial", { text: text.slice(0, 5 * (r.seq + 1)) });
        }
        tell("dictation_stream_finish_accepted", { timeoutMs: 5_000 });
        return tell("dictation_stream_final", { text });
      }
      case "dictation_stream_cancel":
        return;
      default:
        return reply("rpc_error", { requestType: r.type, error: `the test daemon does not know ${r.type}` });
    }
  }

  private pageOf(r: Json): Json {
    const { epoch, events } = this.timeline(r.agentId);
    const all = rowsOf(events);
    const reset = r.cursor !== undefined && r.cursor.epoch !== epoch;
    const direction = reset ? "tail" : r.direction;
    const at = r.cursor?.seq ?? 0;
    let rows = all;
    let end = events.length;
    if (direction === "after") {
      const fresh = all.filter((row) => row.seqEnd > at);
      rows = fresh.slice(0, r.limit);
      const next = fresh.slice(r.limit).flatMap((row) => row.sourceSeqRanges.map((s) => s.startSeq)).filter((seq) => seq > at);
      if (next.length > 0) end = Math.min(...next) - 1;
    } else rows = all.filter((row) => direction === "tail" || row.seqStart < at).slice(-r.limit);
    const first = rows[0]?.seqStart ?? null;
    return {
      agentId: r.agentId,
      agent: null,
      direction: r.direction,
      projection: "projected",
      epoch,
      reset,
      staleCursor: reset,
      gap: false,
      window: { minSeq: 1, maxSeq: events.length, nextSeq: events.length + 1 },
      startCursor: first === null ? null : { epoch, seq: first },
      endCursor: first === null ? null : { epoch, seq: end },
      hasOlder: first !== null && all[0]!.seqStart < first,
      hasNewer: end < events.length,
      entries: rows,
      error: null,
    };
  }
}

/** The daemon's rows: pieces of a text joined, a tool call as one row. */
function rowsOf(events: Event[]) {
  const rows: { provider: string; item: Json; turnId?: string; timestamp: string; seqStart: number; seqEnd: number; sourceSeqRanges: { startSeq: number; endSeq: number }[]; collapsed: string[] }[] = [];
  events.forEach(({ item, turnId, timestamp }, index) => {
    const seq = index + 1;
    const last = rows.at(-1);
    const text = item.type === "assistant_message" && last?.item.type === item.type && last?.turnId === turnId && last!.seqEnd === seq - 1;
    const row = item.type === "tool_call" ? rows.find((x) => x.item.callId === item.callId && x.turnId === turnId) : text ? last : undefined;
    if (!row) {
      rows.push({ provider: "claude", item, ...(turnId ? { turnId } : {}), timestamp, seqStart: seq, seqEnd: seq, sourceSeqRanges: [{ startSeq: seq, endSeq: seq }], collapsed: [] });
      return;
    }
    row.item = text ? { ...row.item, text: row.item.text + item.text } : item;
    row.timestamp = timestamp;
    row.seqEnd = seq;
    row.sourceSeqRanges.push({ startSeq: seq, endSeq: seq });
  });
  return rows;
}

export const me = (text: string, clientMessageId?: string) => ({ type: "user_message", text, ...(clientMessageId ? { clientMessageId } : {}) });
export const agentSays = (text: string) => ({ type: "assistant_message", text });
export const tool = (callId: string, status: string, output = "") => ({
  type: "tool_call",
  callId,
  name: "Bash",
  status,
  error: status === "failed" ? "exit 1" : null,
  detail: { type: "shell", command: "ls -la\necho done", ...(output ? { output } : {}) },
});
