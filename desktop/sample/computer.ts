// An invented computer and hub to try the app with: the fake daemon of the tests, some sessions and objectives, and a
// little life in them. Prints one line of JSON, and ends when its input ends:
//   offer: the pairing link of the computer. hub: the pairing link of the hub. ports: for `adb reverse`.
// The hub gives its list to anybody: nothing here is real, and it is reached from this computer only.
import { createServer } from "node:http";
import type { AddressInfo } from "node:net";
import { agentSays, FakeDaemon, me, tool } from "../../session-core/test/fake-daemon.ts";

type Json = Record<string, unknown>;
const now = Date.now();
const before = (minutes: number) => new Date(now - minutes * 60_000).toISOString();

const sessions: [title: string, labels: string[], status: string, workspace: string][] = [
  ["Tax letter: check the numbers", ["home"], "waiting", "papers"],
  ["Лист до школи", ["home"], "idle", "papers"],
  ["Plan the trip to Lviv", ["home", "travel"], "asking", "notes"],
  ["Flight prices in May", ["travel"], "running", "notes"],
  ["Coordinator", ["hub"], "running", "hub"],
  ["Phone app: larger text", ["ai-hub"], "running", "mobile"],
  ["Desktop app: first window", ["ai-hub"], "idle", "mobile"],
  ["Nightly backup report", ["ai-hub"], "idle", "hub"],
  ["Chess puzzles", ["game"], "idle", "game"],
  ["Правила гри", ["game"], "running", "game"],
  ["Fix the build on Windows", ["game"], "error", "game"],
  ["Recipe collection", [], "idle", "notes"],
  ["Compare two phone plans", [], "idle", "notes"],
];

const question = {
  questions: [
    {
      question: "Which train should I look at?",
      header: "Train",
      multiSelect: false,
      options: [{ label: "Night train", description: "Arrives at 7 in the morning." }, { label: "Day train", description: "Takes nine hours, with one change." }],
    },
  ],
};

function stateOf(status: string): Json {
  if (status === "error") return { status, requiresAttention: true, attentionReason: "error" };
  if (status === "asking") return { status: "running", pendingPermissions: [{ id: "q1", provider: "claude", name: "AskUserQuestion", kind: "question", input: question }] };
  if (status !== "waiting") return { status };
  return { status: "running", pendingPermissions: [{ id: "r1", provider: "claude", name: "Bash", kind: "tool", title: "Run a command", input: { command: "pdftotext letter.pdf - | grep -i total" } }] };
}

const ANSWER = `The **larger text** works on both screens now. What I changed:

1. The size comes from the system, and is no longer fixed.
2. Rows grow with it, so nothing is cut off.
3. Buttons keep a height of at least \`48 dp\`.

| Text size | Rows on the screen | Cut off |
| --- | --- | --- |
| 100 % | 9 | none |
| 200 % | 4 | none |

\`\`\`kotlin
Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 2)
\`\`\`

> The table is the only thing that still scrolls to the side.

The rule is in the [guide on text size](https://example.org/text-size).`;

function talk(daemon: FakeDaemon): void {
  daemon.say("s5", me("Please make the text in the phone app larger. Дякую!"));
  daemon.say("s5", { type: "reasoning", text: "The size is fixed in three places. The system has a setting for it." });
  daemon.say("s5", tool("c1", "completed", "Rows.kt\nScreen.kt\ndone"));
  daemon.say("s5", tool("c2", "failed", "1 test failed"));
  daemon.say("s5", { type: "todo", items: [{ text: "Read the size from the system", completed: true }, { text: "Let the rows grow", completed: true }, { text: "Look at it on a small phone", completed: false }] });
  daemon.say("s5", agentSays(ANSWER));
  daemon.say("s5", me("Good. Check the small phone too."), "t2");
  daemon.say("s0", me("Do the numbers in the tax letter add up?"));
  daemon.say("s0", agentSays("I have to read the letter for that."));
  daemon.say("s2", me("Find a way to Lviv in May, not by plane."));
  daemon.say("s2", agentSays("There are two trains that fit."));
  daemon.say("s4", agentSays("Two sessions are waiting for you."));
}

