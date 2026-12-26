import { test } from "node:test"
import assert from "node:assert/strict"

import { TWIRL_COMMENT, files, matches } from "./sources.mjs"

const templates = files(/^altitude\/views\/.*\.html$/)
const partials = files(/^altitude\/views\/(htmx|includes)\/.*\.html$/)
const fragments = files(/^altitude\/views\/htmx\/.*\.html$/)

const RULES = [
    {
        name: "A template has no <style>",
        paths: templates,
        pattern: /<style\b/g,
        fix: "Put the styles in the template's own file under static/css",
    },
    {
        name: "An htmx partial has no script",
        paths: fragments,
        pattern: /<script\b/g,
        fix: "Declare the behavior with data-app-* attributes, which static/js/fragments hydrates",
    },
    {
        name: "An htmx request takes its URL from Urls",
        paths: templates,
        pattern: /\bhx-(?:get|post|put|patch|delete)=["']\/[^"']*/g,
        fix: 'Write hx-get="@Urls.…"',
    },
    {
        name: "Nothing uses hx-confirm",
        paths: templates,
        pattern: /\bhx-confirm\b/g,
        fix: "Ask with a dialog",
    },
    {
        name: "Nothing uses hx-ext, which htmx 4 ignores",
        paths: templates,
        pattern: /\bhx-ext\b/g,
        fix: "An htmx 4 extension starts by its script being on the page",
    },
    {
        name: "A trigger's filter follows its event with no space, or htmx 4 drops the filter",
        paths: templates,
        pattern: /hx-trigger=(["'])(?:(?!\1).)*?\b(?:every\s+\w+|\w+)\s+\[/g,
        fix: "Write every[filter] 5s, or click[filter]",
    },
]

for (const { name, paths, pattern, fix } of RULES)
    test(name, () => {
        assert.notEqual(paths.length, 0)
        assert.deepEqual(matches(paths, pattern, TWIRL_COMMENT), [], fix)
    })

test("A partial that a page includes carries no inline module script", () => {
    const found = matches(
        partials,
        /<script\b(?=[^>]*type="module")(?![^>]*\bsrc=)[^>]*>/g,
        TWIRL_COMMENT,
    )
    assert.deepEqual(found, [], "Move the script to a module of static/js")
})
