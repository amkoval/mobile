# Mobile: AI Hub phone server

A small MCP server that runs in Termux on the requester's Android phone and acts on it: places calls, opens YouTube or YouTube Music, sends media keys and sets the volume. Claude and ChatGPT never reach it directly. The [hub connector](https://github.com/amkoval/akm/tree/main/objectives/ai-hub/src/claude-mcp) offers the same tools and forwards each call to this server over the tailnet. Objective: [AI Hub](https://github.com/amkoval/akm/blob/main/objectives/ai-hub/objective.md) in [akm](https://github.com/amkoval/akm).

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