const word = (code: string) => code[0]!.toUpperCase() + code.slice(1);
const item = (id: string, kind: string, kind_label: string, reason: string, objective: string | null, agent_id: string | null) => ({
  id, kind, kind_label, reason, opened_at: before(12), objective, agent_id, open: { where: "inbox", id, request_id: null },
});
const session = (index: number, state: string, children = 0) => ({
  id: `s${index}`, title: sessions[index]![0], state, state_label: word(state), last_activity_at: before(index * 7 + 3), workspace: "w1", children, children_running: Math.min(children, 1),
});
const main = (state: string, index: number | null) => ({
  workspace: "w1", workspace_name: "Home", state, state_label: word(state), why: state === "unavailable" ? "gone" : null, checked: true, server_id: "srv_test", agent_id: index === null ? null : `s${index}`,
  agent: index === null ? null : session(index, "idle"), assigned_via: "app", assigned_at: before(3000), previous: null,
});
const objective = (path: string, title: string, state: string, acting: [string, string] | null, next: string | null, more: Json = {}) => ({
  path, title, state, state_label: word(state), next, acting: acting && { code: acting[0], label: acting[1] }, items: [], outside: [], sessions: [], main: null, ...more,
});

const objectives = () => ({
  at: new Date().toISOString(),
  bridge_alive: true,
  stale: false,
  objectives_known: true,
  objectives_from: { ref: "refs/remotes/origin/main", commit: "0123456789abcdef0123456789abcdef01234567", committed_at: before(95) },
  objectives: [
    objective("trip", "Trip to Lviv", "active", ["you", "Waiting on you"], "Choose the train, then book the hotel", {
      items: [item("q1", "question", "Question", "Which train should I look at?", "trip", "s2")],
      sessions: [session(2, "running"), session(3, "running")],
      main: main("assigned", 2),
    }),
    objective("papers", "Papers and taxes", "active", ["you", "Waiting on you"], "Check the numbers of the tax letter", {
      items: [item("p1", "permission", "Permission", "Run a command", "papers", "s0")],
      sessions: [session(0, "running"), session(1, "idle")],
      main: main("unavailable", null),
    }),
    objective("app", "App for phone and computer", "active", ["agent", "Agent working"], "Look at the larger text on a small phone", {
      sessions: [session(5, "running", 2), session(6, "idle")],
      main: main("assigned", 5),
    }),
    objective("game", "Шахи для дітей", "active", ["outside", "Waiting on something else"], "Choose the first puzzles", {
      outside: [item("o1", "outside", "Waits for something else", "The new board arrives on Friday", "game", "s8")],
      sessions: [session(8, "idle"), session(9, "running"), session(10, "error")],
      main: main("unassigned", null),
    }),
    objective("garden", "Garden", "planned", null, "Choose the plants"),
    objective("recipes", "Recipe collection", "implemented", null, null, { sessions: [session(11, "idle")] }),
  ],
  unlinked: [item("m1", "message", "Message", "The backup of last night is complete.", null, "s7")],
});

async function start(): Promise<void> {
  const daemon = await new FakeDaemon({ encrypted: "protected", echo: true, ...(process.env.SAMPLE_NO_DICTATION ? {} : { dictation: "Please look at the day train too." }) }).start();
  sessions.forEach(([title, labels, status, workspace], i) =>
    daemon.agent(`s${i}`, {
      title,
      workspaceId: `w-${workspace}`,
      updatedAt: before(i * 7 + 3),
      model: "claude-opus",
      labels: { "ai-hub.labels": labels.join(";"), ...(title === "Coordinator" ? { "ai-hub.role": "observer" } : {}) },
      ...stateOf(status),
    }),
  );
  talk(daemon);
  let running = true;
  setInterval(() => daemon.agent("s3", { status: (running = !running) ? "running" : "idle" }), 5_000);

  const hub = createServer((request, response) => {
    if (request.method !== "GET" || request.url !== "/phone/objectives") return response.writeHead(404).end("{}");
    response.writeHead(200, { "content-type": "application/json" }).end(JSON.stringify(objectives()));
  });
  hub.listen(0, "127.0.0.1", () => {
    const { port } = hub.address() as AddressInfo;
    const link = `aihub://pair?url=${encodeURIComponent(`http://127.0.0.1:${port}`)}&key=an-invented-key-of-the-sample`;
    console.log(JSON.stringify({ offer: daemon.offer, hub: link, ports: [Number(new URL(daemon.url).port), port] }));
  });
}

process.stdin.on("end", () => process.exit(0)).resume();
void start();
