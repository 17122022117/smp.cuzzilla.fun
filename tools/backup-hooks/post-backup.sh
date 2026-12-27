#!/bin/bash
# itzg/mc-backup POST_BACKUP_SCRIPT_FILE (runs after the copy, with its exit status, also when the copy failed).
# Always thaws the chest shops and stops the freeze renewer pre-backup.sh started (docs/CHEST-SHOPS-PLAN.md § 3.8).
set -uo pipefail
RCON="${SHOPS_RCON:-rcon-cli}"
PIDFILE="${SHOPS_RENEWER_PID:-/tmp/smp-shops-renewer.pid}"
if [[ -f "$PIDFILE" ]]; then
  kill "$(cat "$PIDFILE")" 2>/dev/null || true
  rm -f "$PIDFILE"
fi
for i in 1 2 3 4 5; do                          # the server may be busy: retry, the lease is the last resort
  out="$("$RCON" smppolish shops thaw backup 2>&1)" && grep -q "shops thawed" <<<"$out" && { echo "post-backup: shops thawed (backup status ${1:-?})"; exit 0; }
  sleep 3
done
echo "post-backup: could not thaw the shops ($out); the freeze lease will thaw them" >&2
exit 0
