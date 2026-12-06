#!/usr/bin/env bash
# Deploy the heartbeat Worker from this machine (wrangler logged in to the owner's Cloudflare account).
# The bot token + owner ID are piped straight from the homelab .env into Worker secrets: never printed, never on disk here.
set -euo pipefail
cd "$(dirname "$0")"
WR=../teaser/node_modules/.bin/wrangler
[[ -x "$WR" ]] || { echo "run 'npm ci' in ../teaser first (it has wrangler)"; exit 1; }
node --test test/
"$WR" deploy
for k in DISCORD_BOT_TOKEN DISCORD_OWNER_ID; do
  ssh homelab "sed -n 's/^$k=//p' ~/smp/.env | tail -1 | tr -d '\n'" | "$WR" secret put "$k" >/dev/null
  echo "secret $k set"
done
echo "heartbeat deployed: cron every 5 min (logs: $WR tail smp-heartbeat)"
