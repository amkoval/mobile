import { readFileSync } from "node:fs";
import { afterEach, describe, expect, it } from "vitest";
import { type Item, jsonSchema } from "../src/contract.ts";
import { agentSays, FakeDaemon, me, type Options, tool } from "./fake-daemon.ts";
import { Screen } from "./screen.ts";

const running: { daemon: FakeDaemon; screens: Screen[] }[] = [];
afterEach(async () => {
  for (const { daemon, screens } of running.splice(0)) {
    for (const screen of screens) await screen.do({ do: "disconnect" });
    await daemon.stop();
  }
});

async function daemonWith(options: Options = {}, fill: (d: FakeDaemon) => void = () => {}): Promise<FakeDaemon> {
  const daemon = await new FakeDaemon(options).start();
  fill(daemon);
  running.push({ daemon, screens: [] });
  return daemon;
}

async function screenOn(daemon: FakeDaemon, saved?: Record<string, string>, access: object = { url: daemon.url }): Promise<Screen> {
  const screen = await Screen.start(saved);
  running.find((r) => r.daemon === daemon)!.screens.push(screen);
  await screen.do({ do: "connect", clientId: "test", ...access });
  return screen;
}

/** A screen with its list read and, when named, a conversation open. */
async function ready(daemon: FakeDaemon, session?: string, saved?: Record<string, string>): Promise<Screen> {
  const screen = await screenOn(daemon, saved);
  await screen.until("the list", screen.listed);
  if (session) {
    await screen.do({ do: "open", session });
    await screen.until("the conversation", screen.live);
  }
  return screen;
}

const groups = (screen: Screen) => screen.last("sessions")!.view.groups.map((g) => [g.key, ...g.sessions]);
const outbox = (screen: Screen) => (screen.last("outbox")?.messages ?? []).map((m) => [m.text, m.state, m.reason].filter(Boolean).join(" "));
const status = (screen: Screen) => screen.last("connection")?.status;
const request = (id: string, more: object = {}) => ({ id, provider: "claude", name: "Bash", kind: "tool", input: { command: "rm x" }, ...more });

describe("contract", () => {
  it("has a schema file that matches the code", () => {
    const file = JSON.parse(readFileSync(new URL("../contract/v1.schema.json", import.meta.url), "utf8"));
    expect(file, "run `pnpm run schema`").toEqual(jsonSchema());
  });

  it("wants `start` first and with its own version", async () => {
    const screen = new Screen();
    expect(screen.events[0]).toMatchObject({ type: "ready", contract: 1 });
    expect(await screen.do({ do: "wake" })).toMatchObject({ ok: false, problem: "bad_command" });
    expect(await screen.do({ do: "start", contract: 2 })).toMatchObject({ ok: false, problem: "wrong_contract" });
  });

  it("refuses what is no command, without repeating it", async () => {
    const screen = await Screen.start();
    const result = await screen.raw({ id: "x", do: "connect", clientId: 5, password: ["hunter2"] });
    expect(result).toMatchObject({ id: "x", ok: false, problem: "bad_command" });
    expect(JSON.stringify(result)).not.toContain("hunter2");
    expect(await screen.raw({ id: "y", do: "fly" })).toMatchObject({ ok: false, problem: "bad_command" });
  });
});

