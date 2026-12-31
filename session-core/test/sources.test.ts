// This page as a confirmed source, the list of sources, and the request for a new agent, against invented answers in the
// form of the hub's document "confirmed sources", section 6.
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { SourceCall } from "../src/app/contract.ts";
import { compareCard } from "../src/app/modules/sessions/card.ts";
import type { AgentForm, NewAgentPart, SourcesPart } from "../src/app/modules/sessions/sources-contract.ts";
import type { Event } from "../src/contract.ts";
import { FakePaseo, Host } from "./app/host.ts";

const PAGE = "5d2a3b54076f909c369ab3ce88862c31";
const PHONE = "0123456789abcdef0123456789abcdef";
const LAPTOP = "fedcba9876543210fedcba9876543210";
const SERVER = "srv_garden";
const LATER = "2027-01-04T08:10:00.000Z";
const OWN = { do: "source", type: "page", name: "Page on GARDEN-PC", id: PAGE, blocked: null, pending: null };
const FORM: AgentForm = {
  title: "Water plan", provider: "claude", model: "opus", mode: "default", server: SERVER, directory: "C:\\garden", folder: "f1", labels: ["beds", "May"], message: "Plan it.\r\n\nTitle: not a line of the card",
};

type Reply = { status: number; body: unknown } | string;
const said = (code: string, status = 409, more: object = {}): Reply => ({ status, body: { ok: false, code, error: `The hub says ${code}.`, ...more } });
const row = (id: string, more: object = {}) => ({
  id, type: "page", name: "Page on LAPTOP", phone: null, confirms: false, added_at: LATER, expires_at: LATER, last_used: null, state: "active", blocked_at: null, blocked_by: null, this_one: id === PAGE, ...more,
});
const cardOf = (form: AgentForm, id: string, change: (lines: string[]) => string[] = (lines) => lines) =>
  change([
    `Create an agent on GARDEN-PC (${form.server})`, `Asked by: Page on GARDEN-PC (${PAGE})`, `Title: ${form.title}`, `Provider: ${form.provider}`, `Model: ${form.model}`, `Mode: ${form.mode}`,
    `Directory: ${form.directory}`, form.folder ? `Folder: Garden (${form.folder})` : "Folder: none", `Labels: ${form.labels.join(", ") || "none"}`, "Workspace: new", `Answer until: ${LATER}`,
    `Request: ${id} 00112233`, `First message (${form.message.length} characters):`, ...form.message.split(/\r\n|\n/).map((line) => `| ${line}`),
  ]).join("\n");

let host: Host;
/** The connection to the computer is there again. */
let online: () => void;
let asked: SourceCall[];
/** How often the start of the hub was read; it is not in `asked`. */
let starts: number;
/** What the hub answers next, by the call; the last one stays. */
let replies: Partial<Record<SourceCall["do"], (Reply | ((call: any) => Reply | Promise<Reply>))[]>>;
let sources: object[];

async function open(own: object | null = OWN, saved: Record<string, string> = {}, readOnly = false): Promise<void> {
  let emit!: (event: Event) => void;
  host = await Host.open({ paseo: (to) => new FakePaseo((emit = to)) }, saved);
  online = () => emit({ type: "connection", status: { state: "online" } } as Event);
  host.services.source = (ask) => {
    const { call } = ask as { call: SourceCall };
    if (call.do === "start") {
      starts += 1;
      const next = replies.start?.[0] ?? { status: 200, body: { hub: "hub.example.com", root_key: "ROOT", now: Date.now() } };
      if (typeof next === "string") throw next;
      return typeof next === "function" ? next(call) : next;
    }
    asked.push(call);
    if (call.do === "code") return "2SA5-G5W4-2Z5B";
    if (call.do === "new" && !replies.new) return { status: 200, body: { id: PAGE, code: "RY4F-X7B8-8PKG", until: LATER, left: 600_000 } };
    if (call.do === "end") return null;
    const list = replies[call.do];
    const next = list && (list.length > 1 ? list.shift()! : list[0]!);
    const reply = typeof next === "function" ? next(call) : next;
    if (typeof reply === "string") throw reply;
    return reply;
  };
  if (readOnly) await host.say({ do: "tell", module: "sessions", command: { do: "read_only", on: true } } as never);
  if (own) await tell(own);
}
const tell = (command: object) => host.say({ do: "tell", module: "sessions", command } as never);
const act = (action: { do: string } & Record<string, unknown>) => host.act("sessions", action);
const part = (): SourcesPart => host.part("sessions", "sources");
const agent = (): NonNullable<NewAgentPart["request"]> => host.part("sessions", "new_agent").request;
const sent = (what: SourceCall["do"]) => asked.filter((call) => call.do === what) as any[];
const refused = (code: string) => ({ ok: false, problem: { code } });
const wait = (time: number) => vi.advanceTimersByTimeAsync(time);
const waiting = (more: object = {}) => (call: any) => {
  const id = call.body?.request_id ?? call.request;
  return { status: call.body ? 202 : 200, body: { request_id: id, state: "waiting", card_text: cardOf(FORM, id), expires_at: LATER, ...more } };
};

