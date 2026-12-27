// A module of a test, added like any other: this folder and one entry in a list of modules. It declares only `save`
// and the microphone, and tries everything.
import * as z from "zod";
import type { Ask } from "../../../src/app/contract.ts";
import { type Context, defineModule } from "../../../src/app/module.ts";

export const log: string[] = [];

export const notes = defineModule({
  id: "notes",
  title: "Notes",
  icon: "note",
  order: 99,
  platforms: ["windows"],
  routes: ["notes", "notes/:note"],
  services: ["save"],
  permissions: ["microphone"],
  repeat: [],
  action: z.discriminatedUnion("do", [
    z.strictObject({ do: z.literal("write"), text: z.string() }),
    z.strictObject({ do: z.literal("use"), ask: z.custom<Ask>() }),
    z.strictObject({ do: z.literal("sessions") }),
    z.strictObject({ do: z.literal("break") }),
  ]),
  part: z.object({ type: z.literal("note"), text: z.string() }),
  create(context: Context<{ type: "note"; text: string }>) {
    let text = context.saved().text ?? "";
    log.push(`create, sees ${Object.keys(context.saved()).join() || "nothing"}`);
    const show = () => context.show({ type: "note", text });
    return {
      show({ path }) {
        log.push(`show ${path}`);
        if (path === "notes/bad") throw new Error("private text");
        show();
      },
      hide: () => void log.push("hide"),
      stop: () => void log.push("stop"),
      attach: show,
      async act(action) {
        if (action.do === "write") {
          text = action.text;
          context.save("text", text);
          show();
        }
        if (action.do === "use") await context.ask(action.ask);
        if (action.do === "sessions") context.paseo(() => {});
        if (action.do === "break") throw new Error("private text");
      },
    };
  },
});
