import { readFileSync } from "node:fs";
import { homedir } from "node:os";
import { join } from "node:path";
import { createActions, execRunner } from "./actions.ts";
import { createPhoneHttpServer } from "./server.ts";

const env = process.env;
const tokenFile = env.AI_HUB_PHONE_TOKEN_FILE ?? join(homedir(), ".ai-hub", "phone-token");
const token = env.AI_HUB_PHONE_TOKEN ?? readFileSync(tokenFile, "utf8").trim();
const media = (env.AI_HUB_PHONE_MEDIA ?? "tasker") as "tasker" | "shizuku";
if (media !== "tasker" && media !== "shizuku") throw new Error("AI_HUB_PHONE_MEDIA must be tasker or shizuku");
const port = Number(env.PORT ?? 8790);
// The token guards every tool; the tailnet keeps the port off the internet.
const host = env.AI_HUB_PHONE_HOST ?? "0.0.0.0";

const actions = createActions({ run: execRunner, media, rish: env.AI_HUB_PHONE_RISH ?? "rish" });
createPhoneHttpServer(actions, token).listen(port, host, () => {
  console.log(`AI Hub phone server on ${host}:${port}/mcp (media via ${media})`);
});