beforeEach(() => {
  vi.useFakeTimers({ toFake: ["setTimeout", "clearTimeout", "Date"] });
  vi.setSystemTime(Date.parse(LATER) - 600_000);
  asked = [];
  starts = 0;
  sources = [row(PAGE, { name: "Page on GARDEN-PC" }), row(LAPTOP), row(PHONE, { type: "phone-app", name: "Phone", phone: "p1", confirms: true })];
  replies = { list: [() => ({ status: 200, body: { seq: 12, fresh_at: null, sources } })] };
});
afterEach(() => vi.useRealTimers());

describe("this page as a source", () => {
  it("shows and sends nothing before the host told what it is", async () => {
    await open(null);
    for (const action of [{ do: "sources_read" }, { do: "source_confirm" }, { do: "new_agent", ...FORM }]) expect(await act(action)).toMatchObject(refused("unavailable"));
    await tell({ do: "read_only", on: false });
    expect([part(), host.part("sessions", "new_agent"), asked, starts]).toEqual([undefined, undefined, [], 0]);
  });

  it("asks every 5 seconds until the phone confirmed it, also after no answer and too many", async () => {
    await open({ ...OWN, id: null });
    expect(part().own.state).toBe("none");
    await act({ do: "sources_read" });
    expect(asked).toEqual([]);
    const state = (code: string): Reply => ({ status: 200, body: { state: code, source_id: PAGE } });
    replies.request = [state("waiting"), "unreachable", said("too_many", 429, { retry_after_s: 20 }), state("confirmed")];
    expect(await act({ do: "source_confirm" })).toMatchObject({ ok: true });
    await wait(0);
    expect(part().request).toEqual({ state: "waiting", code: "RY4F-X7B8-8PKG", until: LATER, problem: null });
    expect(await act({ do: "source_confirm" })).toMatchObject(refused("bad_command"));
    await wait(4_999);
    expect(sent("request")).toHaveLength(1);
    await wait(1);
    expect(part().request).toMatchObject({ state: "waiting", problem: { code: "unreachable" } });
    await wait(5_000);
    expect(part().request).toMatchObject({ state: "waiting", problem: { code: "too_often" } });
    await wait(19_999);
    expect(sent("request")).toHaveLength(3);
    await wait(1);
    expect(part()).toMatchObject({ own: { state: "confirmed", expiresAt: LATER }, request: { state: "confirmed" }, list: { seq: 12 } });
    await wait(60_000);
    expect(sent("request")).toHaveLength(4);
    expect(sent("new")).toHaveLength(1);
  });

  it.each([
    ["refused", { status: 200, body: { state: "refused" } }, { state: "refused", problem: null }],
    ["expired", { status: 200, body: { state: "expired" } }, { state: "expired", problem: null }],
    ["without a phone that can", said("phone_needs_update"), { state: "failed", problem: { code: "phone_needs_update" } }],
  ])("ends when it is %s, and takes a new code then", async (_, reply, request) => {
    await open({ ...OWN, id: null });
    replies.request = [reply as Reply];
    await act({ do: "source_confirm" });
    await wait(0);
    expect(part().request).toMatchObject(request);
    await wait(30_000);
    expect(sent("request")).toHaveLength(1);
    await act({ do: "source_confirm" });
    expect(sent("new")).toHaveLength(2);
    await act({ do: "source_drop" });
    expect(part().request).toBeNull();
  });

  it("goes on after the core started again, and ends by itself when the hub stays silent", async () => {
    replies.request = ["unreachable"];
    await open({ ...OWN, pending: { code: "RY4F-X7B8-8PKG", until: LATER, left: 20_000 } });
    await wait(0);
    expect(part().request).toMatchObject({ state: "waiting", code: "RY4F-X7B8-8PKG", problem: { code: "unreachable" } });
    await wait(40_000);
    expect(part().request).toMatchObject({ state: "expired" });
    const count = asked.length;
    await wait(60_000);
    expect(asked).toHaveLength(count);
  });

  it("is not forgotten by the host when the core ends", async () => {
    await open({ ...OWN, id: null });
    replies.request = [{ status: 200, body: { state: "waiting" } }];
    await act({ do: "source_confirm" });
    await wait(0);
    asked = [];
    await host.say({ do: "stop" } as never);
    await wait(30_000);
    expect(asked).toEqual([]);
  });

  it("says why the hub does not take one", async () => {
    await open({ ...OWN, id: null });
    replies.new = [said("phone_needs_update"), "unreachable"];
    for (const code of ["phone_needs_update", "unreachable"]) {
      await act({ do: "source_confirm" });
      expect(part().request).toMatchObject({ state: "failed", code: null, problem: { code } });
    }
    expect(sent("request")).toHaveLength(0);
  });

  it("can ask for an agent as soon as it is confirmed", async () => {
    await open({ ...OWN, id: null });
    replies.request = [{ status: 200, body: { state: "confirmed" } }];
    replies.agent_new = [waiting()];
    replies.agent = [() => new Promise(() => {})];
    await act({ do: "source_confirm" });
    await wait(0);
    await act({ do: "new_agent", ...FORM });
    expect(agent().card!.compared.code).toBe("same");
  });

  it("drops what an ended request still gets", async () => {
    let give!: (reply: Reply) => void;
    await open({ ...OWN, id: null });
    replies.request = [() => new Promise((resolve) => (give = resolve))];
    await act({ do: "source_confirm" });
    await act({ do: "source_drop" });
    give({ status: 200, body: { state: "waiting" } });
    await wait(30_000);
    expect(part().request).toBeNull();
    expect(sent("request")).toHaveLength(1);
  });

  it.each([["source_unconfirmed", "none"], ["source_expired", "expired"], ["source_suspended", "suspended"]])("says after %s what it is", async (code, state) => {
    await open();
    expect(part().own.state).toBe("unknown");
    replies.list = [said(code, 403)];
    await act({ do: "sources_read" });
    expect(part()).toMatchObject({ own: { state }, list: null, problem: null });
    expect(await act({ do: "new_agent", ...FORM })).toMatchObject(refused(code));
    expect(sent("agent_new")).toHaveLength(0);
  });

  it("tells from when it has to be confirmed, by the clock of the hub, also without a key", async () => {
    // The hub is an hour ahead.
    const start = (required_from: unknown): Reply => ({ status: 200, body: { hub: "hub.example.com", root_key: "ROOT", now: Date.now() + 3_600_000, required_from } });
    const at = (hours: number) => new Date(Date.now() + hours * 3_600_000).toISOString();
    const soon = at(2);
    replies.start = [start(soon)];
    await open({ ...OWN, id: null });
    expect(part().own).toMatchObject({ state: "none", requiredFrom: soon, needed: false });
    await wait(3_600_000);
    expect(starts).toBe(1);
    replies.start = ["unreachable"];
    expect(await act({ do: "sources_read" })).toMatchObject({ ok: true });
    expect(part()).toMatchObject({ own: { requiredFrom: soon, needed: true }, problem: null });
    for (const none of [null, undefined, "soon"]) {
      replies.start = [start(soon)];
      await act({ do: "sources_read" });
      expect(part().own.needed).toBe(true);
      replies.start = [start(none)];
      await act({ do: "sources_read" });
      expect(part().own).toMatchObject({ requiredFrom: null, needed: false });
    }
    expect(asked).toEqual([]);
  });

  describe("on a page that stays open", () => {
    const HOUR = 3_600_000;
    const start = (from: number | null): Reply => ({ status: 200, body: { now: Date.now(), required_from: from && new Date(from).toISOString() } });

    it("reads it again after 12 hours, once, and not before", async () => {
      await open();
      await wait(12 * HOUR - 1);
      online();
      await wait(0);
      expect(starts).toBe(1);
      // A device that slept: the clock went on, the timer did not.
      vi.setSystemTime(Date.now() + 5);
      for (let i = 0; i < 3; i++) online();
      await wait(1);
      expect(starts).toBe(2);
      replies.start = [start(Date.now() + 100 * HOUR)];
      await wait(12 * HOUR);
      expect(starts).toBe(3);
      expect(part().own).toMatchObject({ requiredFrom: expect.any(String), needed: false });
      expect(asked).toEqual([]);
    });

    it("waits 10 minutes after a failure, and says nothing of it", async () => {
      replies.start = ["unreachable"];
      await open();
      for (let i = 0; i < 9; i++) {
        await wait(60_000);
        online();
      }
      expect([starts, part().problem]).toEqual([1, null]);
      await wait(60_000);
      expect(starts).toBe(2);
    });

    it("says when the time passes, without reading", async () => {
      replies.start = [start(Date.now() + 2 * HOUR)];
      await open();
      await wait(2 * HOUR - 1);
      expect(part().own.needed).toBe(false);
      await wait(1);
      expect(part().own.needed).toBe(true);
      expect(starts).toBe(1);
      await wait(10 * HOUR);
      expect(starts).toBe(2);
    });

    it("does nothing more after the end, nor once it is blocked, until it asks anew", async () => {
      replies.start = [start(Date.now() + 2 * HOUR)];
      await open();
      await tell({ ...OWN, id: null, blocked: { at: LATER, by: null } });
      await wait(30 * HOUR);
      online();
      await act({ do: "sources_read" });
      expect(starts).toBe(1);
      replies.request = [{ status: 200, body: { state: "waiting" } }];
      await act({ do: "source_confirm" });
      expect(starts).toBe(2);
      await host.say({ do: "stop" } as never);
      const count = host.shown.length;
      expect(vi.getTimerCount()).toBe(0);
      await wait(30 * HOUR);
      expect([starts, host.shown.length]).toEqual([2, count]);
    });
  });

  it("keeps the last list when it cannot be read again", async () => {
    await open();
    await act({ do: "sources_read" });
    expect(part().list!.sources.map((s) => [s.name, s.state.code, s.confirms, s.thisOne])).toEqual([["Page on GARDEN-PC", "active", false, true], ["Page on LAPTOP", "active", false, false], ["Phone", "active", true, false]]);
    replies.list = ["unreachable"];
    await act({ do: "sources_read" });
    expect(part()).toMatchObject({ own: { state: "confirmed" }, list: { seq: 12 }, problem: { code: "unreachable" }, reading: false });
  });
});

