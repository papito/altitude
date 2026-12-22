#!/usr/bin/env bash
# Stop hook: when the style guide page is over its line limit or has a section that HEAD does not, block the stop once.
# A fingerprint of the problem is kept in the git dir, so the same one is reported only once.
set -euo pipefail

input=$(cat)
cd "${CLAUDE_PROJECT_DIR:-$(git rev-parse --show-toplevel)}"
[ "$(jq -r '.stop_hook_active // false' <<<"$input")" = true ] && exit 0

page=altitude/views/style_guide.scala.html
# Keep in step with "What earns a place on the page" in docs/ui/themes.md
limit=450
state="$(git rev-parse --git-dir)/claude-style-guide-check"
[ -f "$page" ] || exit 0

sections() { { grep -oE '<section id="[^"]+"' || true; } | cut -d'"' -f2 | sort; }

problems=""
lines=$(($(wc -l <"$page")))
[ "$lines" -le "$limit" ] || problems="- It has $lines lines; the limit is $limit."$'\n'
new=$(comm -13 <(git show "HEAD:$page" 2>/dev/null | sections) <(sections <"$page") | paste -sd ' ' -)
[ -z "$new" ] || problems+="- New sections: $new"$'\n'

prev=""
[ -f "$state" ] && prev=$(cat "$state")
printf '%s' "$problems" >"$state"
[ -n "$problems" ] && [ "${problems%$'\n'}" != "$prev" ] || exit 0

jq -n --arg page "$page" --arg problems "$problems" '{
  decision: "block",
  reason: ($page + " has outgrown its policy:\n" + $problems + "\nRead **What earns a place on the page** in docs/ui/themes.md and trim the page to fit. If the user asked for this, say so in one line and stop.")
}'
