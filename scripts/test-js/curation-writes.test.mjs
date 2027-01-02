/**
 * Which Curation writes changed anything, and which failed ones leave their outcome unknown
 * (`altitude/static/js/alpine/components/curation-writes.js`), and
 * that the requests' timeout (`Const.http.requestTimeoutMs`) outlasts the server's write limit. `constants.js` publishes itself
 * on `window`, so a stand-in is in place before it is loaded. Run by `make test-js`.
 */
import { test } from "node:test"
import assert from "node:assert/strict"

import {
    hasChanged,
    isOutcomeUnknown,
} from "../../altitude/static/js/alpine/components/curation-writes.js"

globalThis.window = globalThis

const { Const } = await import("../../altitude/static/js/constants.js")

test("A timeout or gateway error leaves a write's outcome uncertain, while a server rejection confirms no save", () => {
    // A timeout, a dropped or reset connection
    assert.equal(isOutcomeUnknown({ isTimeout: true }), true)
    assert.equal(isOutcomeUnknown({ isTimeout: false }), true)
    assert.equal(isOutcomeUnknown({ response: { status: 502 } }), true)
    assert.equal(isOutcomeUnknown({ response: { status: 504 } }), true)

    for (const status of [400, 403, 404, 409, 500, 503]) {
        assert.equal(isOutcomeUnknown({ response: { status } }), false, `status ${status}`)
    }
})

test("An outcome that recycled frames or cleared a Sequence can be undone, and one that kept every frame and cleared nothing cannot", () => {
    const nothing = { recycled: [], sequenceOf: {} }

    assert.equal(hasChanged(nothing), false)
    assert.equal(hasChanged({ ...nothing, recycled: ["A"] }), true)
    assert.equal(hasChanged({ ...nothing, sequenceOf: { A: "S" } }), true)
})

test("The client waits longer than the server's 45-second write limit", () => {
    assert.ok(Const.http.requestTimeoutMs > 45_000)
})
