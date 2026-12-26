import { existsSync, readdirSync, readFileSync } from "node:fs"
import { join } from "node:path"

export const input = JSON.parse(readFileSync(0, "utf8"))

export function deny(reason) {
    console.log(
        JSON.stringify({
            hookSpecificOutput: {
                hookEventName: "PreToolUse",
                permissionDecision: "deny",
                permissionDecisionReason: reason,
            },
        }),
    )
    process.exit(0)
}

export function linesInContext() {
    const transcript = transcriptPath()
    if (!transcript || !existsSync(transcript)) return null

    const entries = readFileSync(transcript, "utf8").split("\n")
    const compaction = entries.findLastIndex((entry) =>
        entry.includes('"subtype":"compact_boundary"'),
    )
    return new Set(
        entries
            .slice(compaction + 1)
            .flatMap(textsOf)
            .flatMap(linesOf),
    )
}

export function isIn(lines, text) {
    const wanted = [...new Set(linesOf(text))]
    return (
        wanted.filter((line) => lines.has(line)).length >= wanted.length * 0.9
    )
}

export const linesOf = (text) =>
    text
        .split("\n")
        .map((line) => line.replace(/^\s*\d+[\t→]/, "").trim())
        .filter(Boolean)

function transcriptPath() {
    const { agent_id: agent, transcript_path: session } = input
    if (!agent || !session) return session

    // Claude Code gives a subagent the parent session's transcript_path, which
    // lacks what the subagent itself read
    const folder = join(session.replace(/\.jsonl$/, ""), "subagents")
    if (!existsSync(folder)) return null
    const own = readdirSync(folder, { recursive: true }).find((path) =>
        path.endsWith(`agent-${agent}.jsonl`),
    )
    return own ? join(folder, own) : null
}

function textsOf(entry) {
    if (!/"tool_result"|"new_string"|"content":"/.test(entry)) return []
    let content
    try {
        content = JSON.parse(entry).message?.content
    } catch {
        return []
    }
    if (!Array.isArray(content)) return []
    return content.flatMap((part) => {
        if (part.type === "tool_use")
            return [part.input?.new_string, part.input?.content].filter(
                (text) => typeof text === "string",
            )
        if (part.type !== "tool_result") return []
        return [part.content].flat().flatMap((answer) => {
            const text = answer?.text ?? answer
            return typeof text === "string" ? [text] : []
        })
    })
}
