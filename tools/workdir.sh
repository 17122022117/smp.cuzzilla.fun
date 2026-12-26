#!/usr/bin/env bash
# Prints the work folder: the one holding the main checkout and its siblings (webcraft-build, webcraft-sites,
# smp-* worktrees). Found from git, so it works from any worktree; SMP_WORKDIR overrides.
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
if [[ -n ${SMP_WORKDIR:-} ]]; then echo "$SMP_WORKDIR"
elif c="$(git -C "$here" rev-parse --path-format=absolute --git-common-dir 2>/dev/null)"; then dirname "$(dirname "$c")"
else dirname "$(dirname "$here")"; fi
