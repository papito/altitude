#!/usr/bin/env bash
set -euo pipefail

jq -c '
  "/** hidden */" as $marker
  | select(.tool_input.file_path // "" | test("/altitude/test/src/.*\\.scala$"))
  | if .hook_event_name == "PreToolUse" then
      select([.tool_input | .new_string, .content, .edits[]?.new_string | strings | contains($marker)] | any)
      | {hookSpecificOutput: {
          hookEventName: "PreToolUse",
          permissionDecision: "deny",
          permissionDecisionReason: ("`" + $marker + "` stands for a comment that was hidden from you. Read the comment\u2019s "
            + "lines, 80 or fewer at a time, and write its real text instead of the marker.")
        }}
    else
      select(.tool_response.type == "text" and .tool_response.file.numLines > 80)
      | .tool_response
      | .file.content |= gsub("(?<=\n)(?<indent> *)(?<comment>/\\*\\*(?:(?!\\*/)[\\s\\S])*?Setup:[\\s\\S]*?\\*/)";
          .indent + $marker + (.comment | gsub("[^\n]"; "")))
      | {hookSpecificOutput: {hookEventName: "PostToolUse", updatedToolOutput: .}}
    end
'