describe("connection", () => {
  it("connects through a relay with Paseo's encryption", async () => {
    const daemon = await daemonWith({ encrypted: "protected" }, (d) => d.agent("a"));
    const screen = await screenOn(daemon, {}, { offer: daemon.offer });
    await screen.until("the list", screen.listed);
    expect(status(screen)).toMatchObject({ state: "online", host: { name: "test-pc", version: "0.18.1" } });
    expect(groups(screen)).toEqual([["label:", "a"]]);
  });

  it("refuses a computer that only has the older encryption", async () => {
    const daemon = await daemonWith({ encrypted: "old" });
    const screen = await screenOn(daemon, {}, { offer: daemon.offer });
    await screen.until("a refusal", () => status(screen)?.state === "refused");
    expect(status(screen)?.problem).toBe("insecure");
    expect(daemon.requests).toEqual([]);
  });

  it.each([
    [undefined, "password_required"],
    ["wrong", "wrong_password"],
  ])("does not try the password %s again", async (password, problem) => {
    const daemon = await daemonWith({ password: "right" });
    const screen = await screenOn(daemon, {}, { url: daemon.url, ...(password ? { password } : {}) });
    await screen.until("a refusal", () => status(screen)?.state === "refused");
    expect(status(screen)?.problem).toBe(problem);
    await screen.do({ do: "wake" });
    await new Promise((resolve) => setTimeout(resolve, 1_500));
    expect(daemon.connections).toBe(1);
  });

  it("says when a pairing link is none, and keeps the connection it has", async () => {
    const screen = await ready(await daemonWith());
    expect(await screen.do({ do: "connect", clientId: "test", offer: "https://example.com/#x" })).toMatchObject({ problem: "bad_pairing" });
    expect(status(screen)?.state).toBe("online");
  });

  it("comes back by itself and reads what it missed", async () => {
    const daemon = await daemonWith({}, (d) => {
      d.agent("a");
      d.say("a", me("hello"));
    });
    const screen = await ready(daemon, "a");
    await daemon.stop();
    await screen.until("the loss", () => !screen.listed() && screen.last("conversation")?.state.sync === "behind");
    expect(screen.last("sessions")!.view.rows).toHaveLength(1);
    daemon.agent("b");
    daemon.say("a", agentSays("missed"));
    await daemon.start();
    await screen.until("both again", () => screen.listed() && screen.live());
    expect(groups(screen)).toEqual([["label:", "a", "b"]]);
    expect(screen.texts()).toEqual(["hello", "missed"]);
  });
});

