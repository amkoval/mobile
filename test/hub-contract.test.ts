import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";
import { Command, Event, SignedAnswer, jsonSchema } from "../hub-contract/contract.ts";

const read = (name: string) => JSON.parse(readFileSync(new URL(`../hub-contract/${name}`, import.meta.url), "utf8"));
const examples = read("examples.json");

describe("hub contract", () => {
  it("has a schema file that matches its source", () => {
    expect(read("v1.schema.json"), "run `pnpm run hub-contract`").toEqual(jsonSchema());
  });

  it("takes its examples", () => {
    for (const [schema, list] of [[Command, examples.commands], [Event, examples.events], [SignedAnswer, examples.signed]] as const) {
      for (const one of list) expect(schema.safeParse(one).error, JSON.stringify(one)).toBeUndefined();
    }
  });

  it("has no way to allow, or to say what is signed", () => {
    for (const one of examples.refused) expect(Command.safeParse(one).success, JSON.stringify(one)).toBe(false);
    const { $defs } = read("v1.schema.json");
    for (const command of $defs.Command.oneOf) expect(command.additionalProperties, command.properties.do.const).toBe(false);
    const shown = JSON.stringify([$defs.Event, $defs.Inbox, $defs.Item, $defs.Run]);
    for (const secret of ["payload", "signature", "public_key", "check", "code"]) expect(shown).not.toContain(`"${secret}":`);
  });
});
