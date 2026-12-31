// The only place that knows how the hub writes folders, hosts, what waits and its refusals: versions 1.27 and 1.28 of its
// contract. When that changes, change this file and the fake in test/fake-hub.ts. Fields not read here may come and go.
import * as z from "zod";
import { AppProblem, type AppProblemCode, type HubAnswer, type HubCall, type Refusal } from "../../contract.ts";

const Folder = z.object({
  id: z.string(),
  name: z.string(),
  parent: z.string().nullable(),
  labels: z.array(z.string()).default([]),
  directories: z.record(z.string(), z.string().nullable()).default({}),
  order: z.number().default(0),
  rev: z.number().int(),
  updated_at: z.string().default(""),
});
const Folders = z.object({ folders: z.array(Folder), moved: z.record(z.string(), z.string().nullable()).default({}), max: z.number().int().default(500) });
export type HubFolder = z.infer<typeof Folder>;
export type HubFolders = z.infer<typeof Folders>;

const Hosts = z.object({
  hosts: z.array(
    z.object({
      server_id: z.string(),
      name: z.string().nullish(),
      state: z.string(),
      problem: z.string().nullish(),
      last_seen: z.string().nullish(),
      functions: z.array(z.string()).nullish(),
    }),
  ),
});
export type HubHosts = z.infer<typeof Hosts>["hosts"];

/** Null: not known. Not there: the hub is older than 1.28 and knows one computer only. */
const server = z.string().nullable().optional();
const Item = z.object({
  id: z.string(),
  kind: z.string(),
  kind_label: z.string(),
  reason: z.string(),
  opened_at: z.string().nullable(),
  agent_id: z.string().nullable(),
  server_id: server,
  open: z.object({ where: z.string(), id: z.string(), request_id: z.string().nullish() }),
});
export type HubItem = z.infer<typeof Item>;
const Waiting = z.object({
  stale: z.boolean(),
  hosts: z.array(z.object({ server_id: z.string(), stale: z.boolean() })).optional(),
  agents: z.array(z.object({ server_id: server, agent_id: z.string(), title: z.string().nullable(), root: z.string().nullish(), items: z.array(Item) })),
  no_agent: z.array(Item),
});
export type HubWaiting = z.infer<typeof Waiting>;

const time = z.string().nullable();
const AgentSchedule = z.object({
  id: z.string(),
  name: z.string().nullable(),
  status: z.enum(["active", "paused", "finished"]),
  does: z.enum(["wakes", "starts"]),
  agent_id: z.string().nullable(),
  cadence: z.union([z.object({ every_ms: z.number() }), z.object({ cron: z.string(), timezone: z.string().nullish() })]),
  next_run_at: time,
  last_run_at: time,
  expires_at: time,
  max_runs: z.number().int().nullable(),
  /** Goes back as it came. */
  check: z.string(),
  /** Only in the list: the beginning of its prompt. */
  preview: z.string().nullish(),
  /** Only in the reading of one. */
  prompt: z.string().nullish(),
});
export type AgentSchedule = z.infer<typeof AgentSchedule>;
const AgentRun = z.object({
  id: z.string(),
  started_at: z.string(),
  ended_at: time,
  status: z.enum(["running", "succeeded", "failed"]),
  agent_id: z.string().nullable(),
  text: z.string().nullable(),
});
export type AgentRun = z.infer<typeof AgentRun>;
const AgentSchedules = z.object({ server_id: z.string(), at: z.string(), schedules: z.array(AgentSchedule) });
const OneAgentSchedule = z.object({ schedule: AgentSchedule, runs: z.array(AgentRun) });
/** The hub gives no more of them, so there can be older ones. */
export const RUNS_GIVEN = 20;

