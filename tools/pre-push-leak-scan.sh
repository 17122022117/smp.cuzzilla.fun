#!/bin/bash
# Local leak scan (never tracked): blocks a push whose new commits (diffs or messages) contain a forbidden string from
# docs/leak-patterns.local.md. Bypass only on purpose: git push --no-verify.
cd "$(git rev-parse --show-toplevel)" || exit 1
# the gitignored files live in the main checkout; a worktree (agents, the integrate branch) reads them from there
main=$(cd "$(git rev-parse --git-common-dir)/.." && pwd)
for d in . "$main"; do [[ -f $d/docs/leak-patterns.local.md ]] && { cd "$d" || exit 1; break; }; done
pat=docs/leak-patterns.local.md
[[ -f $pat ]] || { echo "pre-push: BLOCKED, $pat missing (copy it from the main checkout)" >&2; exit 1; }
list=$(mktemp); names=$(mktemp); trap 'rm -f "$list" "$names"' EXIT
grep -v '^#' "$pat" | sed '/^\s*$/d' > "$list"
# the players (teaser/private/players.json, gitignored): ids, titles, nicknames, 3+ characters, matched as whole words
# (a short nickname is part of ordinary words otherwise)
if [[ -f teaser/private/players.json ]]; then
  python3 - teaser/private/players.json >> "$names" <<'PY' || echo "pre-push: couldn't read the player list" >&2
import json, sys
for p in json.load(open(sys.argv[1])).get("players", []):
    for s in [p.get("id"), p.get("title"), *(p.get("nicknames") or [])]:
        if isinstance(s, str) and len(s.strip()) >= 3:
            print(s.strip())
PY
fi
zero=0000000000000000000000000000000000000000
while read -r lref lsha rref rsha; do
  [[ "$lsha" == "$zero" ]] && continue
  if [[ "$rsha" == "$zero" ]]; then range=("$lsha" --not --remotes); else range=("$rsha..$lsha"); fi
  pushed=$( { git log --format='%B' "${range[@]}"; git log -p --format= "${range[@]}" | grep '^+' | grep -v '^+++'; } )
  hits=$( { echo "$pushed" | grep -n -i -F -f "$list";            # messages + ADDED lines (removing a leak must not be blocked)
            [[ -s $names ]] && echo "$pushed" | grep -n -i -w -F -f "$names"; } | head -5)
  if [[ -n "$hits" ]]; then
    echo "pre-push: BLOCKED, the commits being pushed contain a forbidden string (see $pat):" >&2
    echo "$hits" | cut -c1-160 | sed -E 's/^([0-9]+):.*/  line \1 of the pushed log/' >&2
    exit 1
  fi
done
exit 0
