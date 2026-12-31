// contract/app/v1.schema.json. What the session contract defines already is referred to there, not repeated.
import * as z from "zod";
import { jsonSchema as sessionSchema } from "../contract.ts";
import { APP_CONTRACT, HubAnswer, InterfaceChoice, messages, Service } from "./contract.ts";
import type { Definition } from "./module.ts";
import { MODULES } from "./registry.ts";

const SESSION = "../v1.schema.json#/$defs/";

export function appSchema(modules: readonly Definition[] = MODULES): object {
  const { $schema, $defs = {} } = z.toJSONSchema(z.object({ ...messages(modules), Service, InterfaceChoice, HubAnswer }), { io: "input" });
  const theirs = new Set(Object.keys((sessionSchema() as { $defs: object }).$defs));
  const refer = (value: unknown): unknown => {
    if (Array.isArray(value)) return value.map(refer);
    if (typeof value !== "object" || value === null) return value;
    return Object.fromEntries(
      Object.entries(value).map(([key, inner]) => {
        const name = key === "$ref" ? String(inner).replace("#/$defs/", "") : "";
        return [key, theirs.has(name) ? SESSION + name : refer(inner)];
      }),
    );
  };
  return {
    $schema,
    title: "AI Hub app: messages",
    description:
      `Contract version ${APP_CONTRACT}. AppCommand goes from an interface to the core, AppEvent from the core to an interface. HostCommand and HostEvent are between ` +
      "the native host and the core. Made from src/app and its modules; do not edit.",
    $defs: Object.fromEntries(Object.entries($defs).filter(([name]) => !theirs.has(name)).map(([name, one]) => [name, refer(one)])),
  };
}
