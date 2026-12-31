// An invented computer and hub with agents in folders, for the tests, and to try an interface with:
//   node test/invented.ts
// prints one line of JSON, and ends when its input ends. offer: the pairing link of the computer; hub: that of the hub.
import { agentSays, FakeDaemon, me } from "./fake-daemon.ts";
import { FakeHub } from "./fake-hub.ts";

type Json = Record<string, any>;

const question = {
  id: "ask", provider: "claude", name: "AskUserQuestion", kind: "question",
  input: {
    questions: [{
      question: "Which rooms should stay warm at night?", header: "Rooms", multiSelect: true,
      options: [{ label: "Bedroom", description: "19 degrees until 6." }, { label: "Study", description: "Only on working days." }, { label: "Bathroom", description: "21 degrees from 5." }],
    }],
  },
};
const command = { id: "run", provider: "claude", name: "Bash", kind: "tool", title: "Run a command", input: { command: "npm run reindex" } };

/** Title, minutes since it was active, folder, labels, and what is particular. */
const AGENTS: [id: string, title: string, ago: number, folder: string | null, labels: string, more?: Json][] = [
  ["heating", "Heating schedule", 14, "house", "autumn", { status: "running", pendingPermissions: [question], keep: true }],
  ["bill", "Heating bill tracker", 1500, "house", "budget"],
  ["planting", "Planting planner", 2, "garden", "autumn;research", { status: "running", persistent: true }],
  ["soil", "Soil data", 40, null, "", { parent: "planting", requiresAttention: true, attentionReason: "finished" }],
  ["frost", "Frost dates", 3, null, "", { parent: "planting", status: "running" }],
  ["beds", "Bed layout", 90, null, "", { parent: "planting" }],
  ["watering", "Watering reminders", 65, "garden", "build", { status: "error", requiresAttention: true, attentionReason: "error", lastError: "The weather service refused the request." }],
  ["seeds", "Seed catalogue", 5, "seeds", "research", { status: "running" }],
  ["germination", "Germination notes", 2900, "seeds", "writing"],
  ["search", "Recipe search", 8, "recipes", "build;urgent", { status: "running", pendingPermissions: [command] }],
  ["rewrites", "Recipe rewrites", 4, "recipes", "writing", { status: "running" }],
  ["lviv", "Lviv itinerary", 55, "trips", "research", { requiresAttention: true, attentionReason: "finished" }],
  ["tickets", "Train ticket watch", 600, "trips", "budget"],
  ["photos", "Photo archive sorter", 30, null, ""],
  ["bike", "Bike repair guide", 4300, null, "writing"],
];

export async function invented(now = Date.now()): Promise<{ daemon: FakeDaemon; hub: FakeHub }> {
  const before = (minutes: number) => new Date(now - minutes * 60_000).toISOString();
  const daemon = await new FakeDaemon({ encrypted: "protected", echo: true, dictation: "The bedroom, please." }).start();
  for (const [id, title, ago, folder, labels, { parent, keep, persistent, ...more } = {}] of AGENTS) {
    daemon.agent(id, {
      title,
      workspaceId: "w-studio",
      createdAt: before(ago + 4000),
      updatedAt: before(ago),
      labels: {
        ...(labels ? { "ai-hub.labels": labels } : {}),
        ...(folder ? { "ai-hub.folder": folder } : {}),
        ...(keep ? { "ai-hub.keep": "manual" } : {}),
        ...(persistent ? { "ai-hub.persistent": "on" } : {}),
        ...(parent ? { "paseo.parent-agent-id": parent } : {}),
      },
      ...more,
    });
  }
  daemon.say("heating", me("Make a heating schedule for the winter."));
  daemon.say("heating", agentSays("The schedule for the day is done. For the night I have to know which rooms count."));
  daemon.say("search", me("The search finds no recipe with an umlaut."));
  daemon.say("search", agentSays("The index has to be built again."));
  daemon.say("photos", agentSays("I found 214 photos twice. Tell me which copies to keep."));

  const hub = new FakeHub(daemon);
  hub.folder("house", "House", null, { labels: ["home"], directories: { srv_test: "/work/house" } });
  hub.folder("garden", "Garden", "house", { labels: ["autumn"] });
  hub.folder("seeds", "Seed library", "garden");
  hub.folder("recipes", "Recipe site", null, { labels: ["build"], directories: { srv_test: "/work/recipes" }, order: 1 });
  hub.folder("trips", "Trips", null, { order: 2 });
  hub.items.push({
    id: "m1", kind: "message", kind_label: "Message", reason: "I found 214 photos twice. Tell me which copies to keep.", opened_at: before(30), objective: null,
    agent_id: "photos", server_id: "srv_test", open: { where: "inbox", id: "m1", request_id: null },
  });
  return { daemon, hub };
}

if (import.meta.main) {
  process.stdin.on("end", () => process.exit(0)).resume();
  const { daemon, hub } = await invented();
  const url = await hub.listen();
  console.log(JSON.stringify({ offer: daemon.offer, hub: `aihub://pair?url=${encodeURIComponent(url)}&key=an-invented-key-of-the-sample` }));
}
