import { test } from "node:test"
import assert from "node:assert/strict"
import { existsSync, readFileSync } from "node:fs"
import { basename, join } from "node:path"

import { ROOT, files, read, slug } from "./sources.mjs"

const MODELS = "altitude/src/altitude/core/models"
const SCREENSHOTS = "altitude/static/images/screenshots"
const REQUIRED = ["title", "group", "guests"]
const LABELS = ["needs", "feature"]

const namesIn = (model, pattern) => {
    const names = [...read(`${MODELS}/${model}.scala`).matchAll(pattern)]
    assert.notEqual(names.length, 0, `No names were found in ${model}.scala`)
    return names.map((match) => match[1])
}
const permissions = namesIn("Permission", /^ {2}case (\w+)\s+extends/gm)
const features = namesIn("Feature", /^ {2}case (\w+)\s+extends/gm)
const shortcuts = namesIn("Shortcuts", /^ {4}val [A-Z_]+ = "([a-z-]+)"/gm)

/** Each key's values, as [key, [value]] */
const factsOf = (frontMatter) =>
    [...frontMatter.matchAll(/^(\S[^:\n]*):(.*(?:\n +- .*)*)/gm)].map(
        ([, key, values]) => [
            key,
            values
                .split(/\n +- /)
                .map((value) => value.trim())
                .filter(Boolean),
        ],
    )

