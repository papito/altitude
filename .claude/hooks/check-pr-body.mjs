#!/usr/bin/env node
import { existsSync, readFileSync } from "node:fs"
import { resolve } from "node:path"

import { deny, input } from "./hook.mjs"

const HEADING = "# Description"
const command = input.tool_input.command ?? ""
const CREATES = /(?:^|[\n;&|(])\s*gh\s+pr\s+create\b(?![^\n;&|]*\s--help\b)/
if (!CREATES.test(command)) process.exit(0)

const bodyFile = command.match(/(?:--body-file|-F)[=\s]+["']?([^\s"']+)/)?.[1]
const path = bodyFile && resolve(input.cwd, bodyFile)
const isRight =
    path && existsSync(path)
        ? readFileSync(path, "utf8").trimStart().startsWith(HEADING)
        : new RegExp(
              String.raw`(?:(?:--body|-b)[=\s]+["']|<<-?\s*["']?\w+["']?\n)\s*${HEADING}\b`,
          ).test(command)

if (!isRight)
    deny(
        `The body of a pull request starts with "${HEADING}". Write the body to a file, and pass its absolute path with --body-file.`,
    )
