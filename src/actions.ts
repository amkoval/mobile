import { execFile } from "node:child_process";

/** Runs one program with arguments, never through a shell. */
export type Runner = (file: string, args: readonly string[], timeoutMs?: number) => Promise<{ stdout: string; stderr: string }>;

export const execRunner: Runner = (file, args, timeoutMs = 15_000) =>
  new Promise((resolve, reject) => {
    execFile(file, [...args], { timeout: timeoutMs, maxBuffer: 4 * 1024 * 1024 }, (error, stdout, stderr) => {
      if (error) {
        const detail = String(stderr || stdout || "").trim().slice(0, 500);
        reject(new ActionError(`${file} failed: ${detail || error.message}`));
      } else resolve({ stdout: String(stdout), stderr: String(stderr) });
    });
  });

/** A failure the chat app should show to the user. */
export class ActionError extends Error {}

export const MEDIA_COMMANDS = ["play", "pause", "play_pause", "next", "previous", "stop"] as const;
export type MediaCommand = (typeof MEDIA_COMMANDS)[number];

export const PLAY_APPS = ["youtube", "youtube_music", "default"] as const;
export type PlayApp = (typeof PLAY_APPS)[number];

const PACKAGES: Record<Exclude<PlayApp, "default">, string> = {
  youtube: "com.google.android.youtube",
  youtube_music: "com.google.android.apps.youtube.music",
};

/** Tasker profile "Intent Received" with this action runs the media command in %command. */
export const TASKER_ACTION = "ai.hub.phone.MEDIA";

export interface ActionOptions {
  run: Runner;
  /** tasker: broadcast to a Tasker profile (default). shizuku: rish runs cmd media_session. */
  media: "tasker" | "shizuku";
  /** Path or name of Shizuku's rish. */
  rish: string;
}

