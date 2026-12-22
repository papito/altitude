# The guide hook: judge each agent by its own reads

## Goals

`.claude/hooks/require-guides.sh` refuses an Edit or Write under `altitude/` until the guides every change there follows
have been read with the Read tool in the editing agent's context: `altitude/AGENTS.md`, and `altitude/views/AGENTS.md` for
templates, JS and CSS. It looks for those reads in the transcript the hook's input names, `.agent_transcript_path //
.transcript_path`.

A subagent's PreToolUse input has no `agent_transcript_path`, so the hook reads the main session's transcript instead:

- A subagent that read both guides in full is refused.
- A subagent that read nothing passes once the main session has read them.

Seen on 2026-12-19, in a Trello hustle run. A worker and its implementation subagent read both guides and were refused.
One subagent then tried to write the file through Bash, and auto mode stopped it. The coordinator unblocked them by
reading the guides itself.

Make the hook judge each agent by the reads in its own transcript, the main session and every subagent alike.

## What to look at

- **The input of a subagent's PreToolUse hook.** Expected: `session_id`; `transcript_path`, which is the main
  session's; and `agent_id` and `agent_type` when the call comes from a subagent. Confirm it before building on it: log one
  input from a subagent and one from the main session to a scratch file, then take the logging out.
- **Where a subagent's transcript is.** Today Claude Code writes it to
  `<directory of transcript_path>/<session_id>/subagents/agent-<agent_id>.jsonl`, beside a `.meta.json` that names the
  `parentAgentId`. Prefer a path that the input gives; build this one only if none does.
- **The compaction cut.** The hook drops reads made before the last `compact_boundary`. Check that a subagent's
  transcript marks its compactions the same way.
- **Worktrees.** `CLAUDE_PROJECT_DIR` is the session's project, while the file edited may be in a worktree. The hook
  accepts a read of either copy of a guide (`$root/$g` or `$project/$g`). Keep that.

## The change

1. Choose the transcript in this order:
   - `agent_transcript_path`, if the input gives it;
   - otherwise, when `agent_id` is present, that subagent's own transcript;
   - otherwise `transcript_path`, which is a main-session call.
2. When a subagent's transcript cannot be found, deny, and name the transcript the hook looked for in the reason. Never
   fall back to the main session's transcript, which would let a subagent that read nothing through.
   - Other option: allow the edit when the transcript is missing. It never blocks work, but it loses the guarantee
     without anyone noticing.
3. The reason a denial gives says the guides must be read in this agent's own context, and that the file must not be
   written another way, through Bash for one.
4. Rewrite the hook's header comment to match: whose reads count, and why a subagent has its own transcript.

A parent agent's reads don't count for its subagents: their text is not in the subagent's context, which is what the rule
protects.

## Tests

The client tests (`make test-js`, Node's runner with no dependencies) can run the hook as a process. Each test feeds it a
JSON input and a fixture transcript:

- the main session read the guides but a subagent did not: the subagent's edit is denied;
- a subagent read the guides: its edit is allowed, whatever the main session read;
- a read made before the last compaction: denied;
- a file under `altitude/views/`, `altitude/static/js/` or `altitude/static/css/` needs both guides; another file under
  `altitude/` needs only `altitude/AGENTS.md`; a file outside `altitude/` passes;
- a file in a worktree passes on a read of the worktree's guide or of the project's;
- a subagent whose transcript is missing: denied, and the reason names the path.

The hook needs `bash` and `jq`: skip the tests where either is missing (Windows).

## What to deliver

The hook change, its tests and its rewritten header comment, in one change.

## Out of scope

Which guides are required and the routing table of the root `AGENTS.md`; the `check-messages.sh` Stop hook.
