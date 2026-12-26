// The core behind a text channel: one JSON message per text, commands in, events out.
import { SessionCore } from "./core.ts";

/** Starts a core that writes to `post`; the result takes the messages that come in. */
export function serve(post: (text: string) => void): (text: unknown) => void {
  const core = new SessionCore((event) => post(JSON.stringify(event)));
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