/** Of the calls whose refusals have codes for a reading too. */
function readCoded<T extends z.ZodType>(schema: T, answer: HubAnswer): z.infer<T> {
  if (answer.status === 200) return read(schema, answer);
  const code = refusedWith(answer);
  // Nothing is done by a reading.
  throw new AppProblem(code === "no_answer" ? "server_offline" : code);
}
export const readAgentSchedules = (answer: HubAnswer) => readCoded(AgentSchedules, answer);
export const readAgentSchedule = (answer: HubAnswer) => readCoded(OneAgentSchedule, answer);
export const readActed = (answer: HubAnswer): AgentSchedule => {
  const { success, data } = z.object({ schedule: AgentSchedule }).safeParse(changed(answer));
  if (!success) throw new AppProblem("bad_answer", "The hub's answer has another form.");
  return data.schedule;
};

const Inbox = z.object({ waiting: z.array(z.object({ kind: z.string(), id: z.string(), request_id: z.string().nullish(), check: z.string() })) });
/** The `check` of a request for a permission; one of Claude Code has no `request`. Undefined: it does not wait there any more. */
export const readCheck = (answer: HubAnswer, id: string, request: string | null): string | undefined =>
  read(Inbox, answer).waiting.find((w) => w.id === id && (request === null ? w.kind === "claude_code" : w.kind === "permission" && w.request_id === request))?.check;

/** Null: this hub is too old to know its hosts. */
export const readHosts = (answer: HubAnswer): HubHosts | null => (answer.status === 404 ? null : read(Hosts, answer).hosts);
export const readFolders = (answer: HubAnswer): HubFolders => read(Folders, answer);
export const readWaiting = (answer: HubAnswer): HubWaiting => read(Waiting, answer);

export function read<T extends z.ZodType>(schema: T, { status, body }: HubAnswer): z.infer<T> {
  if (status !== 200) throw new AppProblem(plainCode(status));
  const { success, data } = schema.safeParse(body);
  // Not a part of it: what is left out could be the one that waits.
  if (!success) throw new AppProblem("bad_answer", "The hub's answer has another form.");
  return data;
}

const plainCode = (status: number): AppProblemCode => (status === 404 ? "not_known" : status >= 500 ? "unreachable" : "refused");

const REFUSALS: readonly string[] = [
  "invalid", "folder_unknown", "parent_unknown", "agent_unknown", "folder_deleted", "parent_deleted", "stale", "name_taken", "cycle", "too_many", "too_large",
  "agent_child", "agent_internal", "server_not_supported", "not_supported", "server_offline", "no_answer", "failed",
  "schedule_changed", "schedule_finished", "already_running", "agent_busy", "list_behind", "not_allowed", "no_longer_open",
  "signature_invalid", "clock_wrong", "source_unconfirmed", "source_expired", "source_blocked", "source_suspended", "source_unknown", "needs_fingerprint",
  "phone_needs_update", "another_request_open", "too_late", "list_changed",
] satisfies AppProblemCode[];
/** What the app has another word for. */
const OTHERS: Record<string, AppProblemCode> = { schedule_unknown: "not_found", request_unknown: "no_longer_open", request_id_used: "failed" };

const Refused = z.object({
  code: z.string().optional().catch(undefined),
  error: z.string().optional().catch(undefined),
  folder: Folder.optional().catch(undefined),
  moved_to: z.string().nullable().optional().catch(undefined),
  names: z.array(z.string()).optional().catch(undefined),
  retry_after_s: z.number().optional().catch(undefined),
});

function refusedWith({ status, body }: HubAnswer): AppProblemCode {
  const { code, retry_after_s } = Refused.safeParse(body).data ?? {};
  // The same code says that there are too many folders.
  if (code === "too_many" && retry_after_s !== undefined) return "too_often";
  if (code !== undefined) return REFUSALS.includes(code) ? (code as AppProblemCode) : (OTHERS[code] ?? "refused");
  if ((body as { ok?: unknown } | null)?.ok === false) return "refused";
  // The computer has up to 45 seconds; when what is in between gives up first, it can still have been done.
  return status === 504 ? "no_answer" : status === 200 ? "bad_answer" : plainCode(status);
}