describe("session list", () => {
  it("reads all pages and follows changes", async () => {
    const daemon = await daemonWith({ page: 2 }, (d) => ["a", "b", "c", "d", "e"].forEach((id) => d.agent(id)));
    const screen = await ready(daemon);
    await screen.until("all pages", () => screen.last("sessions")!.view.total === 5);
    daemon.agent("f", { title: "new" });
    daemon.remove("a");
    daemon.agent("b", { archivedAt: "2026-01-01T11:00:00.000Z" });
    await screen.until("the changes", () => screen.last("sessions")!.view.total === 4);
    expect(groups(screen)).toEqual([["label:", "c", "d", "e", "f"]]);
  });

  it("groups by label: waiting first, several labels, system labels, none", async () => {
    const daemon = await daemonWith({}, (d) => {
      d.agent("two", { labels: { "ai-hub.labels": "Hub;games" } });
      d.agent("kept", { labels: { "ai-hub.labels": "hub", "ai-hub.keep": "manual" } });
      d.agent("plain", { workspaceId: "w-other" });
      d.agent("asks", { pendingPermissions: [request("r1")], attentionTimestamp: "2026-01-01T09:00:00.000Z" });
      d.agent("blocked", { labels: { "ai-hub.persistent": "blocked" }, updatedAt: "2026-01-01T08:00:00.000Z" });
      d.agent("helper", { labels: { "paseo.parent-agent-id": "two" } });
      d.agent("router", { labels: { "ai-hub.role": "router" } });
    });
    const screen = await ready(daemon);
    expect(groups(screen)).toEqual([
      ["waiting", "blocked", "asks"],
      ["label:games", "two"],
      ["label:hub", "kept", "two"],
      ["label:keep", "kept"],
      ["label:", "asks", "plain", "blocked"],
    ]);
    const { rows, choices, total } = screen.last("sessions")!.view;
    expect(rows.find((r) => r.id === "two")!.children).toEqual([{ id: "helper", title: "helper", state: "done" }]);
    expect(total).toBe(5);
    expect(choices.labels).toEqual([
      { label: "games", count: 1 },
      { label: "Hub", count: 2 },
      { label: "keep", count: 1 },
    ]);

    await screen.do({ do: "view", view: { labels: ["HUB"], first: ["label:keep"], folded: ["label:hub"] } });
    expect(groups(screen).map((g) => g[0])).toEqual(["label:keep", "label:games", "label:hub"]);
    expect(screen.last("sessions")!.view.groups[2]!.folded).toBe(true);
    await screen.do({ do: "view", view: { groupBy: "workspace", labels: [""] } });
    expect(groups(screen)).toEqual([["waiting", "blocked", "asks"], ["workspace:w-hub", "asks", "blocked"], ["workspace:w-other", "plain"]]);
    await screen.do({ do: "view", view: { groupBy: "none", text: "help" } });
    expect(groups(screen)).toEqual([["all", "helper"]]);
  });

  it("shows the last list and view before there is a connection", async () => {
    const daemon = await daemonWith({}, (d) => d.agent("a"));
    const first = await ready(daemon);
    await first.do({ do: "view", view: { groupBy: "project", text: "a" } });
    await first.until("the list is saved", () => first.saved.list);
    const second = await Screen.start(first.saved);
    expect(second.last("sessions")).toMatchObject({ current: false, view: { options: { groupBy: "project" }, total: 1 } });
    expect(second.last("sessions")!.view.options.text).toBeUndefined();
    await second.do({ do: "forget" });
    expect(second.saved).toEqual({});
    expect(second.last("sessions")!.view.total).toBe(0);
  });

  it("marks the open session as seen, but not in the background", async () => {
    const daemon = await daemonWith({}, (d) => d.agent("a"));
    const screen = await ready(daemon, "a");
    const finished = { requiresAttention: true, attentionReason: "finished" };
    await screen.do({ do: "background" });
    daemon.agent("a", finished);
    await screen.until("attention", () => screen.last("session")?.row?.state === "attention");
    expect(daemon.asked("clear_agent_attention")).toHaveLength(0);
    await screen.do({ do: "wake" });
    await screen.until("seen", () => screen.last("session")?.row?.state === "done");
    daemon.agent("a", finished);
    await screen.until("seen again", () => daemon.asked("clear_agent_attention").length === 2);
  });

  it("changes nothing when it connects read only", async () => {
    const daemon = await daemonWith({}, (d) => {
      d.agent("a", { requiresAttention: true, attentionReason: "finished", pendingPermissions: [request("r1")] });
      d.say("a", agentSays("Hello"));
    });
    const screen = await screenOn(daemon, {}, { url: daemon.url, readOnly: true });
    await screen.until("the list", screen.listed);
    const states = screen.events.flatMap((e) => (e.type === "connection" ? [e.status] : []));
    expect(states.map((s) => s.readOnly)).toEqual(states.map(() => true));
    expect(states.map((s) => s.state)).toContain("online");
    await screen.do({ do: "open", session: "a" });
    await screen.until("the conversation", screen.live);
    expect(screen.last("conversation")?.items.map((i) => i.text)).toEqual(["Hello"]);
    // The daemon refuses, whatever is asked of the core.
    expect(await screen.do({ do: "stop", session: "a" })).toMatchObject({ ok: false, problem: "refused" });
    expect(await screen.do({ do: "seen", session: "a" })).toMatchObject({ ok: false, problem: "refused" });
    expect(await screen.do({ do: "answer", session: "a", request: "r1", allow: true })).toMatchObject({ ok: false });
    await screen.do({ do: "send", session: "a", text: "x" });
    await screen.until("not sent", () => outbox(screen).length === 1 && !/sending|waiting/.test(outbox(screen)[0]!));
    expect(daemon.delivered).toEqual([]);
    // Opening it did not try to mark it: the one request is the command above.
    expect(daemon.asked("clear_agent_attention")).toHaveLength(1);
    expect(daemon.agents.get("a")!.requiresAttention).toBe(true);
  });
});

