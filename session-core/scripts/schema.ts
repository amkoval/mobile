// Writes the schema files of both contracts from their sources.
import { writeFileSync } from "node:fs";
import { APP_CONTRACT } from "../src/app/contract.ts";
import { appSchema } from "../src/app/schema.ts";
import { CONTRACT, jsonSchema } from "../src/contract.ts";

const write = (file: string, schema: object) => writeFileSync(new URL(`../contract/${file}`, import.meta.url), `${JSON.stringify(schema, null, 2)}\n`);
write(`v${CONTRACT}.schema.json`, jsonSchema());
write(`app/v${APP_CONTRACT}.schema.json`, appSchema());
