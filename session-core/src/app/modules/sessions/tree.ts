// The part `agents`: the sessions of Paseo in the folders of the hub, with what waits from both.
import type { PermissionRequest, Session } from "../../../contract.ts";
import { type Trouble, trouble } from "../../contract.ts";
import { pathOf } from "../../module.ts";
import { type AgentRow, type AgentsPart, CAN, type Filter, type Folder, type Host, hostStateOf, KINDS, kindOf, OVERVIEW, stateOf, type WaitingFor } from "./agents-contract.ts";
import { directoriesOf, type HubFolder, type HubFolders, type HubHosts, type HubItem, type HubWaiting } from "./hub.ts";

export interface Given {
  /** The computer of the sessions; null before the first connection. */
  server: string | null;
  name: string | null;
  sessions: readonly Session[];
  /** What the label of a session says, by its id. */
  folderOf: ReadonlyMap<string, string>;
  /** The sessions are those of now. */
  current: boolean;
  /** Null: never read. `hosts` also when the hub is too old to know them. */
  folders: HubFolders | null;
  hosts: HubHosts | null;
  waiting: HubWaiting | null;
  /** Read when the hub was asked last. What was not is from before. */
  fresh: { folders: boolean; hosts: boolean; waiting: boolean };
  loading: boolean;
  problem: Trouble | null;
  at: string | null;
  lost: AgentsPart["lost"];
  readOnly: boolean;
  /** The hub refuses a request of its task, as far as is known. */
  refuses: boolean;
  filter: Filter;
  /** What is not as usual: folders are open, helpers are not. */
  folded: Readonly<Record<string, boolean>>;
}

const MOST = 500;
const LINE = 200;
const TEXT = 1_000;
const STATES = { needs_input: "waiting", running: "working", failed: "failed", attention: "done", done: "idle" } as const;
const NEEDS: Record<(typeof CAN)[number], string> = { move: "agents.move", label: "sessions.label", keep: "sessions.keep", persistent: "sessions.label", archive: "sessions.archive" };
const OWN = ["keep", "persistent"];
const NONE = "folder";

export const sameText = (a: string, b: string): boolean => a.toLowerCase() === b.toLowerCase();
const FILTERS = ["waiting", "working", "failed"] as const;
const statesOf = (filter: Filter): string[] => FILTERS.filter((state) => filter[state]);
export const openByDefault = (key: string): boolean => !key.startsWith("agent/");

export function buildAgents(given: Given): AgentsPart {
  const { server, filter } = given;
  const wanted = statesOf(filter);
  const isOpen = (key: string) => given.folded[key] ?? openByDefault(key);
  const family = familyOf(given.sessions);
  const hosts = hostsOf(given);
  const actions = hosts.find((h) => h.here)?.actions ?? [];
  const { ofRoot, others } = waitingOf(given, family, hosts);
  const folders = new Map((given.folders?.folders ?? []).map((f) => [f.id, f]));
  const moved = new Map(Object.entries(given.folders?.moved ?? {}));
  const placeOf = (id: string): string | null => {
    const said = given.folderOf.get(id);
    if (said === undefined) return null;
    const place = folders.has(said) ? said : (moved.get(said) ?? null);
    return place !== null && folders.has(place) ? place : null;
  };

  const agents = family.roots.map((root): AgentRow => {
    const key = pathOf("agent", server ?? "", root.id);
    const waiting = (ofRoot.get(root.id) ?? []).sort(longestFirst);
    const state = stateOf(waiting.length > 0 ? "waiting" : STATES[root.state]);
    const labels = root.labels.filter((l) => !OWN.includes(l));
    return {
      key,
      server,
      id: root.id,
      title: root.title,
      path: pathOf("sessions", root.id),
      folder: placeOf(root.id),
      state,
      waiting,
      line: waiting[0] ? lineOf(waiting[0].text) : state.code === "failed" && root.error ? lineOf(root.error) : null,
      labels,
      keep: root.labels.includes("keep"),
      persistent: root.labels.includes("persistent"),
      // To the minute, as in the list of sessions: what works side by side does not change places all the time.
      activeAt: `${root.activeAt.slice(0, 16)}:00.000Z`,
      helpers: family.below(root.id).map(({ session, parent, depth }) => ({
        id: session.id,
        title: session.title,
        path: pathOf("sessions", session.id),
        state: stateOf(waiting.some((w) => w.agent === session.id && w.server === server) ? "waiting" : STATES[session.state]),
        parent,
        depth,
      })),
      // One whose starter is archived stands alone here, but the hub still takes it for a helper.
      can: given.readOnly ? [] : actions.filter((a) => a !== "move" || root.parent === null),
      shown: (filter.labels.length === 0 || filter.labels.some((l) => labels.some((own) => sameText(own, l)))) && (wanted.length === 0 || wanted.includes(state.code)),
      open: isOpen(key),
    };
  });
  agents.sort((a, b) => b.activeAt.localeCompare(a.activeAt) || a.title.localeCompare(b.title) || a.id.localeCompare(b.id));

  return {
    type: "agents",
    current: given.current && given.fresh.folders,
    loading: given.loading,
    problem: given.problem,
    at: given.at,
    lost: given.lost,
    ...(given.readOnly ? { readOnly: true as const } : {}),
    foldersKnown: given.folders !== null,
    most: given.folders?.max ?? MOST,
    hosts,
    filter,
    counts: { ...countsOf(agents), waitingHidden: agents.filter((a) => a.state.code === "waiting" && !a.shown).length },
    labels: labelsOf(agents),
    folders: foldersOf([...folders.values()], agents, filter, isOpen),
    agents,
    overview: overviewOf(agents),
    others: others.sort(longestFirst),
  };
}

