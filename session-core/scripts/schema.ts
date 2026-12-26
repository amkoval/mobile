// Writes contract/v1.schema.json from src/contract.ts.
import { writeFileSync } from "node:fs";
import { CONTRACT, jsonSchema } from "../src/contract.ts";

writeFileSync(new URL(`../contract/v${CONTRACT}.schema.json`, import.meta.url), `${JSON.stringify(jsonSchema(), null, 2)}\n`);
