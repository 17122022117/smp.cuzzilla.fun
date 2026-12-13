#!/usr/bin/env bash
# Both client builds the slow suite needs (review REV-017): ~/webcraft-build/site-test with the local test packs
# (lockdown + most e2e), then ~/webcraft-build/site = the PRODUCTION build (curated packs; what push-client uploads,
# and what the real-pack e2e need). About 6 minutes. Then: tools/test-all.sh --slow
set -euo pipefail
cd "$(dirname "$0")/.."
W="$HOME/webcraft-build"
PACKS_DIR="$PWD/client/test/packs" client/build.sh
rm -rf "$W/site-test"
cp -a --reflink=auto "$W/site" "$W/site-test"   # a real copy (or a reflink): the next build may rewrite files in place
client/build.sh
echo "built: $W/site-test (test packs) and $W/site (production)"
