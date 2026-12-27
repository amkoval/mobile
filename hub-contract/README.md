# Messages between the hub part and an interface

Contract version 1. **A design: nothing implements it yet.** The schema is [v1.schema.json](v1.schema.json) (JSON Schema 2020-12), made from [contract.ts](contract.ts), where the fields are described; [examples.json](examples.json) has a message of each kind. It covers what waits for the requester: requests, commands, questions, kept messages, and how commands ended. Paseo sessions have [their own contract](../session-core/contract/README.md).

The *host* is the native part of the app: Kotlin on Android and Windows. It talks to the hub, holds the keys and draws the approval window. The *interface* draws everything else and can be replaced, such as by the engine.

It builds on the approval of commands on the phone (AI Hub task contract 1.16).

## What the interface sees, and what it cannot do

It sees the whole text of each item, its risk and expiry, what can be done with it here, whether the keys of this device are ready, and how an answer and a command ended.

| It can never | Because |
|---|---|
| Allow anything | There is no command for it. `review` opens the host's own window; only a tap there allows |
| Skip the system's prompt where one is needed | The key that allows needs the fingerprint, PIN or Windows Hello for each signature. The system enforces this, not our code |
| Choose or change the text that is signed | `review` and `deny` carry an item id only. The host takes everything else from its own copy of the inbox. A command with any other field is refused |
| Show one text and have another allowed | The requester reads the text again in the host's window, right before allowing |
| Pretend an answer was spoken, or date it | The host sets `via` and the time |
| See a key, a signature, the signed text, the hub's address, the pairing or a key's code | They are in no event. A false code on screen could get a foreign key approved, so the host shows it |
| Raise a right of this device | `can` and `allow` are for showing. Host and hub check again |

**What it still can do wrong:** show a false text or risk in its own list, deny, close a message, or send a reply the requester did not write. A reply is therefore never an approval, for the hub as for the agent that reads it.

**What this does not protect against:** the messages are a boundary between parts of our own code. Host and interface share one process, so harmful code inside the interface could call the host's parts directly and sign denials and replies with the key that needs no prompt. It still could not sign with the key that needs one. On Windows an agent with administrator rights could type into the Hello dialog, which is why destructive commands stay on the phone.

## Who may allow what

Decided by the requester: destructive and admin commands on the phone only; low and medium risk also on the desktop, with the Hello PIN each time.

| Item | Phone | Desktop |
|---|---|---|
| `command`, or `confirm` in the hub's inbox, whatever its risk | Host window, then fingerprint or PIN | `where: phone`; deny only |
| `request`, high or unknown risk | Host window, asks twice, as today | `where: phone`; deny only |
| `request`, low or medium risk | Host window, one tap, no prompt, as today | Host window, then the Hello PIN, each time |
| `question`, `message` | Reply or done, no prompt | The same |

## Course

1. The host sends `ready`; the interface sends `start`. `hub`, `inbox` and the kept `draft`s follow.
2. `inbox` brings everything each time. Draw `items` in their order, with a button for each entry of `can`. For `where: phone` say "approve it on your phone".
3. `deny`, `reply`, `done`: the `result` comes when the hub accepted it. `failed` stays at the item when it did not.
4. `review`: the `result` says that the window is open; `approval` tells the steps. Only one can be open at a time.
5. `wake` when the app comes to the front, `background` when it leaves.

Every command has an `id` chosen by the interface and gets exactly one `result`.

Notifications, the widget, hands-free mode and its spoken answers belong to the host and do not pass through these messages.

## The signing step

For `review` the host does this itself:

1. It finds the item in its own copy of the inbox and checks again: right of this device, key approved, not expired, text intact.
2. It opens its own window with the whole text, title, risk and expiry. On Android the Allow button ignores touches while another app covers it.
3. On Allow it builds the text to sign once (`SignedAnswer` in the schema), before the system's prompt, so nothing can change it afterwards.
4. The system's prompt opens, and the key signs exactly this text. The prompt itself shows at most the title: Android names the task, Windows Hello shows nothing of the request. It proves that the requester was there; the window of step 2 is what he agreed to.
5. It sends text and signature. The hub takes them for two minutes after the time of step 3, so the host closes a prompt left open before that.
6. Nothing is kept for later. When no reply comes, the step is `closed` with `unsure`, and the host reads the inbox again.

`deny`, `reply` and `done` are built and signed the same way, without window and prompt, with the other key. The hub checks every answer again; for commands the bridge or the admin service on the home computer checks the signature itself.

## What the hub needs first

- **Named devices with rights.** Today the hub knows one phone with two keys, and takes the key with a prompt for commands only. For the desktop it must take that device's key for low and medium risk, and refuse its allow for anything else.
- **`check` over the shown text.** For a command it is the SHA-256 of the whole text, so the host sees when the text was changed on its way. For a task's request it is a shortened hash, which can be compared too. For a Claude Code request it is an id that does not depend on the text, so the host cannot notice a changed text. Use the SHA-256 of the text for all of them before the desktop may allow any.

## Changing it

A new optional field, event or command keeps the version, and an interface ignores what it does not know. A new way to allow, or anything else, is a new version with its own schema file. After a change of `contract.ts` run `pnpm run hub-contract` in the root folder; a test compares the schema.
