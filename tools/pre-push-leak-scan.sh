#!/bin/bash
# Local leak scan (never tracked): blocks a push whose new commits (diffs or messages) contain a forbidden string from
# docs/leak-patterns.local.md. Bypass only on purpose: git push --no-verify.
cd "$(git rev-parse --show-toplevel)" || exit 1
pat=docs/leak-patterns.local.md
[[ -f $pat ]] || { echo "pre-push: $pat missing, leak scan skipped" >&2; exit 0; }
list=$(mktemp); trap 'rm -f "$list"' EXIT
grep -v '^#' "$pat" | sed '/^\s*$/d' > "$list"
zero=0000000000000000000000000000000000000000
while read -r lref lsha rref rsha; do
  [[ "$lsha" == "$zero" ]] && continue
  if [[ "$rsha" == "$zero" ]]; then range=("$lsha" --not --remotes); else range=("$rsha..$lsha"); fi
  hits=$( { git log --format='%B' "${range[@]}"; git log -p --format= "${range[@]}" | grep '^+' | grep -v '^+++'; } \
          | grep -n -i -F -f "$list" | head -5)   # messages + ADDED lines (removing a leak must not be blocked)
  if [[ -n "$hits" ]]; then
    echo "pre-push: BLOCKED, the commits being pushed contain a forbidden string (see $pat):" >&2
    echo "$hits" | cut -c1-160 | sed -E 's/^([0-9]+):.*/  line \1 of the pushed log/' >&2
    exit 1
  fi
done
exit 0
