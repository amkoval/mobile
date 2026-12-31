// What the form for a new agent offers, from an invented computer through the whole core.
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { NewAgentChoicesPart } from "../src/app/modules/sessions/sources-contract.ts";
import { Host } from "./app/host.ts";
import { FakeDaemon } from "./fake-daemon.ts";

const OWN = { do: "source", type: "page", name: "Page on GARDEN-PC", id: null, blocked: null, pending: null };
const model = (id: string, more: object = {}) => ({ provider: "claude", id, label: `Model ${id}`, ...more });
const CLAUDE = {
  provider: "claude", status: "ready", enabled: true, label: "Claude", defaultModeId: "ask",
  models: [model("sonnet", { description: "For most work", isDefault: true }), model("opus"), model("old", { isSelectable: false })],
  modes: [{ id: "ask", label: "Ask first", description: "Asks before it changes files" }, { id: "alone", label: "Work alone" }],
};
const LOADING = { provider: "claude", status: "loading", enabled: true, label: "Claude" };

let daemon: FakeDaemon;
let host: Host;

beforeEach(async () => {
  daemon = await new FakeDaemon().start();
});
afterEach(async () => {
  vi.useRealTimers();
  await host.say({ do: "stop" } as never);
  await daemon.stop();
});

const tell = (command: object) => host.say({ do: "tell", module: "sessions", command } as never);
const read = () => host.act("sessions", { do: "new_agent_choices" });
const part = (): NewAgentChoicesPart => host.part("sessions", "new_agent_choices");
async function open(own: object | null = OWN): Promise<void> {
  host = await Host.open();
  if (own) await tell(own);
}
async function connect(more: object = {}): Promise<void> {
  await tell({ do: "connect", url: daemon.url, clientId: "test", ...more });
  await vi.waitFor(() => expect(host.part("sessions", "sessions")?.current).toBe(true));
}

describe("the choices for a new agent", () => {
  it("are the providers of the computer, also with only read, and nothing is asked before", async () => {
    daemon.providers = [
      CLAUDE,
      { provider: "off", status: "ready", enabled: false, models: CLAUDE.models, modes: CLAUDE.modes },
      { provider: "plain", status: "ready", enabled: true, models: CLAUDE.models, modes: [] },
      { provider: "broken", status: "error", enabled: true, label: "Broken", error: "C:\\secret\\path failed" },
    ];
    await open();
    await connect({ readOnly: true });
    expect(part()).toBeUndefined();
    expect(daemon.asked("get_providers_snapshot_request")).toEqual([]);
    expect(await read()).toMatchObject({ ok: true });
    expect(part()).toEqual({
      type: "new_agent_choices", server: "srv_test", reading: false, problem: null, directories: [],
      providers: [
        {
          id: "claude", name: "Claude", state: { code: "ready", label: "Ready" },
          models: [{ id: "sonnet", name: "Model sonnet", description: "For most work", default: true }, { id: "opus", name: "Model opus", description: null, default: false }],
          modes: [{ id: "ask", name: "Ask first", description: "Asks before it changes files", default: true }, { id: "alone", name: "Work alone", description: null, default: false }],
        },
        expect.objectContaining({ id: "plain", name: "plain", state: { code: "incomplete", label: "It names no model or no mode, and AI Hub needs both." } }),
        { id: "broken", name: "Broken", state: { code: "error", label: "It does not work on this computer now." }, models: [], modes: [] },
      ],
    });
    // Without a directory: with one, Paseo would start every provider once more for it.
    expect(daemon.asked("get_providers_snapshot_request").map((r) => r.cwd)).toEqual([undefined]);
    await vi.waitFor(() => expect(daemon.asked("subscription.release.request")).toHaveLength(1));
  });

  it("come one after the other while the computer still loads them", async () => {
    daemon.providers = [LOADING];
    await open();
    await connect();
    const both = Promise.all([read(), read()]);
    await vi.waitFor(() => expect(part().providers).toMatchObject([{ state: { code: "loading" }, models: [] }]));
    daemon.provide([{ ...CLAUDE, label: "Of another directory" }], "/work/other");
    daemon.provide([CLAUDE, { ...LOADING, provider: "slow" }]);
    await vi.waitFor(() => expect(part()).toMatchObject({ reading: true, providers: [{ name: "Claude", state: { code: "ready" } }, { state: { code: "loading" } }] }));
    daemon.provide([CLAUDE, { ...LOADING, provider: "slow", status: "unavailable" }]);
    expect(await both).toMatchObject([{ ok: true }, { ok: true }]);
    expect(part()).toMatchObject({ reading: false, providers: [{ state: { code: "ready" } }, { state: { code: "unavailable" } }] });
    expect(daemon.asked("get_providers_snapshot_request")).toHaveLength(1);
  });

  it("do not wait for ever for one that never comes", async () => {
    daemon.providers = [CLAUDE, { ...LOADING, provider: "slow" }];
    await open();
    await connect();
    vi.useFakeTimers({ toFake: ["setTimeout", "clearTimeout"] });
    const reading = read();
    await vi.waitFor(() => expect(part().providers).toHaveLength(2));
    await vi.advanceTimersByTimeAsync(60_000);
    await reading;
    expect(part()).toMatchObject({ reading: false, problem: null, providers: [{ state: { code: "ready" } }, { state: { code: "error" } }] });
  });

  it("have the directories of the agents, the last used first and each once", async () => {
    const at = (hour: number) => `2026-01-01T1${hour}:00:00.000Z`;
    daemon.agent("a", { cwd: "C:\\garden", updatedAt: at(1) });
    daemon.agent("b", { cwd: "C:\\kitchen", updatedAt: at(3) });
    daemon.agent("c", { cwd: "C:\\garden", updatedAt: at(2) });
    daemon.agent("d", { cwd: "C:\\hidden", updatedAt: at(4), background: true });
    await open();
    await connect();
    await read();
    expect(part().directories).toEqual(["C:\\kitchen", "C:\\garden"]);
  });

  it("say when there is no computer, and end with the connection", async () => {
    await open();
    expect(await read()).toMatchObject({ ok: true });
    expect(part()).toMatchObject({ server: null, reading: false, problem: { code: "not_connected" }, providers: null });
    daemon.providers = [LOADING];
    await connect();
    const reading = read();
    await vi.waitFor(() => expect(part().providers).toHaveLength(1));
    await daemon.stop();
    await reading;
    // The same computer comes back, so what was read is kept.
    expect(part()).toMatchObject({ server: "srv_test", reading: false, problem: { code: "not_connected" }, providers: [{ id: "claude" }] });
    await tell({ do: "disconnect" });
    expect(part()).toMatchObject({ server: null, problem: null, providers: null, directories: [] });
  });

  it("are not there without the switch", async () => {
    await open(null);
    await connect();
    expect(await read()).toMatchObject({ ok: false, problem: { code: "unavailable" } });
    expect(part()).toBeUndefined();
    expect(daemon.asked("get_providers_snapshot_request")).toEqual([]);
  });
});
