#!/usr/bin/env bash
# One-time ROOT setup of the homelab for smp.cuzzilla.fun. The owner runs it; Claude has no sudo.
#   ssh -t <user>@<homelab> 'sudo bash ~/smp/deploy/homelab-root.sh'
# Idempotent: safe to re-run (e.g. after updating nginx/mc.conf). Asks once for the Cloudflare API token
# (input hidden, stored root-only in /root/.cloudflare.ini, never in the repo).
set -euo pipefail
[[ $EUID -eq 0 ]] || { echo "run with sudo" >&2; exit 1; }
USER_NAME="${SUDO_USER:?run with sudo from your normal user}"
REPO="$(cd "$(dirname "$0")/.." && pwd)"
DOMAIN="play.smp.cuzzilla.fun"
step() { printf '\n\033[1;32m== %s\033[0m\n' "$*"; }

step "1/6 packages: docker compose plugin, certbot + Cloudflare DNS plugin"
pacman -S --needed --noconfirm docker-compose certbot certbot-dns-cloudflare

step "2/6 let $USER_NAME run docker (log in again afterwards)"
usermod -aG docker "$USER_NAME"
systemctl enable --now docker >/dev/null

DATA_ROOT="${SMP_DATA_ROOT:-/mnt/smp}"   # the big disk's folder: pass SMP_DATA_ROOT=... (machine specifics stay local)
step "3/6 data dir on the big disk (world, server data, backups): $DATA_ROOT"
install -d -o "$USER_NAME" -g "$USER_NAME" -m 755 "$DATA_ROOT"

step "3b/6 web root for the game client (filled later by ./ops.sh push-client, as $USER_NAME)"
install -d -m 755 /var/www/mc
install -d -o "$USER_NAME" -g "$USER_NAME" -m 755 /var/www/mc/game
install -d -o "$USER_NAME" -g "$USER_NAME" -m 755 /var/www/mc/download   # ./ops.sh archive (season end)

step "4/6 TLS certificate for $DOMAIN (Let's Encrypt, DNS-01 via Cloudflare: no inbound port needed)"
if [[ ! -s /root/.cloudflare.ini ]]; then
  read -rsp "Cloudflare API token (Edit zone DNS, zone cuzzilla.fun) [input hidden]: " TOKEN; echo
  [[ -n "$TOKEN" ]] || { echo "no token given" >&2; exit 1; }
  install -m 600 /dev/null /root/.cloudflare.ini
  printf 'dns_cloudflare_api_token = %s\n' "$TOKEN" > /root/.cloudflare.ini
  unset TOKEN
fi
if [[ ! -d "/etc/letsencrypt/live/$DOMAIN" ]]; then
  certbot certonly --non-interactive --agree-tos --register-unsafely-without-email \
    --dns-cloudflare --dns-cloudflare-credentials /root/.cloudflare.ini --dns-cloudflare-propagation-seconds 30 \
    --deploy-hook "systemctl reload nginx" -d "$DOMAIN"
fi
systemctl enable --now certbot-renew.timer >/dev/null

step "5/6 nginx site on :8443 (from the repo's nginx/mc.conf + nginx/smp-csp.conf)"
install -m 644 "$REPO/nginx/smp-csp.conf" /etc/nginx/smp-csp.conf
install -m 644 "$REPO/nginx/mc.conf" /etc/nginx/sites-enabled/smp
nginx -t
systemctl reload nginx
if command -v ufw >/dev/null && ufw status | grep -q "Status: active"; then
  ufw allow 8443/tcp comment "smp.cuzzilla.fun (nginx)" >/dev/null && echo "ufw: allowed 8443/tcp"
fi

step "6/6 let $USER_NAME (Claude) test, reload and sync the repo's nginx config without a password, nothing else"
# smp-nginx-sync: root-owned copy (the repo can't change the helper itself); copies only nginx/mc.conf +
# nginx/smp-csp.conf, tests, reloads, rolls back on a failed test (deploy/smp-nginx-sync.sh).
sed "s|@@REPO@@|$REPO|" "$REPO/deploy/smp-nginx-sync.sh" > /usr/local/sbin/smp-nginx-sync
chown root:root /usr/local/sbin/smp-nginx-sync
chmod 755 /usr/local/sbin/smp-nginx-sync
cat > /etc/sudoers.d/smp-nginx <<SUDO
$USER_NAME ALL=(root) NOPASSWD: /usr/bin/nginx -t, /usr/bin/systemctl reload nginx, /usr/local/sbin/smp-nginx-sync ""
SUDO
chmod 440 /etc/sudoers.d/smp-nginx
visudo -cf /etc/sudoers.d/smp-nginx >/dev/null

echo
echo "done. Open a NEW ssh session so the docker group applies. Nothing is exposed until the router forwards TCP 8443."