interface Below {
  session: Session;
  parent: string;
  depth: number;
}
interface Family {
  /** Those that nobody in the list started. */
  roots: Session[];
  rootOf(id: string): string | undefined;
  below(id: string): Below[];
}

/** Sessions that belong to AI Hub itself are left out; what they started belongs to whoever started them. */
function familyOf(sessions: readonly Session[]): Family {
  const all = new Map(sessions.map((s) => [s.id, s]));
  const above = (session: Session): string | null => {
    const seen = new Set<string>();
    for (let id = session.parent; id !== null && !seen.has(id); ) {
      const parent = all.get(id);
      if (!parent) return null;
      if (!parent.internal) return id;
      seen.add(id);
      id = parent.parent;
    }
    return null;
  };
  const visible = sessions.filter((s) => !s.internal);
  const parents = new Map(visible.map((s) => [s.id, above(s)]));
  const roots = new Map<string, string>();
  for (const { id } of visible) {
    const way = [id];
    for (let next = parents.get(id) ?? null; next !== null; next = parents.get(next) ?? null) {
      const at = way.indexOf(next);
      if (at >= 0) {
        // Labels that lead in a circle: one of it is the first, the same for all, so that none is lost.
        way.push(way.slice(at).sort()[0]!);
        break;
      }
      way.push(next);
    }
    roots.set(id, way.at(-1)!);
  }
  const children = new Map<string, Session[]>();
  for (const session of visible) {
    const parent = parents.get(session.id) ?? null;
    if (parent !== null) children.set(parent, [...(children.get(parent) ?? []), session]);
  }
  for (const list of children.values()) list.sort((a, b) => a.createdAt.localeCompare(b.createdAt) || a.id.localeCompare(b.id));
  const below = (id: string): Below[] => {
    const seen = new Set([id]);
    const walk = (parent: string, depth: number): Below[] =>
      (children.get(parent) ?? []).flatMap((session) => {
        if (seen.has(session.id)) return [];
        seen.add(session.id);
        return [{ session, parent, depth }, ...walk(session.id, depth + 1)];
      });
    return walk(id, 1);
  };
  return { roots: visible.filter((s) => roots.get(s.id) === s.id), rootOf: (id) => roots.get(id), below };
}

function hostsOf({ server, name, hosts, fresh, waiting }: Given): Host[] {
  const waitingKnown = (id: string): boolean => {
    if (!fresh.waiting || !waiting) return false;
    return waiting.hosts ? waiting.hosts.some((h) => h.server_id === id && !h.stale) : id === server && !waiting.stale;
  };
  const known = (hosts ?? []).map((h): Host => ({
    server: h.server_id,
    name: h.name ?? (h.server_id === server ? name : null) ?? h.server_id,
    here: h.server_id === server,
    // What was read before says nothing about now.
    state: hostStateOf(fresh.hosts && (h.state === "running" || h.state === "not_answering") ? h.state : "unknown"),
    problem: fresh.hosts && h.problem ? trouble(h.problem === "paseo_not_connected" ? "not_connected" : "failed") : null,
    lastSeen: h.last_seen ?? null,
    actions: h.functions ? CAN.filter((action) => h.functions?.includes(NEEDS[action])) : null,
    waitingKnown: waitingKnown(h.server_id),
  }));
  if (server === null || known.some((h) => h.here)) return known;
  const here = { server, name: name ?? "This computer", here: true, state: hostStateOf("unknown"), problem: null, lastSeen: null, actions: null };
  return [{ ...here, waitingKnown: waitingKnown(server) }, ...known];
}