describe("conversation", () => {
  it("shows live text, tool calls and messages of other sessions", async () => {
    const daemon = await daemonWith({}, (d) => d.agent("a"));
    const screen = await ready(daemon, "a");
    daemon.say("a", me("go"));
    daemon.say("a", agentSays("I **wo"));
    daemon.say("a", tool("c1", "running"));
    daemon.say("a", agentSays("Done "));
    daemon.say("a", agentSays("now"));
    daemon.say("a", tool("c1", "completed", "3 files"));
    daemon.say("a", { ...tool("c2", "completed"), agentMessage: { text: "hi `you`", event: "message", sender: { id: "h", title: "helper" } } });
    await screen.until("all of it", () => screen.items.size === 5 && screen.items.get(3)?.tool?.status === "completed");
    expect(screen.texts()).toEqual(["go", "I **wo", "ls -la", "Done now", "hi `you`"]);
    expect(screen.items.get(7)).toMatchObject({ kind: "message", from: "helper", blocks: [{ type: "text", spans: [{ text: "hi " }, { text: "you", style: ["code"] }] }] });
    expect(await screen.do({ do: "detail", seq: 3 })).toMatchObject({ text: "command: ls -la\necho done\noutput: 3 files" });
    expect(await screen.do({ do: "detail", seq: 1 })).toMatchObject({ problem: "not_found" });
  });

  it("tells how long a step took only when its start is known, also over a gap", async () => {
    const at = (second: number) => `2026-01-01T10:00:${String(second).padStart(2, "0")}.000Z`;
    const say = (second: number, item: ReturnType<typeof tool>, quiet = false) => {
      daemon.now = at(second);
      daemon.say("a", item, "t1", quiet);
    };
    const daemon = await daemonWith({}, (d) => {
      d.agent("a");
      for (const [second, status] of [[0, "running"], [5, "completed"]] as const) {
        d.now = at(second);
        d.say("a", tool("past", status));
      }
      d.say("a", tool("half", "running"));
      d.now = at(6);
      d.say("a", tool("half", "running", "some"));
      d.say("a", tool("open", "running"));
    });
    const screen = await ready(daemon, "a");
    say(10, tool("half", "completed"));
    say(10, tool("open", "completed"));
    say(11, tool("live", "running"));
    say(13, tool("live", "running", "some"));
    say(14, tool("live", "failed"));
    say(20, tool("live", "failed", "more"));
    say(21, tool("lost", "running"));
    say(23, tool("lost", "completed"), true);
    say(24, tool("once", "completed"));
    say(24, { ...tool("own", "completed"), detail: { type: "fetch", url: "https://example.org", durationMs: 812 } } as never);
    await screen.until("all of it", () => screen.items.size === 7 && screen.live());
    expect([...screen.items.values()].map((i) => [i.at.slice(17, 19), i.tool!.ms])).toEqual([
      ["05", undefined],
      ["10", undefined],
      ["10", 4000],
      ["20", 3000],
      ["23", 2000],
      ["24", undefined],
      ["24", 812],
    ]);
  });

  it("puts many small pieces of text into few events", async () => {
    const daemon = await daemonWith({}, (d) => d.agent("a"));
    const screen = await ready(daemon, "a");
    const before = screen.events.length;
    for (let i = 0; i < 200; i += 1) daemon.say("a", agentSays("x"));
    await screen.until("the text", () => screen.items.get(1)?.text.length === 200);
    expect(screen.events.length - before).toBeLessThan(20);
  });

  it("reads back in pages, finds and shows an old place", async () => {
    const daemon = await daemonWith({}, (d) => {
      d.agent("a");
      for (let i = 1; i <= 200; i += 1) d.say("a", me(i === 7 ? "the Needle" : `m${i}`));
    });
    const screen = await ready(daemon, "a");
    expect(screen.items.size).toBe(60);
    expect(screen.last("conversation")!.state.older).toBe(true);
    await screen.do({ do: "older" });
    expect(screen.texts()[0]).toBe("m81");
    expect(await screen.do({ do: "find", text: "needle" })).toMatchObject({ found: { places: [{ seq: 7, by: "me" }], more: false } });
    expect(await screen.do({ do: "reveal", seq: 7 })).toMatchObject({ ok: true, seq: 7 });
    expect(screen.items.size).toBe(200);
    expect(screen.texts()[6]).toBe("the Needle");
    expect(screen.last("conversation")!.state.older).toBe(false);
    expect(await screen.do({ do: "reveal", seq: 999 })).toMatchObject({ problem: "not_found" });
  });

  it("closes a gap in the live events, over several pages", async () => {
    const daemon = await daemonWith({}, (d) => {
      d.agent("a");
      d.say("a", me("start"));
      d.say("a", tool("c1", "running"));
    });
    const screen = await ready(daemon, "a");
    for (let i = 0; i < 450; i += 1) daemon.say("a", me(`lost ${i}`), "t1", true);
    daemon.say("a", tool("c1", "completed"), "t1", true);
    daemon.say("a", agentSays("after the gap"));
    await screen.until("the rest", () => screen.texts().at(-1) === "after the gap" && screen.live());
    expect(screen.items.size).toBe(453);
    expect(screen.items.get(2)?.tool?.status).toBe("completed");
  });

  it("keeps what arrives while a page is read", async () => {
    const daemon = await daemonWith({}, (d) => {
      d.agent("a");
      d.say("a", agentSays("one "));
    });
    daemon.beforePage = () => {
      daemon.beforePage = null;
      daemon.say("a", agentSays("two "));
    };
    const screen = await ready(daemon, "a");
    daemon.say("a", agentSays("three"));
    await screen.until("all", () => screen.texts()[0] === "one two three");
    expect(screen.items.size).toBe(1);
  });

  it("starts over when the history was written anew", async () => {
    const daemon = await daemonWith({}, (d) => {
      d.agent("a");
      ["one", "two", "three"].forEach((text) => d.say("a", me(text)));
    });
    const screen = await ready(daemon, "a");
    daemon.rewrite("a", "e2", [me("one"), me("other")]);
    await screen.until("the new history", () => screen.texts().join() === "one,other");
    await daemon.stop();
    daemon.rewrite("a", "e3", [me("third")]);
    await daemon.start();
    await screen.until("the third history", () => screen.texts().join() === "third" && screen.live());
  });

  it("reads Markdown, for drawing and for speaking", async () => {
    const text = "# Plan\n\nSee [docs](https://x.y) &amp; [file](C:/a.ts)\n\n- [x] one\n- two\n\n```ts\nlet a;\n```\n\n| a | b |\n|--|--:|\n| 1 | <b> |\n\n> quoted";
    const daemon = await daemonWith({}, (d) => {
      d.agent("a");
      d.say("a", agentSays(text));
    });
    const screen = await ready(daemon, "a");
    const t = (value: string) => [{ type: "text", spans: [{ text: value }] }];
    expect((screen.items.get(1) as Item).blocks).toEqual([
      { type: "heading", level: 1, spans: [{ text: "Plan" }] },
      { type: "text", spans: [{ text: "See " }, { text: "docs", link: "https://x.y" }, { text: " & file" }] },
      { type: "list", ordered: false, start: 1, items: [{ checked: true, blocks: t("one") }, { blocks: t("two") }] },
      { type: "code", language: "ts", text: "let a;" },
      { type: "table", align: [null, "right"], head: [[{ text: "a" }], [{ text: "b" }]], rows: [[[{ text: "1" }], [{ text: "<b>" }]]] },
      { type: "quote", blocks: t("quoted") },
    ]);
    expect(await screen.do({ do: "speech", seq: 1 })).toMatchObject({ text: "Plan.\nSee docs & file.\none.\ntwo.\n1, <b>.\nquoted." });
  });
});

