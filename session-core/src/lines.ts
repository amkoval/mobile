// The channel of a program: one JSON message per line on standard input and output. It ends when its input ends, so it
// never outlives the app that started it.
import { createInterface } from "node:readline";
import type { serve } from "./serve.ts";

export function inProgram(start: (post: Parameters<typeof serve>[0]) => ReturnType<typeof serve>): void {
  const receive = start((text) => process.stdout.write(`${text}\n`));
  createInterface({ input: process.stdin, crlfDelay: Number.POSITIVE_INFINITY })
    .on("line", (line) => {
      if (line.trim()) receive(line);
    })
    .on("close", () => process.exit(0));
}