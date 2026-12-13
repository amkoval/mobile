import { createServer, type IncomingMessage, type Server } from "node:http";
import { timingSafeEqual } from "node:crypto";
import { McpServer } from "@modelcontextprotocol/sdk/server/mcp.js";
import { StreamableHTTPServerTransport } from "@modelcontextprotocol/sdk/server/streamableHttp.js";
import type { CallToolResult } from "@modelcontextprotocol/sdk/types.js";
import { z } from "zod";
import { ActionError, MEDIA_COMMANDS, PLAY_APPS, type Actions } from "./actions.ts";

type Outcome = { text: string; data: Record<string, unknown> };

async function answer(work: () => Promise<Outcome>): Promise<CallToolResult> {
  try {
    const { text, data } = await work();
    return { content: [{ type: "text", text }], structuredContent: data };
  } catch (error) {
    if (error instanceof ActionError) return { content: [{ type: "text", text: error.message }], isError: true };
    throw error;
  }
}

/** The phone's tools. The hub connector offers the same names and arguments and forwards to these. */
export function createPhoneMcpServer(actions: Actions): McpServer {
  const server = new McpServer({ name: "ai-hub-phone", version: "0.1.0" });

  server.registerTool(
    "phone_call",
    {
      title: "Call someone from the phone",
      description: "Starts a phone call on the requester's Android phone, to a number or to a contact found by name. Confirm the person with the user first.",
      inputSchema: {
        number: z.string().max(32).optional().describe("Phone number, such as +380501234567."),
        contact: z.string().max(100).optional().describe("Contact name, or part of it, as saved on the phone."),
      },
      annotations: { destructiveHint: true, idempotentHint: false, openWorldHint: true },
    },
    (input) => answer(() => actions.call(input)),
  );

  server.registerTool(
    "phone_play",
    {
      title: "Play a video or song on the phone",
      description:
        "Opens a YouTube video, a YouTube Music song, or any link on the phone. Prefer a direct video link; " +
        "with only a query, YouTube Music plays the best match and YouTube shows search results.",
      inputSchema: {
        url: z.string().url().max(2000).optional().describe("Link to open, such as https://youtu.be/<id>."),
        query: z.string().max(200).optional().describe("What to search for when there is no link."),
        app: z.enum(PLAY_APPS).optional().describe("youtube (default), youtube_music, or default for the phone's choice."),
      },
      annotations: { destructiveHint: false, idempotentHint: false, openWorldHint: true },
    },
    (input) => answer(() => actions.play(input)),
  );

  server.registerTool(
    "phone_media",
    {
      title: "Control media on the phone",
      description: "Play, pause, skip to the next or previous track in whatever app is playing on the phone.",
      inputSchema: { command: z.enum(MEDIA_COMMANDS) },
      annotations: { destructiveHint: false, idempotentHint: false, openWorldHint: false },
    },
    ({ command }) => answer(() => actions.media(command)),
  );

  server.registerTool(
    "phone_volume",
    {
      title: "Set the phone's media volume",
      description: "Sets the media volume as a percentage, 0 to 100.",
      inputSchema: { percent: z.number().min(0).max(100) },
      annotations: { destructiveHint: false, idempotentHint: true, openWorldHint: false },
    },
    ({ percent }) => answer(() => actions.volume(percent)),
  );

  server.registerTool(
    "phone_status",
    {
      title: "Check the phone",
      description: "Whether the phone answers, and its battery.",
      inputSchema: {},
      annotations: { readOnlyHint: true },
    },
    () => answer(() => actions.status()),
  );

  return server;
}

function bearerMatches(req: IncomingMessage, token: string): boolean {
  const header = req.headers.authorization ?? "";
  const given = Buffer.from(header.startsWith("Bearer ") ? header.slice(7) : "");
  const expected = Buffer.from(token);
  return given.length === expected.length && timingSafeEqual(given, expected);
}

async function readJson(req: IncomingMessage, limit = 64 * 1024): Promise<unknown> {
  let size = 0;
  const chunks: Buffer[] = [];
  for await (const chunk of req) {
    size += (chunk as Buffer).length;
    if (size > limit) throw new Error("too large");
    chunks.push(chunk as Buffer);
  }
  return JSON.parse(Buffer.concat(chunks).toString("utf8"));
}

/** Stateless Streamable HTTP at /mcp behind a shared bearer token; /healthz is open. */
export function createPhoneHttpServer(actions: Actions, token: string): Server {
  if (token.length < 24) throw new Error("The phone token must have at least 24 characters.");
  return createServer(async (req, res) => {
    const path = new URL(req.url ?? "/", "http://phone").pathname;
    if (path === "/healthz" && req.method === "GET") {
      res.writeHead(200, { "Content-Type": "application/json" }).end('{"ok":true}');
      return;
    }
    if (path !== "/mcp") {
      res.writeHead(404).end();
      return;
    }
    if (!bearerMatches(req, token)) {
      res.writeHead(401, { "Content-Type": "application/json" }).end('{"error":"invalid_token"}');
      return;
    }
    if (req.method !== "POST") {
      res.writeHead(405, { Allow: "POST" }).end();
      return;
    }
    let body: unknown;
    try {
      body = await readJson(req);
    } catch {
      res.writeHead(400).end();
      return;
    }
    const server = createPhoneMcpServer(actions);
    const transport = new StreamableHTTPServerTransport({ sessionIdGenerator: undefined, enableJsonResponse: true });
    res.on("close", () => {
      void transport.close();
      void server.close();
    });
    try {
      await server.connect(transport);
      await transport.handleRequest(req, res, body);
    } catch (error) {
      console.error("mcp request failed:", error instanceof Error ? error.message : error);
      if (!res.headersSent) res.writeHead(500).end();
    }
  });
}
