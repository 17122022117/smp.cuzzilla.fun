#!/bin/bash
# The start of a server that can move (racing, the shooter, KitPvP; the plots and Brawl have the same rule in plots/run.sh). Its records may live on ONE computer only (race/SECOND-COMPUTER.md): tools/race-move.sh leaves
# the file MOVED-AWAY in the folder it copied from, and no server starts on a folder with that file, however it is started.
# It ends instead of waiting: a container that stayed up would answer to the same name beside the real one.
marker="${RACE_DATA:-/data}/MOVED-AWAY"
if [[ -e "$marker" ]]; then
  echo "[start] NOT STARTING: these records moved to another computer ($(head -c 200 "$marker" | tr -d '\n')). The way back: tools/race-move.sh back" >&2
  exit 78
fi
exec "${RACE_START:-/image/scripts/start}" "$@"
