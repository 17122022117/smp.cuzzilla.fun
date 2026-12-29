#!/usr/bin/env bash
# Drive by hand on this machine: the new gearbox on the smp and on the racing server, with "drift" the drift car and the slipstream,
# with "race" the whole racing server with medals (drive_gearbox.py, drive_drift.py, drive_race.py say how). One at a time. Ctrl-C ends it.
set -euo pipefail
cd "$(dirname "$(readlink -f "$0")")"
py="$("../../tools/workdir.sh")/smp/client/test/.venv/bin/python"
what=gearbox
if [[ ${1:-} == drift || ${1:-} == race ]]; then what=$1; shift; fi
exec "$py" "drive_$what.py" "$@"
