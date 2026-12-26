// The core as a program, for a host that can start one: one JSON message per line on standard input and output.
// It ends when its input ends, so it never outlives the app that started it.
import { createInterface } from "node:readline";
import { serve } from "./serve.ts";

const receive = serve((text) => process.stdout.write(`${text}\n`));
createInterface({ input: process.stdin, crlfDelay: Number.POSITIVE_INFINITY })
  .on("line", (line) => {
    if (line.trim()) receive(line);
  })
  .on("close", () => process.exit(0));
