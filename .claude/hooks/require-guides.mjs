#!/usr/bin/env node
import { execFileSync } from "node:child_process"
import { existsSync, readFileSync } from "node:fs"
import { dirname, join, relative, resolve } from "node:path"

import { deny, input, isIn, linesInContext } from "./hook.mjs"

const APP = /^altitude\/(?:src|views|static|test|resources)\//
const IDE_WRITES =
    /apply_patch|create_new_file|rename_refactoring|reformat_file|optimize_imports/

const { tool_name: tool, tool_input: call } = input
const file = call.file_path ?? call.notebook_path
const root = rootOf(file ? dirname(file) : input.cwd)
const changed = file
    ? [relative(root, file)].filter((path) => path.startsWith("altitude/"))
    : tool === "Bash"
      ? writtenByShell(call.command)
      : writtenByIde()
if (changed.length === 0) process.exit(0)

const lines = linesInContext()
if (!lines) process.exit(0)

const guides = ["altitude/AGENTS.md"]
if (
    changed.some((path) =>
        /^altitude\/(?:views|static\/(?:js|css))\//.test(path),
    )
)
    guides.push("altitude/views/AGENTS.md")
const missing = guides
    .map((guide) => join(root, guide))
    .filter(
        (path) => existsSync(path) && !isIn(lines, readFileSync(path, "utf8")),
    )

if (missing.length > 0)
    deny(
        `Before you change ${changed[0]}, read these guides in full:\n` +
            missing.map((path) => `- ${path}\n`).join("") +
            "Then check the routing table in the root AGENTS.md for the topic guides that match the change, and try again.",
    )

function writtenByShell(command) {
    const folder = resolve(
        input.cwd,
        command.match(/^\s*cd\s+["']?([^\s"';&]+)/)?.[1] ?? "",
    )
    const plain = command.replace(/'[^']*\s[^']*'|"[^"]*\s[^"]*"/g, "''")
    const targets = [...plain.matchAll(/(?<![<=-])>>?\s*([^\s;|&<>()]+)/g)].map(
        (match) => match[1],
    )
    for (const part of plain.split(/\n|&&|\|\|?|;/)) {
        const words = part.trim().split(/\s+/)
        if (
            /^(?:sed\s.*-i|perl\s+-\w*i|git\s+apply|patch|tee)\b/.test(
                part.trim(),
            )
        )
            targets.push(...words.slice(1))
        if (/^(?:cp|mv)$/.test(words[0])) targets.push(words.at(-1))
    }
    return [...targets, ...writtenByScript(command)]
        .map((path) => path.replace(/^--?[\w-]+=/, "").replace(/["']/g, ""))
        .map((path) => relative(root, resolve(folder, path)))
        .filter((path) => APP.test(path))
}

function writtenByScript(command) {
    const calls = [
        ...command.matchAll(
            /\bopen\(\s*(?:(["'])(?<python>.*?)\1|[^,()]+)\s*,\s*["'][wa]|\bwriteFileSync\(\s*(?:(["'])(?<node>.*?)\3)?|\bwrite_text\(/g,
        ),
    ].map(({ groups }) => groups.python ?? groups.node)
    return calls.every(Boolean)
        ? calls
        : (command.match(/[\w.-]*\/[\w./-]+/g) ?? [])
}

function writtenByIde() {
    const text = JSON.stringify(call)
    if (!IDE_WRITES.test(tool + text)) return []
    return (text.match(/[\w./-]+/g) ?? []).filter((path) => APP.test(path))
}

function rootOf(folder) {
    let existing = folder
    while (!existsSync(existing)) existing = dirname(existing)
    try {
        return execFileSync(
            "git",
            ["-C", existing, "rev-parse", "--show-toplevel"],
            {
                encoding: "utf8",
                stdio: ["ignore", "pipe", "ignore"],
            },
        ).trim()
    } catch {
        return process.env.CLAUDE_PROJECT_DIR ?? existing
    }
}