describe("sending", () => {
  it("sends in the chosen way", async () => {
    const daemon = await daemonWith({}, (d) => d.agent("a", { status: "running" }));
    const screen = await ready(daemon);
    expect(screen.last("sessions")!.view.rows[0]!.modes).toEqual(["now", "interrupt", "after"]);
    await screen.do({ do: "send", session: "a", text: "later", mode: "after" });
    expect(outbox(screen)).toEqual(["later held turn"]);
    daemon.agent("a", { status: "idle" });
    await screen.until("sent", () => daemon.delivered.length === 1 && outbox(screen).length === 0);
    await screen.do({ do: "send", session: "a", text: "stop that", mode: "interrupt" });
    await screen.do({ do: "send", session: "a", text: "and this" });
    await screen.until("all sent", () => daemon.delivered.length === 3 && outbox(screen).length === 0);
    expect(daemon.delivered.map((d) => [d.text, d.mode])).toEqual([["later", "steer"], ["stop that", "interrupt"], ["and this", "steer"]]);
    expect(await screen.do({ do: "send", session: "a", text: " " })).toMatchObject({ problem: "bad_command" });
  });

  it("repeats a message whose answer was lost, without delivering it twice", async () => {
    const daemon = await daemonWith({}, (d) => d.agent("a"));
    const screen = await ready(daemon);
    daemon.cutAfterSend = true;
    await screen.do({ do: "send", session: "a", text: "once" });
    await screen.until("confirmed", () => daemon.asked("send_agent_message_request").length === 2 && outbox(screen).length === 0);
    const [first, second] = daemon.asked("send_agent_message_request");
    expect(second!.messageId).toBe(first!.messageId);
    expect(daemon.delivered).toHaveLength(1);
  });

  it("asks before repeating when the computer could not tell", async () => {
    const old = await daemonWith({ receipts: false }, (d) => d.agent("a"));
    const screen = await ready(old);
    old.cutAfterSend = true;
    await screen.do({ do: "send", session: "a", text: "maybe" });
    await screen.until("unknown", () => outbox(screen)[0] === "maybe unknown");
    expect(old.delivered).toHaveLength(1);

    const daemon = await daemonWith({}, (d) => d.agent("a"));
    const other = await ready(daemon);
    daemon.receipts.set = function (key, _) {
      return Map.prototype.set.call(this, key, "pending") as typeof this;
    };
    daemon.cutAfterSend = true;
    await other.do({ do: "send", session: "a", text: "maybe" });
    await other.until("unknown", () => outbox(other)[0] === "maybe unknown");
    const id = other.last("outbox")!.messages[0]!.id;
    await other.do({ do: "resend", message: id });
    await other.until("sent again", () => outbox(other).length === 0);
    expect(daemon.delivered).toHaveLength(2);
  });

  it("takes the same send again from a host whose core ended without a result", async () => {
    const daemon = await daemonWith({}, (d) => d.agent("a"));
    const command = { do: "send", session: "a", text: "once", message: crypto.randomUUID() } as const;
    const first = await ready(daemon);
    await first.do(command);
    await first.until("sent", () => outbox(first).length === 0);
    const second = await ready(daemon);
    expect(await second.do({ ...command, again: true })).toMatchObject({ ok: true, message: command.message });
    await second.until("sent again", () => outbox(second).length === 0);
    expect(daemon.asked("send_agent_message_request")).toHaveLength(2);
    expect(daemon.delivered).toHaveLength(1);

    const old = await daemonWith({ receipts: false }, (d) => d.agent("a"));
    const third = await ready(old);
    await third.do({ ...command, again: true });
    await third.until("unknown", () => outbox(third)[0] === "once unknown");
    expect(old.delivered).toHaveLength(0);
  });

  it("saves a message before it deletes its draft", async () => {
    const screen = await Screen.start();
    await screen.do({ do: "draft", session: "a", text: "typed" });
    await screen.do({ do: "send", session: "a", text: "typed" });
    const saves = screen.events.flatMap((e) => (e.type === "save" ? [`${e.key.split(":")[0]} ${e.value === null ? "gone" : "kept"}`] : []));
    expect(saves).toEqual(["draft kept", "message kept", "draft gone"]);
  });

  it("takes a message in the conversation as its confirmation", async () => {
    const daemon = await daemonWith({ receipts: false }, (d) => d.agent("a"));
    const screen = await ready(daemon, "a");
    daemon.cutAfterSend = true;
    const result = await screen.do({ do: "send", session: "a", text: "seen" });
    await screen.until("unknown", () => outbox(screen)[0] === "seen unknown");
    daemon.say("a", me("seen", (result as { message: string }).message));
    await screen.until("confirmed", () => outbox(screen).length === 0);
  });

  it("holds a message while a request is open, since Paseo would drop the request", async () => {
    const daemon = await daemonWith({}, (d) => d.agent("a", { status: "running", pendingPermissions: [request("r1")] }));
    const screen = await ready(daemon);
    await screen.do({ do: "send", session: "a", text: "wait" });
    expect(screen.last("outbox")!.messages[0]).toMatchObject({ state: "held", reason: "request", can: ["release", "discard"] });
    await screen.do({ do: "answer", session: "a", request: "r1", allow: true });
    await screen.until("sent", () => daemon.delivered.length === 1);
    daemon.agent("a", { pendingPermissions: [request("r2")] });
    await screen.until("the next request", () => screen.last("sessions")!.view.rows[0]!.requests[0]?.id === "r2");
    const { message } = (await screen.do({ do: "send", session: "a", text: "over it" })) as { message: string };
    await screen.do({ do: "release", message });
    await screen.until("sent over the request", () => daemon.delivered.length === 2);
  });

  it("brings drafts and waiting messages through the end of the app", async () => {
    const daemon = await daemonWith({}, (d) => d.agent("a"));
    const first = await ready(daemon, "a");
    await daemon.stop();
    await first.until("the loss", () => !first.listed());
    await first.do({ do: "draft", session: "a", text: "half a thou" });
    await first.do({ do: "send", session: "a", text: "whole", images: [{ data: "aGk=", mimeType: "image/png" }] });
    expect(first.last("draft")).toMatchObject({ text: "" });
    await first.do({ do: "draft", session: "a", text: "next" });
    const saved = { ...first.saved };
    await first.do({ do: "disconnect" });

    await daemon.start();
    const second = await ready(daemon, "a", saved);
    expect(second.last("draft")).toMatchObject({ session: "a", text: "next" });
    await second.until("sent", () => daemon.delivered.length === 1 && outbox(second).length === 0);
    expect(daemon.asked("send_agent_message_request")[0]).toMatchObject({ text: "whole", images: [{ data: "aGk=" }] });
    expect(Object.keys(second.saved).filter((key) => key !== "list")).toEqual(["draft:a"]);
  });

  it("leaves an old message to the requester", async () => {
    const at = new Date(Date.now() - 11 * 60_000).toISOString();
    const message = (id: string, attempts: number) =>
      JSON.stringify({ id, session: "a", text: id, mode: "now", images: 0, state: "waiting", at, overRequest: false, attempts, spent: false });
    const daemon = await daemonWith({}, (d) => d.agent("a"));
    const screen = await ready(daemon, undefined, { "message:never": message("never", 0), "message:tried": message("tried", 1), "message:broken": "{" });
    expect(outbox(screen).sort()).toEqual(["never failed", "tried unknown"]);
    expect(screen.saved["message:broken"]).toBeUndefined();
    await screen.do({ do: "discard", message: "tried" });
    await screen.do({ do: "resend", message: "never" });
    await screen.until("sent", () => outbox(screen).length === 0);
    expect(daemon.delivered.map((d) => d.text)).toEqual(["never"]);
  });
});

