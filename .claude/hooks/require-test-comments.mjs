#!/usr/bin/env node
import { existsSync, readFileSync } from "node:fs"

import { deny, input, isIn, linesInContext, linesOf } from "./hook.mjs"

const {
    file_path: file = "",
    old_string: replaced,
    replace_all: all,
} = input.tool_input
if (
    !/\/altitude\/test\/src\/.*\.scala$/.test(file) ||
    !replaced ||
    all ||
    !existsSync(file)
)
    process.exit(0)

const source = readFileSync(file, "utf8")
const from = source.indexOf(replaced)
const lines = from < 0 ? null : linesInContext()
if (!lines) process.exit(0)
linesOf(replaced).forEach((line) => lines.add(line))

const lineAt = (index) => source.slice(0, index).split("\n").length
const unread = [...source.matchAll(/^ {2}test\([\s\S]*?^ {2}\}$/gm)]
    .filter(
        ({ index, 0: test }) =>
            index < from + replaced.length && from < index + test.length,
    )
    .flatMap(({ index, 0: test }) => {
        const comment = test.match(/\/\*\*[\s\S]*?\*\//)
        return comment ? [{ text: comment[0], at: index + comment.index }] : []
    })
    .filter(({ text }) => !isIn(lines, text))

if (unread.length > 0)
    deny(
        `This edit is inside a test whose comment you have not read in ${file}:\n` +
            unread
                .map(
                    ({ text, at }) =>
                        `- lines ${lineAt(at)} to ${lineAt(at + text.length)}\n`,
                )
                .join("") +
            "Read them, 80 lines or fewer at a time, and change the comment with the test if it is no longer true.",
    )
