# Mobile: AI Hub phone

## Receiver app (android/, preferred)

A small native Android app that acts on the phone when AI Hub asks: places calls, opens YouTube or YouTube Music, sends media keys, sets the volume and reports the battery. It needs no Termux, Tasker, root or Tailscale, and the phone accepts no inbound connection:

```
Claude / ChatGPT ──https──► hub connector (Vercel) ──FCM push──► AI Hub app ──► Android
                                   ▲                                 │
                                   └──── POST /phone/result ─────────┘
```

- The hub's `phone_*` tools write `phone_commands/{id}` in Firestore and send a high-priority FCM data message. The app runs it (`android/core/Actions.kt`, same tools and arguments as the hub's `src/phone/gateway.ts`) and posts the result back over HTTPS with the phone key.
- A command lives 25 s. FCM drops it after that, the app refuses it, and the hub refuses a late answer, so a "call Anna" never fires later.
- Notices from AI Hub (`notify_user` with `push`, task notices from the home bridge) show as "AI Hub notifications", a high-importance notification channel.
- Each command shows a notification for a few seconds, which keeps Android from demoting the app's high-priority pushes.

### Install

1. Download `ai-hub-phone.apk` from the [android-latest release](https://github.com/amkoval/mobile/releases/tag/android-latest) on the phone and install it (allow installing from the browser once). Later builds install over it.
2. Open **AI Hub**, tap **Configuration**, enter the hub URL and the phone key (or open an `aihub://pair?url=…&key=…` link) and tap **Connect**. A link to another hub than the paired one connects only after you confirm it.
3. Tap **Permissions** and allow each row; a green check mark shows what is already granted. Display over other apps is needed to open YouTube or the dialer from the background.
4. Ask Claude "check my phone" (`phone_status`).
5. To play your own playlists, open one in YouTube or YouTube Music, tap **Share**, choose **AI Hub** and give it a short name. Then say "play my workout playlist", or tap it under **My playlists**. A private playlist has to be set to Unlisted to start by itself.

### Build and test

```sh
cd android
./gradlew :core:test            # platform-free logic, any JDK 17+
./gradlew :app:assembleRelease  # needs the Android SDK; CI does this
```

### What waits for you

**Waiting for you** lists the permissions and questions of your AI Hub tasks, messages a session keeps for you, and what runs. An `https://` address in a message opens with a tap. The home-screen widget shows the same in short.

- A kept message (a session's `notify_user` with `keep`, when you asked it to push something important) comes as a notification that opens this screen. It stays until you type a **Reply** or tap **Done**; the session reads your reply.

- A sign-in on the home computer can wait for a code, such as `gcloud.login`. The app shows the link and a field for the code. It does so only for a sign-in you allowed on this phone in the last 20 minutes and only for Google's own page. The code is encrypted for the home computer and is not stored on the phone.

- To answer, the app makes its own signing key in the phone's hardware (**Make the key**). Confirm its code once in Claude or ChatGPT. The phone key alone can only read the list.
- A permission's notification has **Allow** (after unlocking, Android 12 or later) and **Deny**. A high-risk one only opens the app, which shows the full text and asks twice.
- **Commands on the home computer** that delete or change things show the whole command, its folder, its rights and who asked. **Allow** asks for the fingerprint or PIN each time and signs with a second key, the **key for commands**, which the phone's hardware uses only then. Set it up once at the end of the screen and confirm its code as above. It needs Android 11 or later and a screen lock. **Deny** is a tap. There is no Allow in the notification, by voice or in a chat. How the last commands ended stands below, with their output.
- The 20-character number under **Key for commands** is compared once when the admin service is installed on the home computer.
- **Hands-free mode** reads notices and requests aloud and hears "yes", "no" and "later", with speech recognition on the phone only. It asks at most 5 times in 10 minutes and never during a call. A yes counts only for what the hub marks as small; the rest waits for **I'm parked**. **Try the voice** asks a question that does nothing; what was said and heard is under Logs.

### Agent limits: who uses them, and who goes first

**Inbox > Agent limits** shows the units, the running agents and the starts of the last hour against their limits, the projects that wait because of a limit, and the agents of each project.

- **Archive** is offered for an agent that does not work. It asks first, names the agent, and gives its units back. Nothing is deleted.
- **Who goes first** is your order of the projects. When there is no room for all, a refused project of the order goes before the ones below it for up to 15 minutes. It stops nothing.
- **Raise for today** raises the units and the agents at once, up to the most that the home computer allows. It ends by itself at the end of the day.
- The order and the raise are signed with this phone's key, so the key must be approved. The home computer takes them over within 5 minutes.

### System: what runs, and stopping it

**System** has two parts. **What runs** only looks. **Stop apps** stops one app, or everything that runs except what the phone needs and what you keep.

The rights for this are in a second app. **AI Hub Admin** ([how](https://github.com/amkoval/akm/blob/main/src/ai-hub/docs/admin.md)) is used whenever it is installed and has the certificate that `android/admin.properties` names; it shows its own question before each stop or restriction. Otherwise AI Hub uses **AI Hub Test Host**. That setting is still empty, so for now it always does.

**What runs** lists every app and process without a filter:

- **Ongoing work** comes first: what an app declares to Android, such as a phone call, the microphone or media. A tap on an app shows its processes and which one does the work.
- Then come the other running apps, those idle in memory, and Android's own parts in a closed group.
- It looks again every 5 seconds while it is open. It changes and records nothing, and does not look in the background. With TalkBack it looks only when you tap **Look again**.
- It says what Android does not show, so the list does not pass for complete.
- It needs wireless debugging and, in AI Hub Admin, the switch **See what runs**; in Test Host **Let AI Hub see what runs**, or the one for stopping.

**Stop apps:**

- **Stop N apps** stops exactly the apps on the shown list. The first time, and whenever messengers are among them, it asks. AI Hub's own listening and hands-free mode are one entry of the list.
- **Stop** beside an app stops only that one, with the same question. What became of it stands in its row, which keeps its place until the screen looks anew; **Last cleanup** stays that of the last **Stop N apps**.
- **Keep** (or **Choose apps to keep**) is your list of apps that **Stop N apps** leaves running. Their own **Stop** still works, and they stay on the list. Home screen, calls, messages, keyboard, alarm clock and the like can never be stopped; the screen names them.
- **Last cleanup** says what stopped, what was kept and why, and what could not be controlled, such as an app that came back.
- **AI apps, never in the background** switches on Android's "Battery usage: Restricted" for ChatGPT, Gemini, Claude and others. Android then ends their work about a minute after you leave them, also a voice chat you started yourself, and also after a restart. It does not hold the phone's assistant: **Change the phone's assistant** opens the setting for that.
- It needs wireless debugging and, in AI Hub Admin, the switch **Stop and restrict apps**; in Test Host **Let AI Hub stop other apps** ([how and limits](https://github.com/amkoval/akm/blob/main/src/ai-hub/docs/test-host.md#phone-cleanup)). Without it, the screen opens each app's page so that you can stop it by hand.
- When something is missing, both parts say in numbered steps what to do for the reason that applies: pair, turn on wireless debugging, turn on the switch, install or update. Any other reason is shown in its own words. The screen looks again when you come back to it.
- A stopped app shows no messages, reminders or alarms until you open it again. Android does not say who started an app, so AI Hub cannot block only the starts you did not make.

### Updates

With **Update by itself** (Configuration, off at first) the app installs new builds over Wi-Fi. It reads `ai-hub-phone.apk.json` from the release, checks the SHA-256, and Android accepts only the same signing key. When AI Hub Admin is installed and its switch for updating AI Hub is on, Admin does this instead.

CI (`.github/workflows/android.yml`) runs both and publishes the APK as the `android-latest` release on `main`. Builds are signed with a shared test key (password `android`) so each one installs over the last. The key is not in the repository: CI takes it from the secret `ANDROID_TEST_KEYSTORE_BASE64`, a local build from `~/.android/akm-test.keystore`; without it the SDK's own debug key signs and the APK does not install over the published ones. Firebase client values are in `android/firebase.properties`.

## Session core (session-core/)

Paseo sessions without an interface: connection to the computer, session list with labels and grouping, conversations, sending. One TypeScript core for Android and Windows; it uses Paseo's own client library (Apache-2.0). An interface talks to it only in JSON messages, described in [session-core/contract/README.md](session-core/contract/README.md). AI Hub Preview below uses it; the AI Hub phone app does not contain it.

**App core** (`src/app/`, used by [AI Hub Preview](#ai-hub-preview-compose-android-and-windows)): the whole app without its screens. It has modules (Dashboard and Sessions), navigation with Back, view state and actions, so that two interfaces can show the same app. Its messages, and how to add a module, are in [session-core/contract/app/README.md](session-core/contract/app/README.md). The host side is `AppHost` in `android/core` (package `ai.hub.phone.app`). Interface code belongs in the package `ai.hub.app.ui` and gets only an `AppLink`: `ArchitectureTest` in `android/core` fails when it reaches the hub client, Paseo, keys, storage or the network.

```
cd session-core
pnpm install
pnpm test          # against a fake daemon; builds the bundle and runs it in Node and Chrome
pnpm run schema    # after a change of a contract.ts
pnpm run bundle    # dist/: the pages, the Node programs, and NOTICES.txt, which an app must show
```

## AI Hub Preview (compose/, Android and Windows)

The new interface, beside today's app and not yet for daily use: the dashboard with its objectives, and the sessions with their list, conversations, writing, drafts and Stop. On Android it is an app of its own (`ai.hub.preview`, shown as **AI Hub Compose**), so today's app stays as it is.

- `compose/ui`: the screens, the same files on both systems. They get only an `AppLink`; `ArchitectureTest` checks that.
- `Theme.kt` in `compose/ui` holds all colours (light and dark), text sizes, spacing, corners and the least size of a button. Screens take them from there. A test checks the contrast: 4.5 to 1 for text, 3 to 1 for marks and the edges of fields. The dot of a session only repeats what the words beside it say.
- `compose/host`: the window around them, with the connections and the approval of a session's request. It belongs to the host, so no screen can allow anything.
- `android/preview` and `desktop/app`: the two apps. `android/host`: the hidden web view and the Keystore on Android.
- **Connections** in the app also shows the version of the build and the licences: `NOTICES.txt` of the core, and a list that the build makes from the libraries it really uses (`compose/licences/`). The build fails when a library has another licence than Apache 2.0, or MIT without its text in `compose/licences/`, or when Skiko, which contains Skia, changes: look at the new one and add its text.

Writing a message: Enter sends it and Shift+Enter adds a new line, on Windows and with a hardware keyboard on Android; Ctrl+Enter sends too. An on-screen keyboard keeps its new-line key, and the Send button sends. On Windows an Enter that ends a word of an input method does not send. The field is empty as soon as the message is sent, and the text comes back if the app core refuses it. A text that was not sent stays with its session, also after a restart.

In a conversation, what the agent did between two answers is one line, such as "2 steps: ls -la · 1 failed". It opens to the single steps, and a failed or running step is told on it while it is closed. Text is at most 720 dp wide.

The dashboard is in order of what the user can do: what waits for them, what is in progress, what is planned, and what is finished. Its title and the number at **Dashboard** count what waits, whatever the filter shows. The number is read again when a request of a session comes or is answered; other news shows when the dashboard is opened. In a wide window without an open session, **Sessions** shows what waits, what failed and what is running.

The list of the sessions is a drawer: the button at its top, or Ctrl+B, closes and opens it. In a wide window it stands beside the conversation until it is closed; in a narrow one it slides over the conversation and closes after a choice. Its edge makes it wider or narrower, by dragging or with the arrow keys, Home and End. **Chat text size** at the top of a conversation, or Ctrl+Shift with full stop or comma, changes only the messages and the message field. Until it is set it follows the app; then it no longer changes with the text size of the app, but still with that of the system. `Look` holds these settings, and the host keeps them on this device: the app core does not get them.

**Dictation**, on Windows only and in English: the microphone beside the message field opens the microphone. A bar on every screen says while it is on, with **Stop and write** and **Discard**. The text goes to the cursor in the message field of the session where it was started, also when another one is open by then. It is never sent by itself, and nothing that is said answers a request. The sound goes to Paseo on the paired computer, over the same protected connection as the messages, and Paseo writes it down there with the speech model it is set up with; the app keeps no sound. It needs Dictation switched on in Paseo's settings, which the app does not change. It does not start while this PC has less than 2 GB of free memory, because the speech model needs up to 1.4 GB; the app then says so. Within 4 minutes of the last dictation 1 GB is enough, since Paseo still has the model loaded. A dictation ends after 5 minutes, or when the window is minimized, and what was said until then is written.

What it does not do:

- It has no push, phone commands or wake word, and on Android asks only for the internet permission.
- It is not a device of the hub. With the phone key it only reads, and it answers nothing there: a request of the hub says to answer it in the AI Hub app. A request of a session on the paired computer can be answered in the host's window.

### Connect the phone with a code

On the computer, open **Connections**, then **Connect your phone** and **Show the code**. Read the code with the camera app of the phone. The preview there shows what it would connect and what that replaces, and saves nothing before **Connect**. It needs no camera permission. If a camera shows only a text, copy it and paste it into the first field of Connections on the phone, which asks in the same way.

The code holds a link, `aihub-preview://connect#v=1&hub=…&key=…&computer=…&password=…`, with what is connected on the computer. `PhoneLink` in `android/core` makes and checks it: it refuses unknown, double or missing fields, another version, an address without encryption, and more than 1200 characters. An address that works only on the computer itself is left out, and the window says so.

- **The code is as good as the keys in it.** It cannot expire by itself: a photo of it works until the phone key, the pairing of Paseo and its password are changed. So the window warns first, and hides the code after 2 minutes, after 5 seconds in which another window is in use, and when it is closed. It is not written to a file or a log, nor to the clipboard except with **Copy link** below, and the app core does not get it.
- **Copy link**, on Windows only, is for a device without a camera. It asks first, and never shows the link. After 60 seconds, and when the app ends, the link is taken off the clipboard if it is still there. It is kept out of the clipboard history and the cloud clipboard of Windows; if that is not possible, nothing is copied. Any program on the PC can read the clipboard in that minute, and if the app is ended by force the link stays there.
- **On the phone** a window of its own takes the link and ends at once, so the link does not come back after a rotation, a restart or from the recent apps. Everything is in the fragment of the link, which Android leaves out of its log. What was not confirmed is forgotten when the app is left. A text that was copied stays in the clipboard of the phone until something else is copied.
- **What is left:** any other app on the phone can register the same scheme. Android then asks which app to open, or opens the other one if this app is not installed, and that app gets the keys. The camera app reads them too. An Android App Link would close the first gap, but needs a web address of ours that Android can verify. Until there is one, use the code only on a phone whose apps you trust. The other way round, anybody can make such a code, which is why the phone asks.

### Android (android/preview, android/host)

Install `ai-hub-preview.apk` from the [ai-hub-preview-android-latest release](https://github.com/amkoval/mobile/releases/tag/ai-hub-preview-android-latest). Later builds install over it; **Get the newest build** under Connections opens the download. `.github/workflows/preview-android.yml` builds it from `main`, signed with the same test key as the AI Hub app, and only checks pull requests.

- **Hidden web view:** `WebViewHost` answers only the two packaged files and refuses every other request. The page's security policy lets it connect to the relay of the paired computer only. It needs Android System WebView 111 or later.
- **What is saved:** drafts and unsent messages are in the app's private storage, the pairing link, password and phone key encrypted with a key of the Android Keystore. All stay out of backups.
- **In the background:** the core ends 5 minutes after the window was left, and Android may stop its connection before that. An unsent message goes out the next time the core runs.

`WebViewHostTest` in `android/host` runs the real web view and Keystore against the fake daemon, on an emulator, and starts the app core there too. CI only builds it. It wipes nothing but its own test data:

```sh
(cd session-core && node test/daemon.ts)   # keep it running; it prints offer, relay and controls
adb reverse tcp:<relay> tcp:<relay> && adb reverse tcp:<controls> tcp:<controls>
cd android && ./gradlew :host:installDebugAndroidTest
adb shell "am instrument -w -e offer '<offer>' -e relay <relay> -e controls <controls> ai.hub.phone.host.test/androidx.test.runner.AndroidJUnitRunner"
```

`PreviewTest` in `android/preview` runs the whole app on an emulator against the invented computer, and opens a link with invented keys. It clears the preview's connections. CI only builds it:

```sh
cd session-core && node_modules/.bin/esbuild ../desktop/sample/computer.ts --bundle --platform=node --outfile=/tmp/computer.cjs
node /tmp/computer.cjs                     # keep it running; it prints offer, hub and ports
adb reverse tcp:<port> tcp:<port>          # for each of the ports
cd android && ./gradlew :preview:installDebug :preview:installDebugAndroidTest
adb shell pm clear ai.hub.preview          # it opens where it was left, and the test starts at the dashboard
adb shell "am instrument -w -e offer '<offer>' -e hub '<hub>' -e class ai.hub.preview.PreviewTest#theWholeAppWorks ai.hub.preview.test/androidx.test.runner.AndroidJUnitRunner"  # then clear it and run #connectsWithTheCodeOfTheComputer
```

### Windows (desktop/)

It runs the app core in Node beside it, through the same Kotlin host as on Android (`AppHost` in `android/core`). Ctrl with plus, minus and 0 changes the text size; Escape goes back.

- `desktop/host`: starts the core and starts it again after a crash. Node belongs to a Windows job object, so it ends with the app however the app ends. The pairing link and password are in one file protected by Windows for this user (DPAPI). They reach Node only over its standard input, never on a command line or in an environment variable.
- `desktop/app`: the window, and the folder it is started from.
- **A second interface, Bézier,** is a .NET program built elsewhere, with a window of its own. This repository has only its host, `OutsideWindow`: it gives the program the app's messages in lines, as an interface gets them, and nothing else. Connections and "Allow this?" stay windows of the app, which open in front of it. Give the build the program with `-Pbezier=<its .dll>`, or `install.ps1 -Bezier <its .dll>`; without it, or without .NET in Program Files, the app has only Compose. The program's own licences are not in the list under **Licences** yet.
- **Choosing it:** **Connections**, **Interface**, then **Open it now**. The core, the connections and the drafts stay. When the program does not start, ends with an error or says nothing for 30 seconds, Compose opens and says so: Smart App Control can block the unsigned program. The choice stays, so the next start tries it again.
- Saved values are in `%LOCALAPPDATA%\AI Hub`. Drafts and unsent messages there are plain text, which other users of the computer cannot read but every program of this user can. DPAPI does not keep the pairing from such a program either.

**Install or update** it for this user from a checkout; it needs Node 22 or later, pnpm and JDK 21, and no administrator rights:

```
powershell -ExecutionPolicy Bypass -File desktop\install.ps1
```

It goes into `%LOCALAPPDATA%\Programs\AI Hub Preview`, with an entry in the Start menu. The icon is made from the one of the Android app. The app and the entry have the same AppUserModelID, `ai.hub.preview`, so the taskbar groups them although the program is Java's own `javaw.exe`. An update keeps the pairing and the drafts, asks to close a running app, and leaves the installed version in place when the build fails. To remove it, delete that folder and the entry, and `%LOCALAPPDATA%\AI Hub` for what it saved.

It is a build of its own beside `android/`, and needs Windows, JDK 21 and Node 22 or later:

```
cd session-core && pnpm install && pnpm run bundle && cd ..\android
.\gradlew -p ..\desktop :core:test                       # the contracts, the host of the app core, the architecture
.\gradlew -p ..\desktop :host:test                       # against the fake daemon: crash, restart, killing the app
.\gradlew -p ..\desktop :ui:test :app:test              # the screens, and the whole app; pictures in desktop/app/build/pictures
.\gradlew -p ..\desktop :app:dist -Pto=D:\ai-hub-sample  # the app with an invented computer
D:\ai-hub-sample\start-sample.cmd
```

The app has no program file of its own, because Smart App Control can block an unsigned one: Microsoft's signed Java starts it. The folder cannot be moved after the build.

## Messages of the hub part (hub-contract/)

A design, not in use yet: what an interface sees of requests, commands and questions, and why it can never allow one itself. See [hub-contract/README.md](hub-contract/README.md).

## Termux phone server (older, tailnet)

The first version: a small MCP server that runs in Termux on the requester's Android phone and acts on it: places calls, opens YouTube or YouTube Music, sends media keys and sets the volume. Claude and ChatGPT never reach it directly. The [hub connector](https://github.com/amkoval/akm/tree/main/objectives/ai-hub/src/claude-mcp) offers the same tools and forwards each call to this server over the tailnet. Objective: [AI Hub](https://github.com/amkoval/akm/blob/main/objectives/ai-hub/objective.md) in [akm](https://github.com/amkoval/akm).

```
Claude / ChatGPT ──https (Funnel)──► hub connector on the home server ──tailnet──► phone server in Termux ──► Android
```

## Why this shape

- Chat apps call connectors from their own cloud, so a connector needs a public HTTPS URL. The Tailscale Android app has no Funnel, so the phone cannot publish one without another tunnel, and each app would need a second connector.
- The hub already has a public URL and OAuth. Forwarding over the tailnet gives an immediate result (done, or "the phone did not answer"), and a command never runs hours late, as a queued "call Anna" could through Firestore.
- Being an MCP server, the phone server can also be added directly to agents on the tailnet, such as Claude Code on the home machine.

## Tools

| Tool | Does | Needs |
| --- | --- | --- |
| `phone_call` | Calls a number, or a contact found by name. Several matching numbers return the list instead of calling | Termux:API, phone and contacts permissions |
| `phone_play` | Opens a link (YouTube app by default); with only a query, YouTube Music plays the best match, YouTube shows search results | "Display over other apps" for Termux |
| `phone_media` | `play`, `pause`, `play_pause`, `next`, `previous`, `stop` for whatever app is playing | Tasker profile (default) or Shizuku |
| `phone_volume` | Media volume in percent | Termux:API |
| `phone_status` | Answers when the phone is reachable; battery | Termux:API |

Commands run with `execFile`, never through a shell; numbers and links are checked first.

## Media keys

Termux:API has no media keys, so `phone_media` goes through one of two helpers (`AI_HUB_PHONE_MEDIA`):

- `tasker` (default): the server sends the broadcast `ai.hub.phone.MEDIA` with the extra `command`. A Tasker profile runs it with Tasker's Media Control action, which uses the player's notification and needs no root.
  - Profile: Event → System → Intent Received, Action `ai.hub.phone.MEDIA`.
  - Task: one Media Control action per command, each with an If on `%command` (`next` → Next, `previous` → Previous, `play` → Play, `pause` → Pause, `play_pause` → Toggle Pause, `stop` → Stop), with "Use Notification If Available" on.
  - Tasker needs notification access for this.
- `shizuku`: runs `rish -c "cmd media_session dispatch <key>"` with shell rights from Shizuku. `AI_HUB_PHONE_RISH` is the path to `rish` (default `rish` on the PATH). Shizuku must be started again after each reboot without root.

## Settings

| Variable | Meaning |
| --- | --- |
| `AI_HUB_PHONE_TOKEN` or `AI_HUB_PHONE_TOKEN_FILE` | Bearer token the hub sends, 24+ characters. Default file `~/.ai-hub/phone-token` (the setup script creates it) |
| `AI_HUB_PHONE_MEDIA` | `tasker` (default) or `shizuku` |
| `AI_HUB_PHONE_RISH` | Path to Shizuku's `rish` |
| `AI_HUB_PHONE_HOST` / `PORT` | Listen address, default `0.0.0.0:8790`. The tailnet carries the traffic; the token guards it on any other network |

`scripts/start.sh` reads optional `~/.ai-hub/phone.env` (`NAME=value` lines).

## Set up on the phone

1. Install from F-Droid (all from the same source): Termux, Termux:API, Termux:Boot. Install Tailscale from the Play Store and sign in to the tailnet. For media keys, Tasker.
2. In Termux: `pkg install -y git gh && gh auth login`, then `gh repo clone amkoval/mobile ~/mobile && cd ~/mobile`.
3. `bash scripts/setup-termux.sh` installs Node.js, the packages, the token and the Termux:Boot script.
4. Android settings: Termux "Display over other apps"; Termux:API phone and contacts permissions (asked on first use); battery "Unrestricted" for Termux, Termux:API and Tailscale; open Termux:Boot once.
5. `bash scripts/start.sh &` starts it now; after a reboot Termux:Boot starts it.

On the home server, `AI_HUB_PHONE_URL` (`http://<phone>.<tailnet>.ts.net:8790/mcp`) and the token file go into the hub's settings; see the [connector README](https://github.com/amkoval/akm/blob/main/objectives/ai-hub/src/claude-mcp/README.md#phone).

## Test

```sh
pnpm install
pnpm test        # every tool over Streamable HTTP with a fake Termux
pnpm typecheck
```

The tool names and arguments must match the hub connector's `src/phone/gateway.ts` in akm. The source is TypeScript that Node runs directly (type stripping, Node 22.18+), so the phone needs no build step.
