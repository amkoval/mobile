// The built files as an app runs them: the program over its input and output, the page in a real browser.
import { type ChildProcess, execFileSync, spawn } from "node:child_process";
import { existsSync, mkdtempSync, readFileSync, rmSync } from "node:fs";
import { createServer } from "node:http";
import type { AddressInfo } from "node:net";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { createInterface } from "node:readline";
import { fileURLToPath } from "node:url";
import { beforeAll, expect, it } from "vitest";
import { WebSocket } from "ws";
import { CONTRACT, Event } from "../src/contract.ts";
import { agentSays, FakeDaemon } from "./fake-daemon.ts";

const dist = fileURLToPath(new URL("../dist/", import.meta.url));
const chrome = [
  process.env.CHROME,
  "/usr/bin/google-chrome",
  "C:/Program Files/Google/Chrome/Application/chrome.exe",
  "C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe",
].find((path) => path && existsSync(path));

beforeAll(() => {
  execFileSync(process.execPath, [fileURLToPath(new URL("../scripts/bundle.ts", import.meta.url))]);
}, 60_000);

/** Connects through the encrypted way, opens a session and sends a message. */
async function use(post: (text: string) => void, listen: (take: (text: string) => void) => void): Promise<void> {
  const daemon = await new FakeDaemon({ encrypted: "protected" }).start();
  try {
    daemon.agent("a");
    daemon.say("a", agentSays("hello"));
    const events: Event[] = [];
    let wake = () => {};
    listen((text) => {
      events.push(Event.parse(JSON.parse(text)));
      wake();
    });
    const until = async (test: (event: Event) => boolean) => {
      while (!events.some(test)) await new Promise<void>((resolve) => (wake = resolve));
    };
    await until((e) => e.type === "ready");
    post(JSON.stringify({ id: "1", do: "start", contract: CONTRACT }));
    post(JSON.stringify({ id: "2", do: "connect", clientId: "bundle", offer: daemon.offer }));
    await until((e) => e.type === "sessions" && e.current && e.view.rows[0]?.id === "a");
    post(JSON.stringify({ id: "3", do: "open", session: "a" }));
    await until((e) => e.type === "conversation" && e.state.sync === "live" && e.items[0]?.text === "hello");
    post(JSON.stringify({ id: "4", do: "send", session: "a", text: "grüezi" }));
    await until((e) => e.type === "result" && e.id === "4" && e.ok);
    await until((e) => e.type === "outbox" && e.messages.length === 0);
    expect(daemon.delivered).toEqual([{ agentId: "a", text: "grüezi", mode: "steer" }]);
  } finally {
    await daemon.stop();
  }
}

const ended = (child: ChildProcess) => new Promise((resolve) => (child.exitCode === null ? child.once("exit", resolve) : resolve(child.exitCode)));

it("works as a program, and ends with its input", async () => {
  const child = spawn(process.execPath, [join(dist, "session-core.cjs")], { stdio: ["pipe", "pipe", "inherit"] });
  try {
    await use(
      (text) => child.stdin.write(`${text}\n`),
      (take) => createInterface({ input: child.stdout }).on("line", take),
    );
    child.stdin.end();
    expect(await ended(child)).toBe(0);
  } finally {
    child.kill();
  }
});

it("contains the app core as a program, which opens the first module", async () => {
  const child = spawn(process.execPath, [join(dist, "app-core.cjs")], { stdio: ["pipe", "pipe", "inherit"] });
  try {
    const lines = createInterface({ input: child.stdout })[Symbol.asyncIterator]();
    const next = async () => JSON.parse((await lines.next()).value!);
    const say = (message: object) => child.stdin.write(`${JSON.stringify(message)}\n`);
    expect(await next()).toMatchObject({ type: "ready", contract: 1, sessions: CONTRACT });
    say({ id: "1", do: "start", contract: 1, platform: "windows" });
    expect(await next()).toEqual({ type: "result", id: "1", ok: true });
    say({ do: "interface", message: { id: "2", do: "attach", contract: 1 } });
    expect(await next()).toMatchObject({ type: "interface", message: { type: "shell", module: "dashboard" } });
    child.stdin.end();
    expect(await ended(child)).toBe(0);
  } finally {
    child.kill();
  }
});

it.skipIf(!chrome && !process.env.CI)("works in a page, within the page's own limits", async () => {
  const server = createServer((request, response) => {
    const name = request.url?.slice(1) ?? "";
    if (name !== "session-core.html" && name !== "session-core.js") return response.writeHead(404).end();
    response.writeHead(200, { "content-type": name.endsWith("js") ? "text/javascript" : "text/html" }).end(readFileSync(join(dist, name)));
  });
  await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
  const profile = mkdtempSync(join(tmpdir(), "session-core-"));
  const child = spawn(
    chrome!,
    ["--headless=new", "--remote-debugging-port=0", `--user-data-dir=${profile}`, "--no-first-run", "--disable-features=AutofillAiWalletPrivatePasses,AutofillAmbientAutofill", ...(process.env.CI ? ["--no-sandbox"] : []), "about:blank"],
    { stdio: ["ignore", "ignore", "pipe"] },
  );
  try {
    const browser = await new Promise<string>((resolve) =>
      createInterface({ input: child.stderr! }).on("line", (line) => {
        const found = /DevTools listening on (ws:\S+)/.exec(line);
        if (found) resolve(found[1]!);
      }),
    );
    const targets = (await (await fetch(`http://${new URL(browser).host}/json/list`)).json()) as { type: string; webSocketDebuggerUrl: string }[];
    const socket = new WebSocket(targets.find((t) => t.type === "page")!.webSocketDebuggerUrl);
    await new Promise((resolve) => socket.once("open", resolve));
    let ids = 0;
    const answered = new Map<number, () => void>();
    const call = (method: string, params: object = {}) =>
      new Promise<void>((resolve) => {
        answered.set(++ids, resolve);
        socket.send(JSON.stringify({ id: ids, method, params }));
      });
    let take = (_: string) => {};
    const problems: string[] = [];
    socket.on("message", (data) => {
      const { id, method, params } = JSON.parse(String(data));
      answered.get(id)?.();
      if (method === "Runtime.bindingCalled") take(params.payload);
      if (method === "Runtime.exceptionThrown") problems.push(JSON.stringify(params.exceptionDetails));
      if (method === "Log.entryAdded" && params.entry.level === "error") problems.push(params.entry.text);
    });
    await call("Runtime.enable");
    await call("Log.enable");
    await call("Page.enable");
    // The channel an app would give the page. A slow browser would open the page before it has the channel, so each
    // step waits for its answer.
    await call("Runtime.addBinding", { name: "toHost" });
    await call("Page.addScriptToEvaluateOnNewDocument", {
      source: "globalThis.aiHubHost = Object.assign(new EventTarget(), { postMessage: (text) => toHost(text) });",
    });
    await use(
      (text) => call("Runtime.evaluate", { expression: `aiHubHost.dispatchEvent(new MessageEvent("message", { data: ${JSON.stringify(text)} }))` }),
      (listener) => {
        take = listener;
        call("Page.navigate", { url: `http://127.0.0.1:${(server.address() as AddressInfo).port}/session-core.html` });
      },
    );
    expect(problems.filter((p) => !p.includes("404"))).toEqual([]);
    call("Browser.close");
    await ended(child);
  } finally {
    child.kill();
    server.close();
    rmSync(profile, { recursive: true, force: true, maxRetries: 10, retryDelay: 200 });
  }
}, 40_000);