/** The answers for confirmed sources and new agents have no `ok`; their refusals are those of a change. */
export function readSigned<T extends z.ZodType>(schema: T, answer: HubAnswer): z.infer<T> {
  if (answer.status !== 200 && answer.status !== 202) changed(answer);
  const { success, data } = schema.safeParse(answer.body);
  if (!success) throw new AppProblem("bad_answer", "The hub's answer has another form.");
  return data;
}

/** After how many milliseconds the hub takes it again. */
export const waitOf = ({ body }: HubAnswer): number => (Refused.safeParse(body).data?.retry_after_s ?? 0) * 1000;

/** What a change gave; a refusal is thrown with all the hub said of it. */
export function changed({ status, body }: HubAnswer): unknown {
  const given = z.object({ ok: z.boolean().optional().catch(undefined) }).safeParse(body).data;
  if (status === 200 && given?.ok) return body;
  const { error, folder, moved_to, names } = Refused.safeParse(body).data ?? {};
  const refusal: Refusal = {
    ...(error ? { reason: error } : {}),
    ...(folder ? { folder: { id: folder.id, name: folder.name, parent: folder.parent, rev: folder.rev, labels: folder.labels, directories: directoriesOf(folder), updatedAt: folder.updated_at } } : {}),
    ...(moved_to !== undefined ? { movedTo: moved_to } : {}),
    ...(names ? { names } : {}),
  };
  throw new AppProblem(refusedWith({ status, body }), "The hub refused it.", Object.keys(refusal).length > 0 ? refusal : undefined);
}

export const codeOf = (error: unknown): AppProblemCode => (error instanceof AppProblem ? error.code : "failed");
/** After these it may have been done. */
export const isUnsure = (error: unknown): boolean => ["no_answer", "unreachable", "bad_answer"].includes(codeOf(error));
/** The hub does a request only once. The same one again, after this time, tells what became of it. */
export const AGAIN = 2_000;

const Archived = z.object({
  archived: z.array(z.object({ id: z.string() })).default([]),
  refused: z.array(z.object({ id: z.string(), reason: z.string() })).default([]),
});

/** The hub answers this one with ok also when it refused the agent. */
export function archived(body: unknown, agent: string): void {
  const { data } = Archived.safeParse(body);
  if (data?.archived.some((a) => a.id === agent)) return;
  const reason = data?.refused.find((a) => a.id === agent)?.reason;
  if (reason === undefined) throw new AppProblem("bad_answer", "The hub does not say what became of the agent.");
  throw new AppProblem("refused", "The hub refused it.", { reason });
}

export const directoriesOf = (folder: HubFolder) =>
  Object.entries(folder.directories).flatMap(([server, path]) => (path === null ? [] : [{ server, path }]));

const Made = z.object({ folder: Folder });
const Deleted = z.object({ folder: Folder.extend({ moved_to: z.string().nullable().default(null) }), subfolders: z.array(Folder).default([]) });

/** The folders after a change, without waiting until they are read again. An answer in another form changes nothing here. */
export function applied(before: HubFolders, call: HubCall["do"], body: unknown): HubFolders {
  if (call === "folder_delete") {
    const { data } = Deleted.safeParse(body);
    if (!data) return before;
    const { id, moved_to } = data.folder;
    const next = new Map(before.folders.filter((f) => f.id !== id).map((f) => [f.id, f]));
    for (const folder of data.subfolders) next.set(folder.id, folder);
    const moved = Object.fromEntries(Object.entries(before.moved).map(([old, to]) => [old, to === id ? moved_to : to]));
    return { ...before, folders: [...next.values()], moved: { ...moved, [id]: moved_to } };
  }
  const { data } = Made.safeParse(body);
  return data ? { ...before, folders: [...before.folders.filter((f) => f.id !== data.folder.id), data.folder] } : before;
}

export const idOf = (body: unknown): string | undefined => Made.safeParse(body).data?.folder.id;
