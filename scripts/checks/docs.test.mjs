import { test } from "node:test"
import assert from "node:assert/strict"
import { existsSync, statSync } from "node:fs"
import { dirname, join, normalize } from "node:path"

import { ROOT, files, lineOf, read } from "./sources.mjs"

const KB = 1024
const LIMITS = {
    "AGENTS.md": 5,
    "altitude/AGENTS.md": 20,
    "altitude/views/AGENTS.md": 20,
    "docs/testing-patterns.md": 24,
    "scripts/test-js/README.md": 4,
}
const TOPIC_GUIDE_LIMIT = 40
// Read by a search, never whole
const REFERENCES = ["docs/READINESS.md", "docs/ui/user-facing-messages.md"]
// Written for people, not agents
const DRAFTS = ["docs/guide.draft.md"]

const topicGuides = files(/^docs\/(ui\/)?[^/]+\.md$/).filter(
    (path) => !DRAFTS.includes(path),
)
const documents = files(/\.md$/).filter(
    (path) => !/^(plans|triage|requests)\//.test(path),
)

const withoutCode = (text) =>
    text.replace(/^( *)```[\s\S]*?^\1```|`[^`\n]*`/gm, (code) =>
        code.replace(/[^\n]/g, " "),
    )
const headingsOf = (path) =>
    [...read(path).matchAll(/^#{1,6} (.+)$/gm)].map((match) => match[1])
const slug = (heading) =>
    heading
        .trim()
        .toLowerCase()
        .replace(/[^\p{L}\p{N}\- _]/gu, "")
        .replaceAll(" ", "-")
const sectionName = (text) =>
    text
        .replace(/[`*]/g, "")
        .replace(/\s+/g, " ")
        .replace(/[.:]$/, "")
        .toLowerCase()

test("Every guide is within its size limit, so that an agent gets all of it", () => {
    const limits = Object.fromEntries(
        topicGuides
            .filter((path) => !REFERENCES.includes(path))
            .map((path) => [path, TOPIC_GUIDE_LIMIT]),
    )
    const tooLong = Object.entries({ ...limits, ...LIMITS })
        .map(([path, limit]) => [path, statSync(join(ROOT, path)).size, limit])
        .filter(([, size, limit]) => size > limit * KB)
        .map(
            ([path, size, limit]) => `${path}: ${size} bytes, over ${limit} KB`,
        )
    assert.deepEqual(tooLong, [], "Shorten or split the guide")
})

test("Every guide in docs/ has a row in the root AGENTS.md", () => {
    const root = read("AGENTS.md")
    const missing = topicGuides.filter((path) => !root.includes(`(${path})`))
    assert.deepEqual(missing, [])
})

test("Every link between documents leads to a file and a heading that exist", () => {
    const broken = documents.flatMap((path) => {
        const text = withoutCode(read(path))
        return [...text.matchAll(/\]\(([^)\s]+)\)/g)]
            .filter(([, link]) => !/^[a-z]+:/.test(link))
            .filter(([, link]) => {
                const [file, anchor] = link.split("#")
                const target = file
                    ? normalize(join(dirname(path), file))
                    : path
                if (!existsSync(join(ROOT, target))) return true
                return (
                    anchor &&
                    target.endsWith(".md") &&
                    !headingsOf(target).map(slug).includes(anchor)
                )
            })
            .map((match) => `${path}:${lineOf(text, match.index)} ${match[1]}`)
    })
    assert.deepEqual(broken, [])
})

test("Every section that a guide or a comment cites exists in the cited guide", () => {
    const sections = Object.fromEntries(
        documents.map((path) => [
            path,
            new Set(
                [
                    ...headingsOf(path),
                    ...[
                        ...read(path).matchAll(
                            /^\s*(?:- |\d+\. )?\*\*([^*]+?)\*\*/gm,
                        ),
                    ].map((match) => match[1]),
                ].map(sectionName),
            ),
        ]),
    )
    const citing = [
        ...documents,
        ...files(
            /^altitude\/(src|test\/src|views|static\/(js|css))\/.*\.(scala|html|js|css)$/,
        ).filter((path) => !path.includes("/js/lib/")),
    ]
    let cited = 0
    const unknown = citing.flatMap((path) => {
        const text = read(path).replace(/\n\s*(?:\*(?!\*)|\/\/)?\s*/g, " ")
        return [
            ...text.matchAll(
                /\*\*([^*]{2,80}?)\*\*,?\s*(?:in )?\(?`((?:docs|altitude|scripts)\/[\w/.-]+\.md)`/g,
            ),
        ].flatMap(([, name, guide]) => {
            cited++
            return sections[guide]?.has(sectionName(name))
                ? []
                : [`${path}: **${name}** in ${guide}`]
        })
    })
    assert.ok(cited > 100, `Only ${cited} citations were found`)
    assert.deepEqual(unknown, [])
})