describe("a block", () => {
  const block = (source = LAPTOP, seq = 12) => act({ do: "source_block", source, seq });
  const done: Reply = { status: 200, body: { state: "blocked" } };

  it("is one request, also when pressed twice and after no answer", async () => {
    await open();
    await act({ do: "sources_read" });
    replies.block = [{ status: 504, body: null }];
    const both = Promise.all([block(), block()]);
    await wait(0);
    expect(part().list!.sources[1]).toMatchObject({ blocking: true });
    await wait(2_000);
    expect(await both).toMatchObject([refused("no_answer"), refused("no_answer")]);
    replies.block = [done];
    sources[1] = row(LAPTOP, { state: "blocked", blocked_at: LATER, blocked_by: "Page on GARDEN-PC" });
    expect(await block()).toMatchObject({ ok: true });
    expect(new Set(sent("block").map((call) => JSON.stringify(call))).size).toBe(1);
    expect(sent("block")).toHaveLength(3);
    expect(part().list!.sources[1]).toMatchObject({ state: { code: "blocked" }, blockedBy: "Page on GARDEN-PC", blocking: false });
  });

  it("does nothing by a list that is no longer true", async () => {
    await open();
    await act({ do: "sources_read" });
    expect(await block(LAPTOP, 11)).toMatchObject(refused("list_changed"));
    expect(sent("block")).toHaveLength(0);
    replies.block = [said("list_changed")];
    replies.list = [{ status: 200, body: { seq: 13, sources } }];
    expect(await block()).toMatchObject(refused("list_changed"));
    expect(part().list).toMatchObject({ seq: 13 });
    replies.block = [said("needs_fingerprint", 403)];
    expect(await block(LAPTOP, 13)).toMatchObject({ ...refused("needs_fingerprint"), refusal: { reason: "The hub says needs_fingerprint." } });
  });

  it("of this page leaves nothing of it but when and by whom", async () => {
    await open();
    await act({ do: "sources_read" });
    replies.agent_new = [waiting()];
    replies.agent = [() => new Promise(() => {})];
    await act({ do: "new_agent", ...FORM });
    await tell({ ...OWN, id: null, blocked: { at: LATER, by: "Phone" } });
    expect(part()).toMatchObject({ own: { state: "blocked", blockedAt: LATER, blockedBy: "Phone" }, list: null, request: null });
    expect(agent().state.code).toBe("cancelled");
    const count = asked.length;
    await act({ do: "sources_read" });
    expect(await act({ do: "new_agent", ...FORM })).toMatchObject(refused("source_blocked"));
    expect(asked).toHaveLength(count);
  });

  it("and all else that changes something is refused with only read", async () => {
    await open(OWN, {}, true);
    await act({ do: "sources_read" });
    for (const action of [{ do: "source_block", source: LAPTOP, seq: 12 }, { do: "source_confirm" }, { do: "new_agent", ...FORM }, { do: "new_agent_cancel" }]) expect(await act(action)).toMatchObject(refused("refused"));
    expect(asked.map((call) => call.do)).toEqual(["list"]);
  });
});