/**
 * The requests in the sessions of this computer come from Paseo, which knows them at once; everything else from the hub.
 * While the computer is away and the hub knows better, all of it comes from the hub.
 */
function waitingOf({ server, sessions, waiting, current, readOnly, refuses }: Given, family: Family, hosts: readonly Host[]) {
  const live = current || !hosts.some((h) => h.here && h.waitingKnown);
  const listed = new Map(sessions.filter((s) => !s.internal).map((s) => [s.id, s]));
  const ofRoot = new Map<string, WaitingFor[]>();
  const others: WaitingFor[] = [];
  /** Sessions of which the hub says why they wait. */
  const told = new Set<string>();
  const put = (root: string | undefined, one: WaitingFor) => {
    if (root === undefined) others.push(one);
    else ofRoot.set(root, [...(ofRoot.get(root) ?? []), one]);
  };

  const take = (item: HubItem, title: string | null, root: string | null) => {
    // Without the field the hub knows one computer; with null it does not know which.
    const at = item.server_id === undefined ? server : item.server_id;
    const here = at !== null && at === server;
    const session = here && item.agent_id !== null ? listed.get(item.agent_id) : undefined;
    const { where, id, request_id } = item.open;
    if (session) {
      // Seen in the session itself, or answered there a moment ago.
      if (live && where === "agent") return;
      if (live && request_id && session.requests.some((r) => r.id === request_id)) return;
      told.add(session.id);
    }
    put(session ? family.rootOf(session.id) : here && root !== null ? family.rootOf(root) : undefined, {
      id: pathOf(where, at ?? "", id, request_id ?? ""),
      kind: Object.hasOwn(KINDS, item.kind) ? kindOf(item.kind as keyof typeof KINDS) : { code: "other", label: item.kind_label },
      text: cut(item.reason, TEXT),
      since: item.opened_at,
      server: at,
      agent: item.agent_id,
      title: session?.title ?? title,
      path: session ? pathOf("sessions", session.id) : null,
      request: where === "agent" ? (request_id ?? null) : null,
      questions: [],
      can: [],
    });
  };
  for (const agent of waiting?.agents ?? []) for (const item of agent.items) take(item, agent.title, agent.root ?? null);
  for (const item of waiting?.no_agent ?? []) take(item, null, null);

  if (live) {
    for (const session of listed.values()) {
      const root = family.rootOf(session.id);
      const one = { since: session.waitingSince, server, agent: session.id, title: session.title, path: pathOf("sessions", session.id) };
      for (const request of session.requests) {
        const { id, questions } = request;
        const asks = request.kind === "question" && questions.length > 0;
        const can: WaitingFor["can"] = !current || readOnly ? [] : request.route === "hub" ? (refuses && session.hubTask && request.kind !== "question" ? ["refuse"] : []) : asks ? ["reply", "deny"] : ["deny"];
        const kind = kindOf(request.kind === "question" ? "question" : "permission");
        put(root, { ...one, id: pathOf("request", server ?? "", session.id, id), kind, text: textOf(request), request: id, questions, can });
      }
      if (session.waiting && session.requests.length === 0 && !told.has(session.id)) {
        put(root, { ...one, id: pathOf("blocked", server ?? "", session.id), kind: kindOf("blocked"), text: KINDS.blocked, request: null, questions: [], can: [] });
      }
    }
  }
  return { ofRoot, others };
}

function textOf({ title, body, questions }: PermissionRequest): string {
  const text = questions.length > 0 ? questions.map((q) => q.text).join("\n") : [title, body.replace(/^command: /, "")].filter(Boolean).join(": ");
  return cut(text, TEXT);
}

const cut = (text: string, most: number): string => (text.length > most ? `${text.slice(0, most - 1).trimEnd()}…` : text);
const lineOf = (text: string): string => cut(text.replace(/\s+/g, " ").trim(), LINE);

/** One without a time comes last. */
const longestFirst = (a: WaitingFor, b: WaitingFor): number => (a.since ?? "~").localeCompare(b.since ?? "~") || a.id.localeCompare(b.id);

const countsOf = (agents: readonly AgentRow[]): Folder["counts"] => ({
  agents: agents.length,
  shown: agents.filter((a) => a.shown).length,
  waiting: agents.filter((a) => a.state.code === "waiting").length,
  working: agents.filter((a) => a.state.code === "working").length,
  failed: agents.filter((a) => a.state.code === "failed").length,
});

