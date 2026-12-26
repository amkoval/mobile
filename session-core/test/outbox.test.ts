import { expect, it } from "vitest";
import { type Session } from "../src/contract.ts";
import { Outbox } from "../src/outbox.ts";

it("sends the next message when the first arrived although its answer was lost", async () => {
  const sent: string[] = [];
  let lose: (error: Error) => void = () => {};
  const link = {
    resendIsSafe: true,
    send: (_: string, text: string) => {
      sent.push(text);
      return text === "first" ? new Promise<void>((_resolve, reject) => (lose = reject)) : Promise.resolve();
    },
  };
  const outbox = new Outbox({ link: () => link, session: () => ({ requests: [], busy: false }) as unknown as Session, changed: () => {}, save: () => {} });
  const first = outbox.add("s", "first", "now", []);
  outbox.add("s", "second", "now", []);
  outbox.confirmed(first);
  lose(new Error("timed out"));
  await expect.poll(() => sent).toEqual(["first", "second"]);
});
