#!/usr/bin/env bash
# PreToolUse hook: deny an edit under altitude/ until the guides every change there must follow have been read in this
# context: altitude/AGENTS.md, and altitude/views/AGENTS.md for templates, JS and CSS. Topic docs stay on the agent,
# through the root AGENTS.md routing table.
set -euo pipefail

input=$(cat)
file=$(jq -r '.tool_input.file_path // .tool_input.notebook_path // empty' <<<"$input")
transcript=$(jq -r '.transcript_path // empty' <<<"$input")
agent=$(jq -r '.agent_id // empty' <<<"$input")
# In a subagent, transcript_path is still the parent session's, where the subagent's own reads never appear.
[ -z "$agent" ] || transcript=$(find "${transcript%.jsonl}/subagents" -name "agent-$agent.jsonl" 2>/dev/null | head -1 || true)
[ -n "$file" ] && [ -f "$transcript" ] || exit 0

project="${CLAUDE_PROJECT_DIR:-$PWD}"
dir=$(dirname "$file")
while [ ! -d "$dir" ]; do dir=$(dirname "$dir"); done
root=$(git -C "$dir" rev-parse --show-toplevel 2>/dev/null || echo "$project")
rel=${file#"$root"/}

case "$rel" in
  altitude/views/* | altitude/static/js/* | altitude/static/css/*) guides=(altitude/AGENTS.md altitude/views/AGENTS.md) ;;
  altitude/*) guides=(altitude/AGENTS.md) ;;
  *) exit 0 ;;
esac

# Reads before the last compaction no longer count: their text left the context with it.
start=$(grep -n '"subtype":"compact_boundary"' "$transcript" | tail -1 | cut -d: -f1 || true)
read_paths=$(
  tail -n +"${start:-1}" "$transcript" | grep -F 'AGENTS.md' |
    jq -r 'select(.type == "assistant") | .message.content[]? | select(.type == "tool_use" and .name == "Read")
           | .input.file_path' 2>/dev/null || true
)

missing=()
for g in "${guides[@]}"; do
  # Exact paths only: the repo's own directory is named altitude, so the root AGENTS.md also ends in /altitude/AGENTS.md.
  grep -qxF -e "$root/$g" -e "$project/$g" <<<"$read_paths" || missing+=("$root/$g")
done
[ ${#missing[@]} -eq 0 ] && exit 0

list=$(printf -- '- %s\n' "${missing[@]}")
jq -n --arg list "$list" --arg rel "$rel" '{
  hookSpecificOutput: {
    hookEventName: "PreToolUse",
    permissionDecision: "deny",
    permissionDecisionReason: ("Before changing " + $rel + ", read with the Read tool, in full:\n" + $list + "\nThen check the routing table in the root AGENTS.md for topic docs that match the change, and retry the edit.")
  }
}'
