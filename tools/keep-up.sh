#!/usr/bin/env bash
# For the second computer (race/SECOND-COMPUTER.md): after a power cut it may start before the main one, and a container can't join the
# shared network until the main one is there. Docker doesn't try again by itself. A timer runs this every 20 s: containers that should
# run but stopped with an error at their start are started again; one stopped by hand ("docker stop") stays stopped.
set -uo pipefail
for c in $(docker ps -aq --filter status=exited --filter status=created); do
  read -r rule err < <(docker inspect "$c" --format '{{.HostConfig.RestartPolicy.Name}} {{.State.Error}}')
  [[ "$rule" == unless-stopped || "$rule" == always ]] && [[ -n "$err" ]] || continue
  echo "$(docker inspect "$c" --format '{{.Name}}') did not start ($err): trying again"
  docker start "$c" 2>&1 | tail -1
done
