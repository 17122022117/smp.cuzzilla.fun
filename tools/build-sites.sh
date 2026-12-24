#!/usr/bin/env bash
# Both client builds the slow suite needs (review REV-017): <workdir>/webcraft-sites/test with the local test packs
# (lockdown + most e2e), then <workdir>/webcraft-build/site = the PRODUCTION build (curated packs; what push-client uploads,
# and what the real-pack e2e need). About 6 minutes. Then: tools/test-all.sh --slow
set -euo pipefail
cd "$(dirname "$0")/.."
WD="$(tools/workdir.sh)"   # the folder holding this checkout + webcraft-build + webcraft-sites
W="$WD/webcraft-build"
PACKS_DIR="$PWD/client/test/packs" client/build.sh
T="$WD/webcraft-sites/test"              # outside webcraft-build: build.sh's `git clean` would delete it there
rm -rf "$T"; mkdir -p "$(dirname "$T")"
cp -a --reflink=auto "$W/site" "$T"       # a real copy (or a reflink): the next build may rewrite files in place
client/build.sh
echo "built: $T (test packs) and $W/site (production)"
