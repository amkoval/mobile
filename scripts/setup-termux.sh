#!/data/data/com.termux/files/usr/bin/bash
# One-time setup of the AI Hub phone server in Termux. Run from this directory:
#   bash scripts/setup-termux.sh
# Installs Node.js and Termux:API's commands, the server's packages, creates the
# bearer token and a Termux:Boot script so the server starts with the phone.
set -euo pipefail
here="$(cd "$(dirname "$0")/.." && pwd)"

pkg install -y nodejs termux-api
command -v pnpm >/dev/null || npm install -g pnpm
(cd "$here" && pnpm install --prod --frozen-lockfile)

mkdir -p "$HOME/.ai-hub"
token_file="$HOME/.ai-hub/phone-token"
if [ ! -s "$token_file" ]; then
  head -c 30 /dev/urandom | base64 | tr '+/' '-_' | tr -d '=\n' > "$token_file"
  chmod 600 "$token_file"
  echo "Created the token in $token_file"
fi

mkdir -p "$HOME/.termux/boot"
cat > "$HOME/.termux/boot/ai-hub-phone" <<BOOT
#!/data/data/com.termux/files/usr/bin/sh
exec bash "$here/scripts/start.sh"
BOOT
chmod 700 "$HOME/.termux/boot/ai-hub-phone"

termux-clipboard-set < "$token_file" 2>/dev/null && echo "The token is on the clipboard; it goes into the home server's phone-token file."
echo "Start now with: bash $here/scripts/start.sh"
