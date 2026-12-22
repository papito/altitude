#!/usr/bin/env bash
# Stop hook: when the words the app shows changed since the last check and docs/ui/user-facing-messages.md did not, block the
# stop once.
# A fingerprint of each is kept in the git dir, so edits made between turns, by hand or by any agent, count too.
set -euo pipefail

input=$(cat)
cd "${CLAUDE_PROJECT_DIR:-$(git rev-parse --show-toplevel)}"
[ "$(jq -r '.stop_hook_active // false' <<<"$input")" = true ] && exit 0

state="$(git rev-parse --git-dir)/claude-messages-check"
paths=(altitude/views altitude/static/js altitude/src)

# Only changed lines that look like words: text in a template, or a quoted string with a space between two words in
# code. Pure code changes do not trip the check.
words() {
  awk -v q="'" '
    /^\+\+\+ / { f = $2; next }
    /^--- / { next }
    /^[+-]/ {
      if (f ~ /\.html$/) { if ($0 ~ /[A-Za-z][A-Za-z]+ [A-Za-z][A-Za-z]+/) print f ":" $0 }
      else if (f ~ /\.(scala|js)$/) {
        if ($0 ~ /"[^"]*[A-Za-z][A-Za-z]+ [A-Za-z][A-Za-z]+[^"]*"/ ||
            $0 ~ (q "[^" q "]*[A-Za-z][A-Za-z]+ [A-Za-z][A-Za-z]+[^" q "]*" q) ||
            $0 ~ /`[^`]*[A-Za-z][A-Za-z]+ [A-Za-z][A-Za-z]+[^`]*`/) print f ":" $0
      }
    }'
}

text=$(
  {
    git diff -U0 HEAD -- "${paths[@]}"
    git ls-files -o --exclude-standard -- "${paths[@]}" | while IFS= read -r f; do
      printf '+++ b/%s\n' "$f"; sed 's/^/+/' "$f"
    done
  } | words
)
text_fp=$(printf '%s' "$text" | shasum | cut -c1-40)
messages_fp=$(git diff HEAD -- docs/ui/user-facing-messages.md | shasum | cut -c1-40)

prev_text="" prev_messages=""
[ -f "$state" ] && read -r prev_text prev_messages <"$state" || true
printf '%s %s\n' "$text_fp" "$messages_fp" >"$state"

[ -n "$text" ] || exit 0
[ "$text_fp" != "$prev_text" ] || exit 0
[ "$messages_fp" = "$prev_messages" ] || exit 0

files=$(printf '%s\n' "$text" | cut -d: -f1 | sed 's#^b/##' | sort -u | head -20 | sed 's/^/- /')
jq -n --arg files "$files" '{
  decision: "block",
  reason: ("Words the app shows may have changed since the last check, and docs/ui/user-facing-messages.md did not change with them. Files:\n" + $files + "\n\nRead `git diff HEAD` of these files, edits you did not make included. Where the words of any message the app shows changed (a dialog, a snackbar, a notice, an inline error, a status line, an empty state), bring docs/ui/user-facing-messages.md in step, following the conventions at its top. Where none did, say so in one line and stop.")
}'
