#!/data/data/com.termux/files/usr/bin/bash
# Runs the phone server and restarts it if it stops. Keeps the CPU awake for Termux.
# Settings: optional ~/.ai-hub/phone.env with NAME=value lines (AI_HUB_PHONE_MEDIA, PORT, ...).
here="$(cd "$(dirname "$0")/.." && pwd)"
termux-wake-lock
[ -f "$HOME/.ai-hub/phone.env" ] && set -a && . "$HOME/.ai-hub/phone.env" && set +a
log="$HOME/.ai-hub/phone.log"
while true; do
  echo "$(date -Is) starting" >> "$log"
  (cd "$here" && node src/main.ts) >> "$log" 2>&1
  sleep 5
done
