#!/bin/bash
# itzg/mc-backup PRE_BACKUP_SCRIPT_FILE (runs after save-off + save-all flush, before the copy).
# Chest shops (docs/CHEST-SHOPS-PLAN.md § 3.8): every shop file and every player file must be copied at ONE point in
# time, so the shops are frozen for the whole copy. Fail closed: no acknowledgement = no backup (mc-backup aborts the
# run when this exits non-zero; the watchdog reports a stale backup) and the shops are thawed again right here.
# The freeze carries a lease: a renewer below keeps it alive while the backup runs; if this container dies mid-backup
# the plugin thaws on its own when the lease runs out (liveness). post-backup.sh always thaws + stops the renewer.
set -uo pipefail
RCON="${SHOPS_RCON:-rcon-cli}"
LEASE="${SHOPS_FREEZE_LEASE:-300}"              # seconds
RENEW="${SHOPS_FREEZE_RENEW:-60}"               # seconds between renewals
MAX="${SHOPS_FREEZE_MAX:-10800}"                # stop renewing after this (a hung backup must not freeze shops forever)
PIDFILE="${SHOPS_RENEWER_PID:-/tmp/smp-shops-renewer.pid}"

thaw() { "$RCON" smppolish shops thaw backup >/dev/null 2>&1 || true; }

out="$("$RCON" smppolish shops freeze backup "$LEASE" 2>&1)"
if ! grep -q "shops frozen: backup" <<<"$out"; then
  echo "pre-backup: the shops did not acknowledge the freeze, no backup this time: $out" >&2
  thaw
  exit 1
fi
(
  started=$(date +%s)
  while sleep "$RENEW"; do
    (( $(date +%s) - started > MAX )) && { echo "pre-backup: the backup runs too long, the shop freeze lease is left to run out" >&2; exit 0; }
    "$RCON" smppolish shops freeze backup "$LEASE" >/dev/null 2>&1 || true
  done
) </dev/null >/dev/null 2>&1 &
echo $! >"$PIDFILE"
echo "pre-backup: shops frozen for the copy (lease ${LEASE}s, renewer $(cat "$PIDFILE"))"
