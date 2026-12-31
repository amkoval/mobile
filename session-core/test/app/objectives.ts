// The hub's answer to GET /phone/objectives, invented, in the form of version 1.28 of its contract. Read by
// src/app/modules/dashboard/source.ts.
const AT = "2027-01-04T09:00:00.000Z";
const word = (code: string) => code[0]!.toUpperCase() + code.slice(1);

const item = (id: string, kind: string, kind_label: string, reason: string, objective: string | null = null, agent_id: string | null = null, open: object = { where: "inbox", id, request_id: null }) => ({
  id, kind, kind_label, reason, opened_at: AT, objective, agent_id, server_id: agent_id === null ? null : "s1", open,
});
const session = (id: string, title: string | null, state = "idle", children = 0) => ({
  server_id: "s1", id, title, state, state_label: word(state), last_activity_at: AT, workspace: "w1", children, children_running: 0,
});
const main = (state: string, agent_id: string | null, title: string | null) => ({
  workspace: "w1", workspace_name: "Home", state, state_label: word(state), why: state === "unavailable" ? "gone" : null, checked: true, server_id: "s1",
  agent_id, agent: title === null ? null : { id: agent_id, title, state: "idle", state_label: "Idle", last_activity_at: AT }, assigned_via: "app", assigned_at: AT, previous: null,
});
const objective = (path: string, title: string, state: string, more: object) => ({
  path, title, state, state_label: word(state), next: null as string | null, acting: null as { code: string; label: string } | null,
  items: [] as ReturnType<typeof item>[], outside: [] as ReturnType<typeof item>[], sessions: [] as ReturnType<typeof session>[], main: null as ReturnType<typeof main> | null, ...more,
});

export const objectives = () => ({
  at: AT,
  bridge_alive: true,
  stale: false,
  objectives_known: true,
  objectives_from: { ref: "refs/remotes/origin/main", commit: "0123456789abcdef0123456789abcdef01234567", committed_at: "2027-01-03T18:00:00.000Z" } as object | null,
  objectives: [
    objective("garden", "Garden", "planned", { next: "Choose the plants" }),
    objective("website", "Website", "active", {
      next: "Publish the new pages",
      acting: { code: "you", label: "Waiting on you" },
      items: [item("q1", "question", "Question", "Which address should the site have?", "website", "a")],
      sessions: [session("a", "Build the pages", "running", 1)],
      main: main("assigned", "a", "Build the pages"),
    }),
    objective("archive", "Photo archive", "active", {
      acting: { code: "agent", label: "Agent working" },
      sessions: [session("b", null, "running")],
      main: main("unavailable", "gone", null),
    }),
    objective("printer", "Printer", "unknown", {
      next: "Paused",
      acting: { code: "outside", label: "Waiting on something else" },
      outside: [item("o1", "outside", "Waits for something else", "The spare part", "printer", "c", { where: "item", id: "o1", check: "c1", url: null })],
      sessions: [session("c", "Order", "closed")],
      main: main("unassigned", null, null),
    }),
  ],
  unlinked: [
    item("m1", "message", "Message", "A backup is done."),
    // The same id in the other place, and another request of the same task.
    item("m1", "sign_in", "Sign-in", "The photo service", null, "b", { where: "item", id: "m1", check: "c2", url: "https://example.org/sign-in" }),
    item("t1", "permission", "Permission", "Write a file", null, "b", { where: "inbox", id: "t1", request_id: "r1" }),
    item("t1", "permission", "Permission", "Run a command", null, "b", { where: "inbox", id: "t1", request_id: "r2" }),
  ],
});
