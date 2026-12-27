// A core behind a text channel: one JSON message per text, commands in, events out.
import { SessionCore } from "./core.ts";

type Core = new (post: (event: unknown) => void) => { handle(command: unknown): Promise<void> };

/** Starts a core that writes to `post`; the result takes the messages that come in. */
export function serve(post: (text: string) => void, Of: Core = SessionCore): (text: unknown) => void {
  const core = new Of((event) => post(JSON.stringify(event)));
  return (text) => {
    let command: unknown;
    try {
      command = JSON.parse(String(text));
    } catch {
      // Answered as a command that is none.
    }
    void core.handle(command);
  };
}