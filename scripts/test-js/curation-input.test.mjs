/**
 * How Curation tells a double click's second click (`altitude/static/js/alpine/components/curation-input.js`).
 * Run by `make test-js`.
 */
import { test } from "node:test"
import assert from "node:assert/strict"

import { createRepeatedClickGuard } from "../../altitude/static/js/alpine/components/curation-input.js"

test("A double click's later clicks are dropped only after a first click on a write, wherever they land", () => {
    const drops = createRepeatedClickGuard()
    const click = (detail, { onWrite = false, onButton = true } = {}) => drops({ detail, onWrite, onButton })

    // Recycle, then the next Bundle's Recycle or Exit, whatever took its place under the pointer
    assert.equal(click(1, { onWrite: true }), false)
    assert.equal(click(2, { onWrite: true }), true)
    assert.equal(click(3), true)
    // A later click that lands on no button (the stage, a gap) is let through
    assert.equal(click(1, { onWrite: true }), false)
    assert.equal(click(2, { onButton: false }), false)

    // Next, Previous, a Keep toggle, Details, Pin: each click of a quick run counts
    assert.equal(click(1), false)
    assert.equal(click(2), false)
    assert.equal(click(3, { onWrite: true }), false)

    // A key press on a button (no `detail`) starts no run
    assert.equal(click(1, { onWrite: true }), false)
    assert.equal(click(0, { onWrite: true }), false)
    assert.equal(click(2), false)
})
