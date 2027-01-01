import { execFileSync } from "node:child_process"
import { existsSync, readFileSync } from "node:fs"
import { join } from "node:path"
import { fileURLToPath } from "node:url"

export const ROOT = fileURLToPath(new URL("../../", import.meta.url))

export const read = (path) =>
    readFileSync(join(ROOT, path), "utf8").replaceAll("\r\n", "\n")

export const git = (...args) =>
    execFileSync("git", args, { cwd: ROOT, encoding: "utf8" })

const FILES = git("ls-files", "-co", "--exclude-standard")
    .split("\n")
    .filter((path) => path && existsSync(join(ROOT, path)))

/** The project's files, new ones included, whose path from the root matches `pattern` */
export const files = (pattern) => FILES.filter((path) => pattern.test(path))

/** The text with each comment blanked out, its lines kept */
export const withoutComments = (text, comment) =>
    text.replace(comment, (match) => match.replace(/[^\n]/g, " "))

export const TWIRL_COMMENT = /@\*[\s\S]*?\*@|<!--[\s\S]*?-->/g
export const SCALA_COMMENT = /\/\*[\s\S]*?\*\/|(?<=^|\s)\/\/.*$/gm

/** Where each match of `pattern` is in the files, as `path:line text` */
export function matches(paths, pattern, comment) {
    return paths.flatMap((path) => {
        const text = comment ? withoutComments(read(path), comment) : read(path)
        return [...text.matchAll(pattern)].map(
            (match) =>
                `${path}:${lineOf(text, match.index)} ${match[0].trim().split("\n")[0]}`,
        )
    })
}

export const lineOf = (text, index) => text.slice(0, index).split("\n").length

export const slug = (heading) =>
    heading
        .trim()
        .toLowerCase()
        .replace(/[^\p{L}\p{N}\- _]/gu, "")
        .replaceAll(" ", "-")
