import { type GroupBy, type Group, type Row, type Session, SessionState, type View, type ViewOptions } from "./contract.ts";
import { SYSTEM_LABELS, sameLabel } from "./labels.ts";

type Child = Row["children"][number];

export function buildView(all: readonly Session[], options: ViewOptions = {}, drafts: ReadonlySet<string> = new Set()): View {
  const words = (options.text ?? "").toLowerCase().split(/\s+/).filter(Boolean);
  const { top, children } = family(all);
  // A search finds the sessions that are otherwise only counted at the one that started them.
  const own = words.length > 0 ? all.filter((s) => !s.internal) : top;

  const shown = own.filter((s) => passes(s, options, words)).sort(order(options.sort ?? "activity"));
  const waiting = shown
    .filter((s) => s.waiting)
    .sort((a, b) => (a.waitingSince ?? "").localeCompare(b.waitingSince ?? "") || a.id.localeCompare(b.id));
  const groupBy = options.groupBy ?? "label";
  // In a flat list, and by state, a waiting session would only be repeated right below.
  const rest = groupBy === "none" || groupBy === "state" ? shown.filter((s) => !s.waiting) : shown;
  const groups = grouped(rest, groupBy);
  const first = options.first ?? [];
  const rank = (g: Group) => (first.includes(g.key) ? first.indexOf(g.key) : first.length);
  groups.sort((a, b) => rank(a) - rank(b));
  if (waiting.length > 0) groups.unshift(group("waiting", "waiting", null, waiting));
  for (const each of groups) each.folded = options.folded?.includes(each.key) === true;
  return {
    options,
    rows: shown.map((s) => toRow(s, words.length > 0 ? [] : (children.get(s.id) ?? []), drafts)),
    groups,
    total: top.length,
    choices: choices(top),
  };
}

/** One session as a row, whatever the list shows. */
export function rowOf(all: readonly Session[], id: string, drafts: ReadonlySet<string>): Row | null {
  const session = all.find((s) => s.id === id);
  return session ? toRow(session, family(all).children.get(id) ?? [], drafts) : null;
}

const toRow = (session: Session, children: Child[], drafts: ReadonlySet<string>): Row => ({
  ...session,
  children,
  draft: drafts.has(session.id),
});

/** A session started by another one belongs to that one, unless it has a reason for a row of its own. */
function family(all: readonly Session[]): { top: Session[]; children: Map<string, Child[]> } {
  const visible = all.filter((s) => !s.internal);
  const known = new Set(visible.map((s) => s.id));
  const top: Session[] = [];
  const children = new Map<string, Child[]>();
  for (const session of visible) {
    if (session.parent && known.has(session.parent) && !session.waiting && session.labels.length === 0) {
      const { id, title, state } = session;
      children.set(session.parent, [...(children.get(session.parent) ?? []), { id, title, state }]);
    } else top.push(session);
  }
  return { top, children };
}

function choices(sessions: Session[]): View["choices"] {
  const labels = new Map<string, { label: string; count: number }>();
  const workspaces = new Map<string, { id: string; name: string; count: number }>();
  for (const { labels: own, workspace } of sessions) {
    for (const label of own) {
      const key = label.toLowerCase();
      labels.set(key, { label: labels.get(key)?.label ?? label, count: (labels.get(key)?.count ?? 0) + 1 });
    }
    if (workspace) workspaces.set(workspace.id, { ...workspace, count: (workspaces.get(workspace.id)?.count ?? 0) + 1 });
  }
  return {
    labels: [...labels.values()].sort((a, b) => a.label.localeCompare(b.label)),
    workspaces: [...workspaces.values()].sort((a, b) => a.name.localeCompare(b.name) || a.id.localeCompare(b.id)),
  };
}

function passes(session: Session, options: ViewOptions, words: string[]): boolean {
  if (options.states?.length && !options.states.includes(session.state)) return false;
  if (options.workspaces?.length && !options.workspaces.includes(session.workspace?.id ?? "")) return false;
  if (options.labels?.length) {
    const wanted = options.labels.some((l) =>
      l === "" ? session.labels.length === 0 : session.labels.some((own) => sameLabel(own, l)),
    );
    if (!wanted) return false;
  }
  if (words.length === 0) return true;
  const text = [session.title, ...session.labels, session.project?.name, session.workspace?.name].join("\n").toLowerCase();
  return words.every((word) => text.includes(word));
}

function order(sort: NonNullable<ViewOptions["sort"]>): (a: Session, b: Session) => number {
  const byTitle = (a: Session, b: Session) => a.title.localeCompare(b.title) || a.id.localeCompare(b.id);
  if (sort === "title") return byTitle;
  if (sort === "created") return (a, b) => b.createdAt.localeCompare(a.createdAt) || byTitle(a, b);
  // To the minute, so that sessions working side by side do not change places under the finger.
  const minute = (s: Session) => s.activeAt.slice(0, 16);
  return (a, b) => minute(b).localeCompare(minute(a)) || byTitle(a, b);
}

function group(key: string, kind: Group["kind"], title: string | null, sessions: Session[]): Group {
  return { key, kind, title, sessions: sessions.map((s) => s.id), waiting: sessions.filter((s) => s.waiting).length, folded: false };
}

function grouped(sessions: Session[], by: GroupBy): Group[] {
  if (by === "none") return sessions.length > 0 ? [group("all", "none", null, sessions)] : [];
  if (by === "state") {
    return SessionState.options.map((state) => group(`state:${state}`, by, state, sessions.filter((s) => s.state === state))).filter(
      (g) => g.sessions.length > 0,
    );
  }
  const found = new Map<string, { title: string | null; sessions: Session[] }>();
  const put = (key: string, title: string | null, session: Session) => {
    const entry = found.get(key) ?? { title, sessions: [] };
    entry.sessions.push(session);
    found.set(key, entry);
  };
  for (const session of sessions) {
    if (by === "label") {
      for (const label of session.labels) put(`label:${label.toLowerCase()}`, label, session);
      if (session.labels.length === 0) put("label:", null, session);
    } else if (by === "workspace") put(`workspace:${session.workspace?.id ?? ""}`, session.workspace?.name ?? null, session);
    else put(`project:${session.project?.key ?? ""}`, session.project?.name ?? null, session);
  }
  // The requester's own labels, then the system labels, then the group without one.
  const rank = (key: string, title: string | null) =>
    title === null ? 9 : by === "label" ? 1 + SYSTEM_LABELS.findIndex((l) => key === `label:${l}`) : 0;
  return [...found]
    .sort(([ka, a], [kb, b]) => rank(ka, a.title) - rank(kb, b.title) || (a.title ?? "").localeCompare(b.title ?? "") || ka.localeCompare(kb))
    .map(([key, entry]) => group(key, by, entry.title, entry.sessions));
}