const PHONE_NUMBER = /^\+?[0-9*#]{3,20}$/;

export interface Contact {
  name: string;
  number: string;
}

function digits(number: string): string {
  return number.replace(/[\s().-]/g, "");
}

function parseJson<T>(text: string, what: string): T {
  try {
    return JSON.parse(text) as T;
  } catch {
    throw new ActionError(`${what} returned no JSON; is the Termux:API app installed and allowed?`);
  }
}

export function createActions(options: ActionOptions) {
  const { run } = options;

  /** Contacts whose name contains every word of the query, case ignored, one per distinct number. */
  async function findContacts(query: string): Promise<Contact[]> {
    const { stdout } = await run("termux-contact-list", []);
    const all = parseJson<Contact[]>(stdout, "termux-contact-list");
    const words = query.toLowerCase().split(/\s+/).filter(Boolean);
    const seen = new Set<string>();
    const found: Contact[] = [];
    for (const c of all) {
      const name = String(c.name ?? "").toLowerCase();
      if (!words.every((w) => name.includes(w))) continue;
      const key = `${c.name}|${digits(String(c.number ?? ""))}`;
      if (seen.has(key)) continue;
      seen.add(key);
      found.push({ name: c.name, number: c.number });
    }
    // An exact name match wins over partial ones, such as "Anna" over "Anna Maria".
    const exact = found.filter((c) => c.name.toLowerCase() === query.trim().toLowerCase());
    return exact.length > 0 ? exact : found;
  }

  async function call(input: { number?: string; contact?: string }) {
    let number = input.number ? digits(input.number) : undefined;
    let name: string | undefined;
    if (!number) {
      if (!input.contact) throw new ActionError("Give a phone number or a contact name.");
      const matches = await findContacts(input.contact);
      const numbers = new Set(matches.map((m) => digits(m.number)));
      if (matches.length === 0) throw new ActionError(`No contact matches "${input.contact}".`);
      if (numbers.size > 1) {
        const list = matches.slice(0, 10).map((m) => `${m.name}: ${m.number}`).join("; ");
        throw new ActionError(`Several contacts match "${input.contact}": ${list}. Ask which one and call again with the number.`);
      }
      name = matches[0]!.name;
      number = digits(matches[0]!.number);
    }
    if (!PHONE_NUMBER.test(number)) throw new ActionError(`"${number}" is not a phone number.`);
    await run("termux-telephony-call", [number]);
    return { text: `Calling ${name ? `${name} (${number})` : number}.`, data: { number, contact: name ?? null } };
  }

  async function startActivity(args: string[]) {
    const { stdout, stderr } = await run("am", ["start", ...args]);
    const out = `${stdout}\n${stderr}`;
    // am prints errors but may still exit 0.
    const error = /^Error.*$/m.exec(out);
    if (error) throw new ActionError(`Android refused to open it: ${error[0]}`);
  }

  async function play(input: { url?: string; query?: string; app?: PlayApp }) {
    const app = input.app ?? "youtube";
    if (input.url) {
      let url: URL;
      try {
        url = new URL(input.url);
      } catch {
        throw new ActionError(`"${input.url}" is not a link.`);
      }
      if (url.protocol !== "https:" && url.protocol !== "http:") throw new ActionError("Only http and https links can be opened.");
      const pkg = app === "default" ? [] : ["-p", PACKAGES[app]];
      await startActivity(["-a", "android.intent.action.VIEW", "-d", url.href, ...pkg]);
      return { text: `Opened ${url.href}.`, data: { url: url.href, app } };
    }
    if (!input.query) throw new ActionError("Give a link or a search query.");
    if (app === "youtube_music") {
      // Plays the best match right away, as voice assistants do.
      await startActivity(["-a", "android.media.action.MEDIA_PLAY_FROM_SEARCH", "-e", "query", input.query, "-p", PACKAGES.youtube_music]);
      return { text: `Playing "${input.query}" in YouTube Music.`, data: { query: input.query, app } };
    }
    const url = `https://www.youtube.com/results?search_query=${encodeURIComponent(input.query)}`;
    const pkg = app === "default" ? [] : ["-p", PACKAGES.youtube];
    await startActivity(["-a", "android.intent.action.VIEW", "-d", url, ...pkg]);
    return { text: `Opened YouTube search for "${input.query}". For a specific video, pass its link instead.`, data: { url, app } };
  }

  async function media(command: MediaCommand) {
    if (options.media === "tasker") {
      await run("am", ["broadcast", "-a", TASKER_ACTION, "-e", "command", command]);
      return { text: `Sent ${command} to the media player.`, data: { command, via: "tasker" } };
    }
    const key = command === "play_pause" ? "play-pause" : command;
    await run(options.rish, ["-c", `cmd media_session dispatch ${key}`]);
    return { text: `Sent ${command} to the media player.`, data: { command, via: "shizuku" } };
  }

  async function volume(percent: number) {
    const { stdout } = await run("termux-volume", []);
    const streams = parseJson<{ stream: string; volume: number; max_volume: number }[]>(stdout, "termux-volume");
    const music = streams.find((s) => s.stream === "music");
    if (!music) throw new ActionError("termux-volume shows no music stream.");
    const level = Math.round((Math.min(100, Math.max(0, percent)) / 100) * music.max_volume);
    await run("termux-volume", ["music", String(level)]);
    return { text: `Media volume set to ${level} of ${music.max_volume}.`, data: { level, max: music.max_volume } };
  }

  async function status() {
    const { stdout } = await run("termux-battery-status", []);
    const battery = parseJson<{ percentage?: number; status?: string; plugged?: string }>(stdout, "termux-battery-status");
    return {
      text: `Phone is online, battery ${battery.percentage ?? "?"}% (${battery.status ?? "unknown"}).`,
      data: { online: true, battery: battery.percentage ?? null, charging: battery.status ?? null, media: options.media },
    };
  }

  return { call, play, media, volume, status, findContacts };
}

export type Actions = ReturnType<typeof createActions>;