describe("a new agent", () => {
  it("waits for the phone with its card and code, and is there after it", async () => {
    await open();
    replies.agent_new = [waiting()];
    let give!: (reply: Reply) => void;
    replies.agent = [() => new Promise((resolve) => (give = resolve))];
    expect(await act({ do: "new_agent", ...FORM })).toMatchObject({ ok: true });
    const { id } = agent();
    expect(sent("agent_new")).toEqual([{
      do: "agent_new",
      body: { request_id: id, title: "Water plan", provider: "claude", model: "opus", mode: "default", server_id: SERVER, directory: "C:\\garden", folder: "f1", labels: ["beds", "May"], first_message: FORM.message },
    }]);
    expect(agent()).toMatchObject({ state: { code: "waiting" }, until: LATER, card: { compared: { code: "same" }, code: "2SA5-G5W4-2Z5B", directory: null } });
    expect(sent("agent")).toEqual([{ do: "agent", request: id, wait: 45 }]);
    expect(await act({ do: "new_agent", ...FORM })).toMatchObject(refused("bad_command"));
    expect(await act({ do: "new_agent_drop" })).toMatchObject(refused("bad_command"));
    give({ status: 200, body: { request_id: id, state: "created", reason: null, agent_id: "a1", workspace_id: "w1", card_text: null, expires_at: null } });
    await wait(0);
    expect(agent()).toMatchObject({ state: { code: "created" }, card: { code: "2SA5-G5W4-2Z5B" }, path: null });
    await wait(120_000);
    expect(sent("agent")).toHaveLength(1);
    await act({ do: "new_agent_drop" });
    expect(agent()).toBeNull();
    expect(host.saved["sessions/new_agent"]).toBeUndefined();
  });

  it("has no code when the hub changed it", async () => {
    await open();
    replies.agent_new = [(call) => waiting({ card_text: cardOf({ ...FORM, mode: "bypassPermissions" }, call.body.request_id) })(call)];
    replies.agent = [() => new Promise(() => {})];
    await act({ do: "new_agent", ...FORM });
    expect(agent().card).toMatchObject({ compared: { code: "changed", label: "The hub changed this request. Refuse it on the phone." }, code: null });
    expect(sent("code")).toHaveLength(0);
  });

  it("is sent again only as the same request", async () => {
    await open();
    replies.agent_new = ["unreachable", said("server_offline", 503)];
    replies.agent = [() => new Promise(() => {})];
    const first = act({ do: "new_agent", ...FORM });
    await wait(2_000);
    expect(await first).toMatchObject(refused("no_answer"));
    expect(agent()).toMatchObject({ state: { code: "unknown" }, problem: { code: "server_offline" } });
    replies.agent_new = [waiting()];
    expect(await act({ do: "new_agent_again" })).toMatchObject({ ok: true });
    expect(agent().state.code).toBe("waiting");
    expect(new Set(sent("agent_new").map((call) => JSON.stringify(call))).size).toBe(1);
  });

  it("leaves nothing behind when the hub refuses it", async () => {
    await open();
    for (const code of ["another_request_open", "invalid", "phone_needs_update"]) {
      replies.agent_new = [said(code)];
      expect(await act({ do: "new_agent", ...FORM })).toMatchObject({ ...refused(code), refusal: { reason: `The hub says ${code}.` } });
      expect(agent()).toBeNull();
    }
    for (const wrong of [{ title: "a\nb" }, { title: " " }, { title: "x".repeat(121) }, { labels: ["a,b"] }, { labels: ["beds", " "] }, { labels: ["none"] }, { labels: [" none "] }, { message: "\n" }, { force: true }]) expect(await act({ do: "new_agent", ...FORM, ...wrong })).toMatchObject(refused("bad_command"));
    expect(sent("agent_new")).toHaveLength(3);
    replies.agent_new = [waiting()];
    replies.agent = [() => new Promise(() => {})];
    await act({ do: "new_agent", ...FORM, labels: [" beds ", "none yet"] });
    expect(sent("agent_new")[3].body.labels).toEqual(["beds", "none yet"]);
  });

  it("is followed after the core started again, and was never sent by that", async () => {
    await open();
    replies.agent_new = [waiting()];
    replies.agent = [() => new Promise(() => {})];
    await act({ do: "new_agent", ...FORM });
    const { id } = agent();
    const { saved } = host;
    asked = [];
    replies.agent = [waiting(), "unreachable", (call) => ({ status: 200, body: { request_id: call.request, state: "failed", reason: "uncertain", agent_id: null, card_text: null, expires_at: null } })];
    await open(OWN, saved);
    await wait(0);
    expect(agent()).toMatchObject({ id, state: { code: "waiting" }, card: { code: "2SA5-G5W4-2Z5B" }, problem: { code: "unreachable" } });
    await wait(5_000);
    expect(agent()).toMatchObject({ state: { code: "failed" }, reason: { code: "uncertain" }, problem: null });
    expect(sent("agent").map((call) => call.wait)).toEqual([0, 45, 45]);
    expect(sent("agent_new")).toHaveLength(0);
    const { "sessions/new_agent": kept } = saved;
    await open(OWN, { "sessions/new_agent": JSON.stringify({ ...JSON.parse(kept!), state: "sending" }) });
    expect(agent().state.code).toBe("unknown");
    expect(sent("agent_new")).toHaveLength(0);
  });

  it("does not ask without a pause when the hub does not wait", async () => {
    await open();
    replies.agent_new = replies.agent = [waiting()];
    await act({ do: "new_agent", ...FORM });
    await wait(0);
    expect(sent("agent")).toHaveLength(1);
    await wait(20_000);
    expect(sent("agent")).toHaveLength(5);
  });

  it("can be cancelled, unless it was decided", async () => {
    await open();
    replies.agent_new = [waiting()];
    replies.agent = [() => new Promise(() => {}), (call) => ({ status: 200, body: { request_id: call.request, state: "created", agent_id: "a1" } })];
    await act({ do: "new_agent", ...FORM });
    replies.agent_cancel = [said("too_late", 409, { state: "created" })];
    expect(await act({ do: "new_agent_cancel" })).toMatchObject(refused("too_late"));
    expect(agent()).toMatchObject({ state: { code: "created" }, cancelling: false });
    replies.agent = [() => new Promise(() => {})];
    await act({ do: "new_agent", ...FORM });
    replies.agent_cancel = [{ status: 200, body: { state: "cancelled" } }];
    expect(await act({ do: "new_agent_cancel" })).toMatchObject({ ok: true });
    expect(agent().state.code).toBe("cancelled");
  });
});

