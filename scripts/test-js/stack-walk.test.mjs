import { test } from "node:test"
import assert from "node:assert/strict"
import { memberBeside } from "../../altitude/static/js/search-results/stack-walk.js"

const stack = { ids: ["primary", "second", "third"] }

test("Stack steps follow member order and wrap in either direction", () => {
    assert.equal(memberBeside(stack, "second", true), "third")
    assert.equal(memberBeside(stack, "third", true), "primary")
    assert.equal(memberBeside(stack, "second", false), "primary")
    assert.equal(memberBeside(stack, "primary", false), "third")
})

test("Stack steps need a current member and another member to show", () => {
    for (const forward of [true, false]) {
        assert.equal(memberBeside(null, "primary", forward), null)
        assert.equal(memberBeside({ ids: [] }, "primary", forward), null)
        assert.equal(
            memberBeside({ ids: ["primary"] }, "primary", forward),
            null,
        )
        assert.equal(memberBeside(stack, "missing", forward), null)
    }
})
