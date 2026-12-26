#!/usr/bin/env bash
set -euo pipefail

input=$(cat)
cd "${CLAUDE_PROJECT_DIR:-$(git rev-parse --show-toplevel)}"
[ "$(jq -r '.stop_hook_active // false' <<<"$input")" = true ] && exit 0

state="$(git rev-parse --git-dir)/claude-run-checks"
paths=(altitude docs scripts .claude ':(top,glob)*.md')

fingerprint=$(
  {
    git diff HEAD -- "${paths[@]}"
    git ls-files -o --exclude-standard -z -- "${paths[@]}" | xargs -0 shasum
  } | shasum | cut -c1-40
)
[ "$fingerprint" != "$(cat "$state" 2>/dev/null)" ] || exit 0
printf '%s' "$fingerprint" >"$state"

targets=(check)
[ -z "$(git status --porcelain -- altitude/static/js scripts/test-js)" ] || targets+=(test-js)

output=$(make "${targets[@]}" 2>&1) && exit 0
failures=$(sed -n '/failing tests:/,$p' <<<"$output" | head -c 6000)
jq -n --arg targets "${targets[*]}" --arg output "${failures:-$(tail -n 30 <<<"$output")}" '{
  decision: "block",
  reason: ("`make " + $targets + "` fails:\n" + $output + "\n\nFix what your changes broke. If another edit broke it, say so in one line and stop.")
}'
