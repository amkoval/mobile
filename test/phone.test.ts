import type { AddressInfo } from "node:net";
import type { Server } from "node:http";
import { afterAll, beforeAll, beforeEach, describe, expect, it } from "vitest";
import { Client } from "@modelcontextprotocol/sdk/client/index.js";
import { StreamableHTTPClientTransport } from "@modelcontextprotocol/sdk/client/streamableHttp.js";
import { createActions, TASKER_ACTION, type Runner } from "../src/actions.ts";
import { createPhoneHttpServer } from "../src/server.ts";

const TOKEN = "phone-token-0123456789abcdef";

/** A fake Termux: records every command and answers the termux-api ones. */
function fakeTermux() {
  const calls: string[][] = [];
  const outputs: Record<string, string> = {
    "termux-contact-list": JSON.stringify([
      { name: "Anna", number: "+380 50 111 2233" },
      { name: "Anna Maria", number: "+380501114455" },
      { name: "Bohdan Shevchenko", number: "+380671234567" },
      { name: "Bohdan Shevchenko", number: "+38 067 123 4567" },
      { name: "Oleh Work", number: "+380930000001" },
      { name: "Oleh Home", number: "+380930000002" },
    ]),
    "termux-volume": JSON.stringify([{ stream: "music", volume: 3, max_volume: 15 }]),
    "termux-battery-status": JSON.stringify({ percentage: 81, status: "CHARGING" }),
  };
  const run: Runner = async (file, args) => {
    calls.push([file, ...args]);
    if (file === "am" && args.some((a) => a.includes("broken.example"))) return { stdout: "Error: Activity not started, unable to resolve Intent", stderr: "" };
    return { stdout: args.length === 0 ? (outputs[file] ?? "") : "", stderr: "" };
  };
  return { run, calls };
}

function text(result: unknown): string {
  return ((result as { content: { text: string }[] }).content[0]!).text;
}

describe("phone server", () => {
  let server: Server;
  let url: URL;
  let client: Client;
  const termux = fakeTermux();

  beforeAll(async () => {
    server = createPhoneHttpServer(createActions({ run: termux.run, media: "tasker", rish: "rish" }), TOKEN);
    await new Promise<void>((r) => server.listen(0, "127.0.0.1", () => r()));
    url = new URL(`http://127.0.0.1:${(server.address() as AddressInfo).port}/mcp`);
    client = new Client({ name: "test", version: "0" });
    await client.connect(new StreamableHTTPClientTransport(url, { requestInit: { headers: { Authorization: `Bearer ${TOKEN}` } } }));
  });

  afterAll(async () => {
    await client?.close();
    await new Promise((r) => server.close(r));
  });

  beforeEach(() => {
    termux.calls.length = 0;
  });

  it("refuses requests without the token", async () => {
    const res = await fetch(url, { method: "POST", headers: { "Content-Type": "application/json", Authorization: "Bearer wrong" }, body: "{}" });
    expect(res.status).toBe(401);
    const health = await fetch(new URL("/healthz", url));
    expect(health.status).toBe(200);
  });

  it("lists the five phone tools", async () => {
    const { tools } = await client.listTools();
    expect(tools.map((t) => t.name).sort()).toEqual(["phone_call", "phone_media", "phone_play", "phone_status", "phone_volume"]);
  });

  it("calls a number", async () => {
    const result = await client.callTool({ name: "phone_call", arguments: { number: "+380 (50) 123-45-67" } });
    expect(result.isError).toBeFalsy();
    expect(termux.calls).toEqual([["termux-telephony-call", "+380501234567"]]);
  });

  it("calls a contact by name, exact match first, duplicates merged", async () => {
    await client.callTool({ name: "phone_call", arguments: { contact: "anna" } });
    expect(termux.calls.at(-1)).toEqual(["termux-telephony-call", "+380501112233"]);
    await client.callTool({ name: "phone_call", arguments: { contact: "bohdan" } });
    expect(termux.calls.at(-1)).toEqual(["termux-telephony-call", "+380671234567"]);
  });

  it("asks which one when several contacts match", async () => {
    const result = await client.callTool({ name: "phone_call", arguments: { contact: "oleh" } });
    expect(result.isError).toBe(true);
    expect(text(result)).toContain("Oleh Work");
    expect(termux.calls.some((c) => c[0] === "termux-telephony-call")).toBe(false);
  });

  it("refuses a number that is not one", async () => {
    const result = await client.callTool({ name: "phone_call", arguments: { number: "12; rm -rf" } });
    expect(result.isError).toBe(true);
    expect(termux.calls).toEqual([]);
  });

  it("opens a YouTube link in the YouTube app", async () => {
    await client.callTool({ name: "phone_play", arguments: { url: "https://youtu.be/dQw4w9WgXcQ" } });
    expect(termux.calls).toEqual([["am", "start", "-a", "android.intent.action.VIEW", "-d", "https://youtu.be/dQw4w9WgXcQ", "-p", "com.google.android.youtube"]]);
  });

  it("plays a song from a query in YouTube Music", async () => {
    await client.callTool({ name: "phone_play", arguments: { query: "Okean Elzy", app: "youtube_music" } });
    expect(termux.calls).toEqual([["am", "start", "-a", "android.media.action.MEDIA_PLAY_FROM_SEARCH", "-e", "query", "Okean Elzy", "-p", "com.google.android.apps.youtube.music"]]);
  });

  it("reports an intent Android refused", async () => {
    const result = await client.callTool({ name: "phone_play", arguments: { url: "https://broken.example/x", app: "default" } });
    expect(result.isError).toBe(true);
    expect(text(result)).toContain("unable to resolve");
  });

  it("refuses a non-web link", async () => {
    const result = await client.callTool({ name: "phone_play", arguments: { url: "file:///sdcard/x" } });
    expect(result.isError).toBe(true);
    expect(termux.calls).toEqual([]);
  });

  it("skips a song through Tasker", async () => {
    await client.callTool({ name: "phone_media", arguments: { command: "next" } });
    expect(termux.calls).toEqual([["am", "broadcast", "-a", TASKER_ACTION, "-e", "command", "next"]]);
  });

  it("sets the volume as a share of the stream's maximum", async () => {
    await client.callTool({ name: "phone_volume", arguments: { percent: 40 } });
    expect(termux.calls.at(-1)).toEqual(["termux-volume", "music", "6"]);
  });

  it("reports status", async () => {
    const result = await client.callTool({ name: "phone_status", arguments: {} });
    expect(result.structuredContent).toMatchObject({ online: true, battery: 81 });
  });
});

describe("media through Shizuku", () => {
  it("runs cmd media_session through rish", async () => {
    const termux = fakeTermux();
    const actions = createActions({ run: termux.run, media: "shizuku", rish: "/data/data/com.termux/files/usr/bin/rish" });
    await actions.media("play_pause");
    expect(termux.calls).toEqual([["/data/data/com.termux/files/usr/bin/rish", "-c", "cmd media_session dispatch play-pause"]]);
  });
});
