/**
 * Where a step inside a Stack goes in Asset detail (`altitude/static/js/search-results/stack-walk.js`). Run by
 * `make test-js`.
 */
import { test } from "node:test"
import assert from "node:assert/strict"
import { memberBeside } from "../../altitude/static/js/search-results/stack-walk.js"

const stack = { primaryId: "B", ids: ["B", "b2", "b3"] }

function walk({ from, forward, steps }) {
    const seen = [from]
    while (seen.length <= steps) {
        seen.push(memberBeside({ stack, assetId: seen.at(-1), forward }))
    }
    return seen
}

test("A step goes through the Stack in its order, back in the reverse, and around at either end", () => {
    assert.deepEqual(walk({ from: "B", forward: true, steps: 4 }), [
        ...["B", "b2", "b3"],
        ...["B", "b2"],
    ])
    assert.deepEqual(walk({ from: "B", forward: false, steps: 4 }), [
        ...["B", "b3", "b2"],
        ...["B", "b3"],
    ])
})

test("An asset in no Stack has nothing beside it", () => {
    for (const forward of [true, false]) {
        assert.equal(memberBeside({ stack: null, assetId: "A", forward }), null)
    }
})
