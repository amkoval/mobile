# Messages of the app: core, interface and host

App contract version 1. The schema is [v1.schema.json](v1.schema.json) (JSON Schema 2020-12), made from `src/app/contract.ts` and the `contract.ts` of each module, where the fields are described. `pnpm run schema` writes it and tests compare it. What sessions say is the [session contract](../README.md); this schema points to it and does not repeat it.

The core decides, the interface draws, the host owns what only the system may do. An interface in another language needs these files and no other code of this repository:

- [examples.json](examples.json): messages that must be accepted, and in `refused` ones that must not.
- [flow.json](flow.json): one whole talk, line by line: open the dashboard, filter "Waiting for you", open an objective, open its session, go back. A test writes it from the real core, so an interface can be built and tested by playing it.

```
interface  --AppCommand-->   host  --{do: "interface", message}-->     core
interface  <--AppEvent---    host  <--{type: "interface", message}--   core
                             host  <--ask, save, result--              core
                             host  --start, window, open, stop, tell, answer-->
```

One JSON text per message, in order. The channel between core and host is the one of the [session contract](../README.md#channel), with the files `app-core.html` and `app-core.js`, or `app-core.cjs`. The interface has one channel, to the host: say a text, hear a text.

## For an interface

1. Send `attach` with the version. The answer is `shell`, the parts of every module that runs, and a `result`. A new window does the same and gets all of it again.
2. `shell` says which modules there are, which one is in front, its `path`, `route` and `params`, and whether Back leads anywhere. With `reset: true` forget every part from before: it is the answer to `attach`, also to the one a host sends for a core that started again, such as after the computer was removed. Choose the screen by `route`. When `back` is false, leave the Back key to the system.
3. `part` brings a part of a module's view state. It replaces the one before with the same module and type. Only `conversation` is put together from pieces, as the session contract says. A part with `current: false` is from before: show it, and say so. Its `problem` tells why.
4. `go` to a path, `switch` to a module, `back`. Use the paths the parts give (`path`, `coordinator`) and never build one, except by the routes in `shell`.
5. `act` for a module's actions. Every command has an `id` you choose and gets one `result`. A `problem` has a `code` and a `label` to show. `trouble` tells of a problem nobody asked for.
6. Ignore fields, parts and events you do not know.

A status is always `{code, label}`: draw the label, choose the colour by the code. The words for the codes of the session contract are in the part `labels` of `sessions`.

**An interface cannot allow a request.** `reply` answers a question, `deny` refuses (without a `note` when the entry has `refuse` in `can`: such a request is at the hub, which gives no reason to the agent, and a note is answered with `no_reason`), and `review` asks the host to open its own window, where the requester decides. The result of `review` says only that the window opened. `unavailable` means: it is answered in AI Hub. For `review` send the `id` of what waits as it is; it also says where the thing is kept, so two with the same number at the hub stay apart.

**Dictation:** offer `dictate` only when the host has a microphone, which it tells the interface at its start. The result comes when it is over, and its `text` belongs into the message field of the session where it was started. Never send it. While the part `dictation` says `listening`, show on every screen that the microphone is on, with a way to end it (`dictated`) and to drop it (`undictate`).

**Send:** choose a UUID as the `message` of a `send`. When a result is `interrupted`, the core ended during the action and it may not have been done.

### Agents in folders

The part `agents` of the module `sessions`: every agent in nested folders, a helper under the agent that started it. It comes only after the action `agents`, which a window sends once, so an interface that does not know it gets nothing new. The fields and actions are described in `src/app/modules/sessions/agents-contract.ts`.

- **When it is read:** on opening, after every change, when the app comes to the front after more than 30 seconds, and what waits also shortly after the open requests of the sessions change. Nothing polls.
- `agents` succeeds also when the hub could not be read. The part then shows what is known, with a `problem`.
- **Offer only what `can` has.** An older hub has no folders: all agents are in the folder without `id`, and `can` has no change of the hub.
- `server` null means that the computer is not known, never "this one". `waitingKnown: false` means not known, never "nothing waits".
- `lost` is there when the connection to the computer is gone for more than 5 seconds, also after a start without it, and also while the hub says that the computer runs. The states are then those of `since`. The hub is asked about the computers once then and once when the connection is back, never by a timer.
- **`readOnly`** is there when the user connected to read only. The core then refuses every change of a folder or an agent before the hub is asked, and every `can` is empty. Offer no change, also none of folders, and nothing to write or answer. Reading, the filter and opening folders stay.
- **A refusal** has its own `code`, and in `refusal` what is needed to act, such as the folder as it is now after `stale`. Keep what the user wrote. `no_answer` means that it may have been done.
- **`archive`:** ask the user first; it takes the helpers with it and cannot be taken back here. The hub refuses all of it while one of them is active or the agent is kept; say its words, in `refusal.reason`. The row goes when the computer says that the agent is archived.
- **`folder_new`:** choose a UUID as `request` and keep it while the user tries the same again; then no second folder appears.
- The filter and the opened folders are kept by the core. It takes agents in any of the chosen states, and of those the ones with one of the labels. `waitingHidden` counts who waits and is not shown.
- **`colour` of a folder:** take it modulo the number of your colours for folders. It stays the same whatever happens to other folders, so two folders can share a colour: always show the name too.
- Not there yet: starting an agent, archiving, a second computer.

### Navigation

- Each module has a history of its own. `switch` returns to where the module was; `go` to the id of a module leads to its first screen.
- `go` into another module leaves a way back: Back from a session opened from an objective leads straight to that objective, and then to the dashboard. This also holds over several modules, and after a restart.
- `switch` to another module ends that way. When the user comes to that session again by `switch`, Back leads to the session list.
- A place the host opens, such as from a notification, has the first screen of its module behind it.
- Paths are percent-encoded parts with `/` between them. The history is saved, so the app opens where it was.

## For a host

`AppHost` in `android/core` (package `ai.hub.phone.app`) does all of this for Android and Windows. An interface gets its `AppLink` and nothing else.

- **Wrap** whatever the interface says in `{"do": "interface", "message": …}`, without looking for a command in it. Only this keeps an interface from speaking as the host.
- **Start:** after `ready`, send `start` with everything saved, then `tell` `sessions` to `connect`, then `window`. `stop` before the end.
- **Save** each `save` in order and at once; null deletes. Keys are `shell` or `<module>/<key>`.
- **Answer** each `ask` exactly once. `no_hub` is for an app that has no hub yet, `not_known` for a hub that answers 503: it was reached, but has not been told yet. The core does not wait for a limited time.
- **After a crash** start again, `attach` again, and give the interface messages without a `result` once more with `again: true`. The core repeats only what is harmless and reports the others as `interrupted`.
- **Decide** what the requester allows in a window of the host, and send it with `tell`. No service and no event does that.
- **Review:** `about` says only where the thing is and which one: `inbox` with `id` and `requestId`, an entry of `GET /phone/inbox`; `item` with `id`, a recorded item that is not in that inbox; or `session`, what a provider asks within a session. The host reads from the hub what its window shows and the `check` an answer needs. It takes neither from the core. For an entry of the inbox of the kind `permission` the window can offer to refuse: `tell` sessions `refuse` with `id` as `task`, `request_id` as `request`, and the `check` of what it showed. The core sends it once, also when the button is pressed twice; after no answer it gives the same request once more after two seconds, and `no_answer` then means that it may have been done. `no_longer_open`: it was answered already, or is another one now. `use_hub`: this hub cannot do it from here.
- **Microphone:** give each piece of sound with `tell` and `sound`, in order, and the last one before the answer to `open: false`. Close it when the window leaves, the device is gone or the core ends, and `tell` `silent` if the core did not ask for that. Never save or log the sound.
- **To read only:** `tell` `read_only` before `connect`, and `connect` with `readOnly`. The first one covers the hub, also without a computer; the second one makes the computer refuse too.
- **`tell`** carries the pairing link and the password. Never log it, and never show it to the interface.

### Services

| Service | Gives | Declared by |
|---|---|---|
| `paseo` | The session core, inside the core and without a message to the host | sessions |
| `save` | Texts of this module only | dashboard, sessions |
| `objectives` | The hub's answer to `GET /phone/objectives`, as it is | dashboard |
| `hub` | One named call to the hub about folders, computers, what waits, schedules, the labels of agents, and refusing a permission. The value is `{status, body}`, also when the hub refuses. A host without it answers `unavailable` | sessions |
| `source` | One request that the host signs with the key of this page or app, or one of its two codes (`SourceCall`). Only a host that told `sessions` what it is (`source`) has it | sessions |
| `inbox`, `schedules`, `workspaces` | The same for later modules; `unavailable` until the modules exist (`GET /phone/inbox`, `/phone/schedules`, `/phone/workspaces`) | |
| `link` | Opens `http`, `https` or `mailto` outside the app | sessions |
| `review` | Opens the approval window | dashboard, sessions |
| `interface` | Which interfaces there are, which one runs, and which comes with the next window | |
| `permission` | Asks for a permission of the system: `microphone`, `notifications`. The module declares each one | |
| `dictation` | Reads whether the computer can take a dictation now, before Paseo is asked and loads its speech model. No value: it can. `low_memory`: it has too little free memory; the host sets the limit, on Windows 2 GB, or 1 GB shortly after a dictation. A host that cannot tell answers `unavailable`, and the dictation starts | sessions |
| `microphone` | Opens or closes the microphone; needs the permission `microphone` too. `unavailable` on Android | sessions |

A module gets only what it declared; anything else fails with `not_declared` before the host hears of it. There is no service that allows a request, gives a key or runs a command, and there must not be one. Changing a reminder is not a plain service either: it is a signed `POST /phone/schedules`, which the host makes after the requester has confirmed it in the host's window.

**Why `hub` is a service of named calls:** the rules for folders and refusals are the same on the web, on Android and on Windows, so the core has them once. The host keeps the key and the address, and turns each name of the closed list `HubCall` (`src/app/contract.ts`) into one route. The core cannot name a path, so it reaches nothing else at the hub. `permission_deny` refuses a request; nothing there allows one.

**The interface setting** belongs to the host: the names in it come from there. A choice counts when the window opens again. If the build lacks the chosen interface, the first one opens.

### Schedules

`sessions/schedules` is one list from two sources, both through the hub: the schedules of the agents (`HubCall` `agent_schedules`) and those of the AI Hub app (`schedules`). The parts `schedules` and `schedule` come only while one of their places is open.

- **The right** to the schedules of the agents is at the hub alone. The core never asks Paseo for `automation.manage`, which could also make, change and delete them.
- **What there is:** `run_now`, `pause` and `resume`, for a schedule of an agent. Nothing here makes, changes or deletes one, and the hub has no route for it. `readOnly` leaves only the reading.
- **Which computer:** the connected one. Without one the hub answers for its home machine; the list is read again when another computer is connected.
- **`why`** of a source says that its schedules cannot be shown there, such as by a hub that is too old. It is no error, and the other source stays.
- **`run_now`** is done when the run has started. `no_answer` means that it may have started: `doing.state` is `unknown`, a second one is refused, and after two seconds the same request is given once more with its id, so the hub does it only once. Then the schedule is read to see. What it says after the core has ended is not known; reading the list shows it.
- **`schedule_changed`:** the hub compares what was read with what is there now. The schedule was read again when this comes.
- **No timer:** the lists are read when the place is opened, one schedule after an action and when its agent starts or stops. The last runs and the texts come after the list, three at a time; until then a schedule without a name has a neutral title.

### Sources and new agents

A page or app can be confirmed on the phone as a source of the hub, and can then block other sources and ask for a new agent. The parts `sources` and `new_agent` come only after the host told `source`; without that, every action of them is `unavailable` and nothing is asked. No host has it switched on yet.

- **The key stays in the host.** It signs, and makes both codes. The core sees the source id, the codes and the hub's answers.
- **`source_confirm`** makes a request and gives it again every 5 seconds until it is decided or its time is over. The list is read when `sources_read` asks for it, and after a block.
- **`source_block`** goes with the `seq` of the list that the user saw. `list_changed`: nothing was done, and the list was read again. `no_answer`: give it again, it is the same request.
- **When it has to be confirmed:** `own.requiredFrom` is the time from which the hub answers only what is confirmed, and `own.needed` says that it has passed. It is read without a signature at the start, by `sources_read`, and again when it is 12 hours old, so that a page that stays open hears of it; after a failure not before 10 minutes. The part comes again when the time passes. None of this for a blocked source. It only informs: what counts is the refusal `source_unconfirmed`.
- **Blocked itself:** the host deletes its key and its connection to the computer, and tells `source` with `blocked`: when, and by whom.
- **`new_agent`** only asks: the phone confirms. The core compares the `card_text` of the hub, which the phone shows, with what the user wrote. `changed`: there is no code, and the user refuses it on the phone. `directory`: only the directory is written differently, and the user compares both.
- **`new_agent_choices`** reads what the form offers: the providers of the connected computer with their models and modes, and the directories of its agents. It needs only the right to read. Of a computer that is not connected nothing is known. Paseo loads the providers after its start, so they can come one after another, for at most a minute; the reason that Paseo gives for a broken one is not passed on, since it can hold paths.
- **After no answer** the state is `unknown`, and only the user sends it again, with the same id. A request is kept, so it is followed again after a restart, and never sent by that.

## Adding a module

1. A folder in `src/app/modules/`, with `contract.ts` (its parts and actions) and `module.ts` (`defineModule`).
2. One entry in `src/app/registry.ts`.
3. Its screens, in each interface.

Then `pnpm run schema`. Shell, contract and host stay as they are; `test/app/notes/` is such a module and the tests hold it to that. A module imports only its own folder, `module.ts` and the contracts; a test checks it.

Places kept free in the list, by `order`: dashboard 10, waiting 20, sessions 30, reminders 40, system 50 (Android only), settings 60. Waiting will use `inbox` and `review`, reminders `schedules`, settings `interface`. Only dashboard and sessions exist.

The dashboard's data is read in one place, `src/app/modules/dashboard/source.ts`. When the hub says that nobody has read the objectives yet (`objectives_known: false`), the last known ones stay, with `current: false` and the problem `objectives_unknown`; what waits without an objective is still fresh.

## Changing it

A new module, part, optional field, event or service keeps the version. Anything else is a new version with its own schema file. The interface and the host each name the version they were written for, and the core refuses another one.
