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

- To answer, the app makes its own signing key in the phone's hardware (**Make the key**). Confirm its code once in Claude or ChatGPT. The phone key alone can only read the list.
- A permission's notification has **Allow** (after unlocking, Android 12 or later) and **Deny**. A high-risk one only opens the app, which shows the full text and asks twice.
- **Commands on the home computer** that delete or change things show the whole command, its folder, its rights and who asked. **Allow** asks for the fingerprint or PIN each time and signs with a second key, the **key for commands**, which the phone's hardware uses only then. Set it up once at the end of the screen and confirm its code as above. It needs Android 11 or later and a screen lock. **Deny** is a tap. There is no Allow in the notification, by voice or in a chat. How the last commands ended stands below, with their output.
- The 20-character number under **Key for commands** is compared once when the admin service is installed on the home computer.
- **Hands-free mode** reads notices and requests aloud and hears "yes", "no" and "later", with speech recognition on the phone only. It asks at most 5 times in 10 minutes and never during a call. A yes counts only for what the hub marks as small; the rest waits for **I'm parked**. **Try the voice** asks a question that does nothing; what was said and heard is under Logs.

### System: stop running apps

**System** shows what runs on the phone and stops it, except what the phone needs and what you keep.

- **Stop N apps** stops exactly the apps on the shown list. The first time, and whenever messengers are among them, it asks. AI Hub's own listening and hands-free mode are one entry of the list.
- **Keep** (or **Choose apps to keep**) is your list of apps that are never stopped. Home screen, calls, messages, keyboard, alarm clock and the like are always kept; the screen names them.
- **Last cleanup** says what stopped, what was kept and why, and what could not be controlled, such as an app that came back.
- **AI apps, never in the background** switches on Android's "Battery usage: Restricted" for ChatGPT, Gemini, Claude and others. Android then ends their work about a minute after you leave them, also a voice chat you started yourself, and also after a restart. It does not hold the phone's assistant: **Change the phone's assistant** opens the setting for that.
- It needs **AI Hub Test Host** with wireless debugging and its switch **Let AI Hub stop other apps** ([how and limits](https://github.com/amkoval/akm/blob/main/src/ai-hub/docs/test-host.md#phone-cleanup)). Without it, the screen opens each app's page so that you can stop it by hand.
- A stopped app shows no messages, reminders or alarms until you open it again. Android does not say who started an app, so AI Hub cannot block only the starts you did not make.

### Updates

With **Update by itself** (Configuration, off at first) the app installs new builds over Wi-Fi. It reads `ai-hub-phone.apk.json` from the release, checks the SHA-256, and Android accepts only the same signing key.

CI (`.github/workflows/android.yml`) runs both and publishes the APK as the `android-latest` release on `main`. Builds are signed with a shared test key (password `android`) so each one installs over the last. The key is not in the repository: CI takes it from the secret `ANDROID_TEST_KEYSTORE_BASE64`, a local build from `~/.android/akm-test.keystore`; without it the SDK's own debug key signs and the APK does not install over the published ones. Firebase client values are in `android/firebase.properties`.

## Session core (session-core/)

Paseo sessions without an interface: connection to the computer, session list with labels and grouping, conversations, sending. One TypeScript core for the phone app and a desktop app; it uses Paseo's own client library (Apache-2.0). An interface talks to it only in JSON messages, described in [session-core/contract/README.md](session-core/contract/README.md). No app uses it yet.

```
cd session-core
pnpm install
pnpm test          # against a fake daemon; builds the bundle and runs it in Node and Chrome
pnpm run schema    # after a change of src/contract.ts
pnpm run bundle    # dist/: the page, the Node program, and NOTICES.txt, which an app must show
```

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