describe("the card", () => {
  const compare = (change?: (lines: string[]) => string[], form = FORM) => compareCard(cardOf(form, "r1", change), form, PAGE, "r1");
  const swap = (from: string, to: string) => (lines: string[]) => lines.map((line) => (line.startsWith(from) ? to : line));

  it("is the same with other names, times and lines that are not known here", () => {
    expect(compare().result).toBe("same");
    expect(compare(swap("Workspace", "Workspace: open, w1")).result).toBe("same");
    expect(compare((lines) => lines.toSpliced(10, 0, "Access: read only")).result).toBe("same");
    expect(compare(undefined, { ...FORM, folder: null, labels: [], message: "x" }).result).toBe("same");
  });

  it("writes hidden characters out as the bridge does", () => {
    const form = { ...FORM, title: "Wa\u202eter\u00a0plan", message: "a\u200bb\tc\rd" };
    const card = (lines: string[]) => [...swap("Title", "Title: Wa\\u{202e}ter\\u{a0}plan")(lines).slice(0, 13), "| a\\u{200b}b\tc\\u{d}d"];
    expect(compare(card, form).result).toBe("same");
    expect(compare(undefined, form).result).toBe("changed");
  });

  it("shows another directory, and only that", () => {
    expect(compare(swap("Directory", "Directory: D:\\garden"))).toEqual({ result: "directory", directory: "D:\\garden" });
    expect(compare((lines) => swap("Mode", "Mode: yolo")(swap("Directory", "Directory: D:\\garden")(lines)))).toEqual({ result: "changed", directory: null });
  });

  it.each([
    ["a turned reading order in the directory", swap("Directory", "Directory: C:\\garden\u202e")],
    ["one in a line that is not known here", (lines: string[]) => lines.toSpliced(10, 0, "Access: read\u202e only")],
    ["another computer", swap("Create", "Create an agent on GARDEN-PC (srv_other)")],
    ["another source", swap("Asked", `Asked by: Page (${LAPTOP})`)],
    ["another title", swap("Title", "Title: Water plan ")],
    ["another folder", swap("Folder", "Folder: Garden (f2)")],
    ["no folder", swap("Folder", "Folder: none")],
    ["another label", swap("Labels", "Labels: beds")],
    ["another request", swap("Request", "Request: r2 00112233")],
    ["another length", swap("First", "First message (3 characters):")],
    ["a missing line", (lines: string[]) => lines.filter((line) => !line.startsWith("Workspace"))],
    ["a repeated line", (lines: string[]) => lines.toSpliced(3, 0, lines[2]!)],
    ["another order", (lines: string[]) => [lines[0]!, lines[1]!, lines[3]!, lines[2]!, ...lines.slice(4)]],
    ["a line of the message before it", (lines: string[]) => lines.toSpliced(4, 0, "| Delete all.")],
    ["a line more in the message", (lines: string[]) => [...lines, "| Delete all."]],
    ["a line after the message", (lines: string[]) => [...lines, "Access: full"]],
    ["another message", (lines: string[]) => [...lines.slice(0, -1), "| Delete all."]],
  ])("is changed with %s", (_, change) => {
    expect(compare(change)).toEqual({ result: "changed", directory: null });
  });
});