describe("requests", () => {
  it("answers a question with the chosen labels", async () => {
    const input = {
      questions: [
        { question: "Which one?", header: "Pick", multiSelect: true, options: [{ label: "A", description: "first" }, { label: "B" }] },
        { question: "Why?", header: "Reason", options: [], allowEmpty: true },
      ],
      extra: 1,
    };
    const daemon = await daemonWith({}, (d) => d.agent("a", { pendingPermissions: [request("q", { kind: "question", name: "AskUserQuestion", input })] }));
    const screen = await ready(daemon);
    expect(screen.last("sessions")!.view.rows[0]!.requests[0]!.questions).toEqual([
      { key: "Pick", text: "Which one?", options: [{ label: "A", description: "first" }, { label: "B" }], multiple: true, freeText: false, optional: false },
      { key: "Reason", text: "Why?", options: [], multiple: false, freeText: true, optional: true },
    ]);
    expect(await screen.do({ do: "answer", session: "a", request: "q", allow: true, answers: {} })).toMatchObject({ problem: "bad_command" });
    expect(await screen.do({ do: "answer", session: "a", request: "q", allow: true, answers: { Pick: "A, B" } })).toMatchObject({ ok: true });
    expect(daemon.asked("agent_permission_response")[0]!.response).toEqual({ behavior: "allow", updatedInput: { ...input, answers: { Pick: "A, B" } } });
    expect(await screen.do({ do: "answer", session: "a", request: "q", allow: false })).toMatchObject({ problem: "not_found" });
  });

  it("passes on the chosen action, and a no with its reason", async () => {
    const actions = [
      { id: "always", label: "Always", behavior: "allow" },
      { id: "no", label: "No", behavior: "deny", variant: "danger" },
    ];
    const daemon = await daemonWith({}, (d) => d.agent("a", { pendingPermissions: [request("r1", { actions }), request("r2", { actions })] }));
    const screen = await ready(daemon);
    expect(await screen.do({ do: "answer", session: "a", request: "r1", allow: true, action: "no" })).toMatchObject({ problem: "bad_command" });
    await screen.do({ do: "answer", session: "a", request: "r1", allow: true, action: "always" });
    await screen.do({ do: "answer", session: "a", request: "r2", allow: false, action: "no", note: "too risky" });
    expect(daemon.asked("agent_permission_response").map((r) => r.response)).toEqual([
      { behavior: "allow", selectedActionId: "always" },
      { behavior: "deny", selectedActionId: "no", message: "too risky" },
    ]);
  });

  it("leaves a request of an AI Hub task to AI Hub", async () => {
    const daemon = await daemonWith({}, (d) => d.agent("a", { labels: { "ai-hub.task": "task" }, pendingPermissions: [request("r1")] }));
    const screen = await ready(daemon);
    expect(screen.last("sessions")!.view.rows[0]!.requests[0]!.route).toBe("hub");
    expect(await screen.do({ do: "answer", session: "a", request: "r1", allow: true })).toMatchObject({ problem: "use_hub" });
    expect(daemon.asked("agent_permission_response")).toEqual([]);
  });
});
