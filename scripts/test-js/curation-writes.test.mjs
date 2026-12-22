/**
 * Which failed Curation writes leave their outcome unknown (`altitude/static/js/alpine/components/curation-writes.js`), and
 * that the requests' timeout (`Const.http.requestTimeoutMs`) outlasts the server's write limit. `constants.js` publishes itself
 * on `window`, so a stand-in is in place before it is loaded. Run by `make test-js`.
 */
import { test } from "node:test"
import assert from "node:assert/strict"

import { isOutcomeUnknown } from "../../altitude/static/js/alpine/components/curation-writes.js"

globalThis.window = globalThis

const { Const } = await import("../../altitude/static/js/constants.js")

test("A timeout or gateway error leaves a write's outcome uncertain, while a server rejection confirms no save", () => {
    // axios: a timeout, a dropped or reset connection
    assert.equal(isOutcomeUnknown({ code: "ECONNABORTED", message: "timeout of 60000ms exceeded" }), true)
    assert.equal(isOutcomeUnknown({ code: "ERR_NETWORK", message: "Network Error" }), true)
    assert.equal(isOutcomeUnknown({ response: { status: 502 } }), true)
    assert.equal(isOutcomeUnknown({ response: { status: 504 } }), true)

    for (const status of [400, 403, 404, 409, 500, 503]) {
        assert.equal(isOutcomeUnknown({ response: { status } }), false, `status ${status}`)
    }
})

test("The client waits longer than the server's 45-second write limit", () => {
    assert.ok(Const.http.requestTimeoutMs > 45_000)
})
