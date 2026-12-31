// AI Hub's session labels, read from the labels of a Paseo agent. The keys and rules are those of the bridge
// (src/ai-hub/bridge/src/labels.ts in amkoval/akm). Reading only: "keep" and "persistent" do more than set a
// label (cleanup, heartbeat), so AI Hub changes them, never this module.

const CUSTOM = "ai-hub.labels";
const KEEP = "ai-hub.keep";
const PERSISTENT = "ai-hub.persistent";
const ROLE = "ai-hub.role";
const WARM = "ai-hub.warm";
const TASK = "ai-hub.task";
const PARENT = "paseo.parent-agent-id";
const FOLDER = "ai-hub.folder";
const INTERNAL_ROLES = new Set(["warm", "router", "reviewer"]);

export const SYSTEM_LABELS = ["persistent", "keep"] as const;

export type RawLabels = Readonly<Record<string, string>>;

export const sameLabel = (a: string, b: string): boolean => a.toLowerCase() === b.toLowerCase();

export function readLabels(raw: RawLabels) {
  const labels: string[] = [];
  if (raw[KEEP] === "manual") labels.push("keep");
  // Paseo labels cannot be removed, so "off" and "done" stand for "no longer".
  if (raw[PERSISTENT] === "on") labels.push("persistent");
  for (const part of (raw[CUSTOM] ?? "").split(";")) {
    const label = part.trim();
    if (label && !labels.some((known) => sameLabel(known, label))) labels.push(label);
  }
  return {
    labels,
    blocked: raw[PERSISTENT] === "blocked",
    internal: raw[WARM] === "ready" || INTERNAL_ROLES.has(raw[ROLE] ?? ""),
    coordinator: raw[ROLE] === "observer",
    hubTask: raw[TASK] || null,
    parent: raw[PARENT] || null,
    folder: raw[FOLDER] || null,
  };
}
