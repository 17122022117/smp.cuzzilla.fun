#!/usr/bin/env bash
# Root helper (installed by deploy/homelab-root.sh as /usr/local/sbin/smp-nginx-sync, root-owned): copy ONLY the
# repo's nginx/mc.conf + nginx/smp-csp.conf into /etc/nginx, test, reload; on a failed test the previous files are
# put back and nginx is left as it was. Claude may run exactly this via sudoers (owner, 2026-12-05). No arguments.
set -euo pipefail
REPO="@@REPO@@"                       # baked in at install time
[[ $EUID -eq 0 ]] || { echo "run with sudo" >&2; exit 1; }
[[ $# -eq 0 ]] || { echo "smp-nginx-sync takes no arguments" >&2; exit 2; }
SITE=/etc/nginx/sites-enabled/smp CSP=/etc/nginx/smp-csp.conf
for f in "$REPO/nginx/mc.conf" "$REPO/nginx/smp-csp.conf"; do
  [[ -f "$f" && ! -L "$f" ]] || { echo "missing or symlinked: $f" >&2; exit 1; }
done
backup="$(mktemp -d)"; trap 'rm -rf "$backup"' EXIT
cp -a "$SITE" "$backup/site"; cp -a "$CSP" "$backup/csp"
install -m 644 -o root -g root "$REPO/nginx/smp-csp.conf" "$CSP"
install -m 644 -o root -g root "$REPO/nginx/mc.conf" "$SITE"
if nginx -t 2>&1; then
  systemctl reload nginx
  echo "smp-nginx-sync: new config live"
else
  cp -a "$backup/site" "$SITE"; cp -a "$backup/csp" "$CSP"
  nginx -t >/dev/null 2>&1 && echo "smp-nginx-sync: test FAILED, previous config restored (nginx not reloaded)" >&2
  exit 1
fi
