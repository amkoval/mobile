// The only place that knows how the hub writes the objectives: GET /phone/objectives, version 1.28 of its contract, with
// or without `?asks=1`. When that changes, change this file and the fake in test/app/objectives.ts, and nothing else.
// Fields not read here may come and go; of what is read, a word that is not known gets no meaning made up for it.
import * as z from "zod";
import { AppProblem, type Ask } from "../../contract.ts";
import { pathOf } from "../../module.ts";
import type { Objective, State, Who } from "./contract.ts";

const Item = z.object({
  kind: z.string(),
  kind_label: z.string(),
  reason: z.string(),
  opened_at: z.string().nullish(),
  agent_id: z.string().nullable(),
  server_id: z.string().nullish(),
  open: z.discriminatedUnion("where", [
    z.object({ where: z.literal("inbox"), id: z.string(), request_id: z.string().nullable() }),
    z.object({ where: z.literal("item"), id: z.string() }),
    z.object({ where: z.literal("agent"), id: z.string(), request_id: z.string().nullable() }),
  ]),
});
const Hub = z.object({
  at: z.string().nullable(),
  stale: z.boolean(),
  objectives_known: z.boolean(),
  objectives_from: z.object({ committed_at: z.string() }).nullable(),
  objectives: z.array(
    z.object({
      path: z.string(),
      title: z.string(),
      state: z.string(),
      next: z.string().nullable(),
      acting: z.object({ code: z.enum(["you", "agent", "outside"]) }).nullable(),
      items: z.array(Item),
      outside: z.array(Item),
      sessions: z.array(
        z.object({
          server_id: z.string().nullish(),
          id: z.string(),
          title: z.string().nullable(),
          state: z.string(),
          last_activity_at: z.string().nullable(),
          children: z.number().int(),
          children_running: z.number().int(),
        }),
      ),
      main: z
        .object({ state: z.string(), why: z.string().nullable(), checked: z.boolean(), agent_id: z.string().nullable(), agent: z.object({ title: z.string().nullable() }).nullable() })
        .nullable(),
    }),
  ),
  unlinked: z.array(Item),
});

export interface Read {
  at: string | null;
  stale: boolean;
  /** False: `objectives` is empty because nobody has read them, not because there are none. */
  known: boolean;
  committedAt: string | null;
  objectives: Objective[];
  unlinked: Objective["waiting"];
}

export const STATES: Record<State, string> = { active: "Active", planned: "Planned", implemented: "Implemented", cancelled: "Cancelled", unknown: "Unknown" };
export const WHO: Record<Who, string> = { you: "Waiting for you", agent: "Agent working", outside: "Waiting on something else", none: "Nobody has to act" };
const KINDS = ["permission", "claude_code", "question", "message", "decision", "sign_in", "check", "outside"] as const;
const MAIN = { assigned: "Assigned", unassigned: "Unassigned", unavailable: "Unavailable" };
const WHY = { gone: "Archived or deleted. Choose another main agent.", error: "It failed. Look at its session, or choose another main agent." };
const SESSION = { running: "Running", idle: "Idle", closed: "Closed", error: "Failed", unknown: "Unknown" };

const has = <T extends object>(texts: T, code: string): code is Extract<keyof T, string> => Object.hasOwn(texts, code);
const label = <C extends string>(texts: Record<C, string>, code: C) => ({ code, label: texts[code] });

export function readObjectives(answer: unknown): Read {
  const { success, data } = Hub.safeParse(answer);
  // Not a part of it: an item that is left out could be the one that waits.
  if (!success) throw new AppProblem("bad_answer", "The objectives have another form.");
  const waiting = (items: z.infer<typeof Item>[], sessions: { id: string; title: string | null }[] = []) =>
    items.map(({ kind, kind_label, reason, opened_at, agent_id, server_id, open }) => ({
      id: open.where === "item" ? pathOf(open.where, open.id) : pathOf(open.where, open.id, ...(open.request_id === null ? [] : [open.request_id])),
      kind: { code: KINDS.find((k) => k === kind) ?? ("other" as const), label: kind_label },
      reason,
      session: agent_id === null ? null : pathOf("sessions", agent_id),
      since: opened_at ?? null,
      server: server_id ?? null,
      agent: agent_id,
      title: sessions.find((s) => s.id === agent_id)?.title ?? null,
      request: open.where === "item" ? null : open.request_id,
    }));
  return {
    at: data.at,
    stale: data.stale,
    known: data.objectives_known,
    committedAt: data.objectives_from?.committed_at ?? null,
    unlinked: waiting(data.unlinked),
    objectives: data.objectives.map((o) => {
      return {
        id: o.path,
        title: o.title,
        path: pathOf("dashboard", o.path),
        folder: `objectives/${o.path}`,
        state: label(STATES, has(STATES, o.state) ? o.state : "unknown"),
        next: o.next?.trim() || null,
        who: label(WHO, o.acting?.code ?? "none"),
        waiting: waiting(o.items, o.sessions),
        outside: waiting(o.outside, o.sessions),
        sessions: o.sessions.map((a) => ({
          title: a.title ?? "Without a title",
          state: label(SESSION, has(SESSION, a.state) ? a.state : "unknown"),
          path: pathOf("sessions", a.id),
          server: a.server_id ?? null,
          activeAt: a.last_activity_at,
          children: { total: a.children, running: a.children_running },
        })),
        main: o.main && {
          // A word that is not known is no promise that the agent can be reached.
          state: label(MAIN, has(MAIN, o.main.state) ? o.main.state : "unavailable"),
          checked: o.main.checked,
          title: o.main.agent?.title ?? null,
          why: o.main.why && has(WHY, o.main.why) ? label(WHY, o.main.why) : null,
          // One that failed can still be read; one that is gone cannot.
          path: (o.main.state === "assigned" || o.main.why === "error") && o.main.agent_id ? pathOf("sessions", o.main.agent_id) : null,
        },
        coordinator: pathOf("sessions", "coordinator"),
      };
    }),
  };
}

/**
 * What an item's id names, for the host. The place is part of the id, since two places can use the same one. Null: a
 * request in an agent, for which the host has no window. It is answered in the conversation.
 */
export function aboutOf(item: string): Extract<Ask, { service: "review" }>["about"] | null {
  const [where, id, requestId] = item.split("/").map(decodeURIComponent);
  if (where === "agent") return null;
  return where === "item" ? { where, id: id! } : { where: "inbox", id: id!, requestId: requestId ?? null };
}
