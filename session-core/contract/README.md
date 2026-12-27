# Messages between the core and an interface

Contract version 1. The schema is [v1.schema.json](v1.schema.json) (JSON Schema 2020-12): `Command` goes to the core, `Event` comes from it. It is made from `src/contract.ts`, where the fields are described; `pnpm run schema` writes it and a test compares it.

An interface draws what the events say and sends commands. Whatever it would otherwise have to work out belongs in the core: grouping, order, search, what can be done with a session or a message, reading Markdown, drafts, sending again.

An app with more than sessions uses the [app contract](app/README.md), which contains this one.

## Channel

One JSON text per message, in order, both ways.

| Host | Files from `dist/` | Channel |
|---|---|---|
| A web view, never shown | `session-core.html`, `session-core.js` | An object `aiHubHost` in the page with `postMessage(text)` and `message` events, or the built-in one of WebView2 |
| A process | `session-core.cjs`, started with Node 22 or later | One message per line, UTF-8, on standard input and output. It ends when its input ends |

The page must come from `https://` or `localhost`, because the core needs a secure context. A page reaches the computer through the relay only: Paseo refuses a direct connection from a web origin it does not know. The process can use both ways.

## Course

1. The core sends `ready` with its contract version.
2. The interface sends `start` with its version and everything it saved. The core answers with the last list (`current: false`) and the messages still to send.
3. `connect` with the pairing link, or an address and password. `connection` says how it goes; the core reconnects by itself.
4. `sessions` brings the whole list each time: draw `groups` in their order, look each id up in `rows`.
5. `open` a session: `session` (its row), `draft` (text for the entry field), and `conversation`. Keep the items by `seq`: clear them on `reset`, take away `removed`, add or replace `items`, show them in rising order. Messages of `outbox` for this session follow the last item.
6. `wake` when the app comes to the front, `background` when it leaves.

Every command has an `id` chosen by the interface and gets exactly one `result` with it. Results can come in another order than the commands. A failed one has a `problem` code; the interface chooses its words by the code.

## What the host must do

An app in Kotlin has this already: `Sessions` in `android/core` (package `ai.hub.phone.sessions`) does all of it for any `CoreHost`, such as the hidden web view of the phone app.

- **Save:** on `save`, write the value under its key, in order and at once; on null, delete it. Give all of it back in `start`. This is what lets the core be ended at any time: a message is saved before it goes out. The values hold private text, so they belong in the private storage of the app.
- **Send safely:** choose the `message` id of a `send` and save the message before giving it to the core. If the core ends before its `result`, give it again with the same id and `again: true`; it is then never delivered twice.
- **Keys:** the pairing link and the password never appear in an event. The host keeps them in the key store of the system and passes them to `connect`.
- **Restart:** when the web view or the process ends, start it again and repeat steps 1 to 5.
- **Not in the contract:** notifications, microphone and speech, the key store, and AI Hub's signed approvals. They stay with the host. For reading aloud, `speech` gives the text.
- **Labels** are only read here. AI Hub changes them, because keep and persistent do more than set a label.
- **Requests with `route: "hub"`** belong to an AI Hub task and are answered on AI Hub's signed way; `answer` refuses them.

## Changing it

A new optional field, a new event or a new command keeps the version, so an interface ignores what it does not know. Anything else is a new version with its own schema file.