function labelsOf(agents: readonly AgentRow[]): AgentsPart["labels"] {
  const found = new Map<string, { label: string; count: number }>();
  for (const label of agents.flatMap((a) => a.labels)) {
    const one = found.get(label.toLowerCase()) ?? { label, count: 0 };
    found.set(label.toLowerCase(), { ...one, count: one.count + 1 });
  }
  return [...found.values()].sort((a, b) => a.label.localeCompare(b.label));
}

function overviewOf(agents: readonly AgentRow[]): AgentsPart["overview"] {
  const shown = agents.filter((a) => a.shown);
  const codeOf = ({ state }: AgentRow) => (Object.hasOwn(OVERVIEW, state.code) ? state.code : "rest");
  return (Object.keys(OVERVIEW) as (keyof typeof OVERVIEW)[]).map((code) => {
    const own = shown.filter((a) => codeOf(a) === code);
    if (code === "waiting") own.sort((a, b) => longestFirst(a.waiting[0]!, b.waiting[0]!));
    return { code, label: OVERVIEW[code], agents: own.map((a) => a.key) };
  });
}

/** FNV-1a. 5040 can be divided by every number up to 10, so that with up to ten colours each comes equally often. */
function colourOf(id: string): number {
  let hash = 0x811c9dc5;
  for (const byte of new TextEncoder().encode(id)) hash = Math.imul(hash ^ byte, 0x01000193) >>> 0;
  return hash % 5040;
}

function foldersOf(folders: readonly HubFolder[], agents: readonly AgentRow[], filter: Filter, isOpen: (key: string) => boolean): Folder[] {
  const known = new Map(folders.map((f) => [f.id, f]));
  // One whose parent is gone, or that would be in itself, is at the top instead of nowhere.
  const parentOf = (folder: HubFolder): string | null => {
    const seen = new Set([folder.id]);
    for (let above = folder.parent === null ? undefined : known.get(folder.parent); above; above = above.parent === null ? undefined : known.get(above.parent)) {
      if (seen.has(above.id)) return null;
      seen.add(above.id);
    }
    return folder.parent !== null && known.has(folder.parent) ? folder.parent : null;
  };
  const inside = new Map<string | null, HubFolder[]>();
  for (const folder of folders) inside.set(parentOf(folder), [...(inside.get(parentOf(folder)) ?? []), folder]);
  for (const list of inside.values()) list.sort((a, b) => a.order - b.order || a.name.localeCompare(b.name) || a.id.localeCompare(b.id));
  const byState = statesOf(filter).length > 0;
  const every = filter.labels.length === 0 && !byState;
  const named = (folder: HubFolder) => !byState && folder.labels.some((own) => filter.labels.some((l) => sameText(own, l)));

  const walk = (folder: HubFolder, depth: number, above: string[]): { rows: Folder[]; within: AgentRow[]; shown: boolean } => {
    const names = [...above, folder.name];
    const own = agents.filter((a) => a.folder === folder.id);
    const parts = (inside.get(folder.id) ?? []).map((child) => walk(child, depth + 1, names));
    const within = [...own, ...parts.flatMap((p) => p.within)];
    const shown = every || named(folder) || own.some((a) => a.shown) || parts.some((p) => p.shown);
    const key = pathOf(NONE, folder.id);
    const row: Folder = {
      id: folder.id,
      key,
      name: folder.name,
      parent: parentOf(folder),
      depth,
      names,
      rev: folder.rev,
      labels: folder.labels,
      directories: directoriesOf(folder),
      updatedAt: folder.updated_at || null,
      agents: own.filter((a) => a.shown).map((a) => a.key),
      counts: countsOf(within),
      shown,
      colour: colourOf(folder.id),
      open: isOpen(key),
    };
    return { rows: [row, ...parts.flatMap((p) => p.rows)], within, shown };
  };
  const loose = agents.filter((a) => a.folder === null);
  const none: Folder = {
    id: null,
    key: NONE,
    name: "No folder",
    parent: null,
    depth: 0,
    names: ["No folder"],
    rev: 0,
    labels: [],
    directories: [],
    updatedAt: null,
    agents: loose.filter((a) => a.shown).map((a) => a.key),
    counts: countsOf(loose),
    shown: every || loose.some((a) => a.shown),
    colour: null,
    open: isOpen(NONE),
  };
  return [...(inside.get(null) ?? []).flatMap((folder) => walk(folder, 0, []).rows), none];
}
