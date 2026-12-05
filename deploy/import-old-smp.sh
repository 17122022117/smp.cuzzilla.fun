#!/usr/bin/env bash
# Copy last year's server (the "Season 0" museum, docs/QOL3-PLAN.md package M) into the smp data dir. The owner runs
# it once; the old files belong to another Linux user, hence sudo.
#   ssh -t <user>@<homelab> 'sudo bash ~/smp/deploy/import-old-smp.sh'
# READ-ONLY on the source: it only reads the old server dir (asked; path in docs/HOMELAB.local.md) and writes a separate copy owned by the smp user.
# Idempotent: re-running refreshes the copy (rsync), nothing in the source changes.
set -euo pipefail
[[ $EUID -eq 0 ]] || { echo "run with sudo" >&2; exit 1; }
USER_NAME="${SUDO_USER:?run with sudo from your normal user}"
REPO="$(cd "$(dirname "$0")/.." && pwd)"
SRC="${OLD_SMP:-}"
[[ -n "$SRC" ]] || read -rp "Old server folder (the one with world/, plugins/): " SRC
DATA="$(sed -n 's/^SMP_DATA_DIR=//p' "$REPO/.env" 2>/dev/null | tail -1)"
DATA="${DATA:-$REPO/data}"
case "$DATA" in /*) ;; *) DATA="$REPO/${DATA#./}" ;; esac
DEST="$DATA/season0-import"     # staging: Paper never sees it until ./ops.sh season0-upgrade moves it into place
step() { printf '\n\033[1;32m== %s\033[0m\n' "$*"; }

[[ -f "$SRC/world/level.dat" ]] || { echo "no old world at $SRC/world" >&2; exit 1; }
command -v rsync >/dev/null || pacman -S --needed --noconfirm rsync

step "1/3 copying the old worlds (about 3 GB) to $DEST"
install -d -o "$USER_NAME" -g "$USER_NAME" -m 755 "$DEST"
for w in world world_nether world_the_end; do
  [[ -d "$SRC/$w" ]] || continue
  rsync -a --delete --exclude session.lock "$SRC/$w/" "$DEST/$w/"
done

step "2/3 copying landmarks + names (Essentials warps, usercache, ImageFrame pictures, log dates)"
install -d "$DEST/meta"
[[ -d "$SRC/plugins/Essentials/warps" ]] && rsync -a --delete "$SRC/plugins/Essentials/warps/" "$DEST/meta/warps/"
[[ -f "$SRC/usercache.json" ]] && cp "$SRC/usercache.json" "$DEST/meta/usercache.json"
[[ -d "$SRC/plugins/ImageFrame" ]] && rsync -a --delete --exclude '*.jar' "$SRC/plugins/ImageFrame/" "$DEST/meta/imageframe/"
ls "$SRC/logs" > "$DEST/meta/logs.txt" 2>/dev/null || true      # file names only (dates of the season), no contents

step "3/3 handing the copy to $USER_NAME"
chown -R "$USER_NAME:$USER_NAME" "$DEST"
du -sh "$DEST"
echo "done. Source untouched. Next (Claude): ./ops.sh season0-upgrade"