const pages = files(/^altitude\/resources\/help\/.*\.md$/).map((path) => {
    const text = read(path)
    const [start, frontMatter] = text.match(/^---\n([\s\S]*?)\n---\n/) || [
        "",
        "",
    ]
    const body = text
        .slice(start.length)
        .replace(/^( *)```[\s\S]*?^\1```/gm, "")
    return {
        path,
        facts: factsOf(frontMatter),
        body,
        blocks: body
            .replace(/^#{1,6} .*$/gm, "\n$&\n")
            .split(/\n\s*\n/)
            .map((block) => block.trim())
            .filter(Boolean),
    }
})

const addressOf = ({ path }) => basename(path).replace(/^\d+-/, "")

const isForGuests = ({ facts }) =>
    facts.some(([key, [value]]) => key === "guests" && value === "true")

const sectionLabels = ({ blocks }) =>
    blocks
        .filter(
            (block, i) =>
                /^#{1,6} /.test(blocks[i - 1]) && /^(`[^`]+`\s*)+$/.test(block),
        )
        .flatMap((block) =>
            [...block.matchAll(/`([^`]+)`/g)].map(([, span]) => {
                const [key, value = ""] = span.split(/: (.*)/s)
                return [key, [value].filter(Boolean)]
            }),
        )

const isReal = (key, value) => {
    if (key === "guests") return ["true", "false"].includes(value)
    if (key === "feature") return features.includes(value)
    if (key === "needs")
        return (
            value === "Admin" ||
            value.split(" or ").every((name) => permissions.includes(name))
        )
    return true
}

const wrongFacts = (facts, allowed) =>
    facts.flatMap(([key, values]) => {
        if (!allowed.includes(key)) return [`unknown key "${key}"`]
        if (!values.length) return [`"${key}" has no value`]
        return values
            .filter((value) => !isReal(key, value))
            .map((value) => `"${key}: ${value}" is not a real value`)
    })

test("Every Help page has its title, group and Guest line, and labels that name real things", () => {
    assert.notEqual(pages.length, 0)
    const wrong = pages.flatMap((page) =>
        [
            ...REQUIRED.filter(
                (key) => !page.facts.some(([name]) => name === key),
            ).map((key) => `no "${key}"`),
            ...wrongFacts(page.facts, [...REQUIRED, ...LABELS]),
            ...wrongFacts(sectionLabels(page), LABELS),
        ].map((problem) => `${page.path}: ${problem}`),
    )
    assert.deepEqual(
        wrong,
        [],
        `Start the page with "---", the lines title, group and guests (true or false), and "---". A label is "needs: " with Admin or names from Permission.scala joined by " or ", or "feature: " with a name from Feature.scala. Under a heading, each goes in backticks`,
    )
})

test("No two Help pages have the same address", () => {
    const repeated = pages
        .filter((page) =>
            pages.some(
                (other) =>
                    other !== page && addressOf(other) === addressOf(page),
            ),
        )
        .map(({ path }) => path)
    assert.deepEqual(
        repeated,
        [],
        "The address is the file name without its number: rename one of the files",
    )
})

test("Templates name only Help pages and headings that exist", () => {
    const headings = pages
        .filter((page) => addressOf(page) === "select.md")
        .flatMap(({ body }) => body.match(/(?<=^## ).+$/gm) || [])
        .map(slug)
    const real = [
        ...pages.map(
            (page) => `helpPage("${basename(addressOf(page), ".md")}")`,
        ),
        ...headings.map((heading) => `selectPage("${heading}")`),
    ]
    const calls = files(/^altitude\/views\/.*\.html$/).flatMap((path) =>
        [...read(path).matchAll(/\b(?:help|select)Page\("[^"]+"\)/g)].map(
            ([call]) => [path, call],
        ),
    )
    for (const name of ["helpPage", "selectPage"])
        assert.ok(
            calls.some(([, call]) => call.startsWith(name)),
            `No template calls ${name}`,
        )
    assert.deepEqual(
        calls.filter(([, call]) => !real.includes(call)),
        [],
        "Correct the template: helpPage takes a page's address, selectPage a heading of the select page",
    )
})

test("A Help page for Guests links only to pages for Guests", () => {
    const hidden = pages
        .filter((page) => !isForGuests(page))
        .map(({ path }) => basename(path))
    const wrong = pages
        .filter(isForGuests)
        .flatMap(({ path, body }) =>
            [...body.matchAll(/\]\(([^)\s#]+)/g)]
                .filter(([, file]) => hidden.includes(file))
                .map(([, file]) => `${path}: ${file}`),
        )
    assert.deepEqual(
        wrong,
        [],
        "A Guest gets a 404 there: remove the link, or move it to a page that is not for Guests",
    )
})

test("Every screenshot in Help has a sentence and a size, and its PNGs are twice that size", () => {
    const wrong = pages.flatMap(({ path, blocks }) =>
        blocks
            .filter((block) => block.includes("!["))
            .flatMap((block) => {
                const [, name, width, height] =
                    block.match(
                        /^!\[[^\]]*[^\]\s][^\]]*\]\(([\w-]+)\s+"(\d+)x(\d+)"\)$/,
                    ) || []
                if (!name)
                    return [
                        `${block}: write ![Sentence.](name "1240x960"), alone in its paragraph`,
                    ]
                const pngs = ["light", "dark"].map(
                    (theme) => `${SCREENSHOTS}/${name}.${theme}.png`,
                )
                const taken = pngs.filter((png) => existsSync(join(ROOT, png)))
                if (taken.length === 1)
                    return [`${taken[0]}: add the other theme's PNG`]
                return taken.flatMap((png) => {
                    const header = readFileSync(join(ROOT, png))
                    const size = `${header.readUInt32BE(16)}x${header.readUInt32BE(20)}`
                    const expected = `${width * 2}x${height * 2}`
                    return size === expected
                        ? []
                        : [
                              `${png} is ${size}, not ${expected}: take it again, or correct the size on the page`,
                          ]
                })
            })
            .map((problem) => `${path}: ${problem}`),
    )
    assert.deepEqual(wrong, [])
})

test("No title, heading or screenshot sentence in Help holds a {shortcut}", () => {
    const wrong = pages.flatMap(({ path, facts, body }) =>
        [
            ...facts.flatMap(([key, values]) =>
                key === "title" ? values : [],
            ),
            ...(body.match(/^#{1,6} .*$/gm) || []),
            ...[...body.matchAll(/!\[([^\]]*)\]/g)].map(([, text]) => text),
        ]
            .filter((text) => /\{[^{}]*\}/.test(text))
            .map((text) => `${path}: ${text}`),
    )
    assert.deepEqual(
        wrong,
        [],
        "The name would show as it is written there: move the {shortcut} into the page's text",
    )
})

test("Every {shortcut} in Help exists", () => {
    const unknown = pages.flatMap(({ path, body }) =>
        [...body.replace(/`[^`]*`/g, "").matchAll(/\{([^{}]*)\}/g)]
            .filter(([, name]) => !shortcuts.includes(name))
            .map(([text]) => `${path}: ${text}`),
    )
    assert.deepEqual(
        unknown,
        [],
        "Use a name from Shortcuts.Id in Shortcuts.scala, or write a fixed key as <kbd>Esc</kbd>",
    )
})
