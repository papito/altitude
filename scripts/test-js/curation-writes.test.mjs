/**
 * Which failed Curation writes leave their outcome unknown (`altitude/static/js/alpine/components/curation-writes.js`). Run by
 * `make test-js`.
 */
import { test } from "node:test"
import assert from "node:assert/strict"

import { isOutcomeUnknown, REQUEST_TIMEOUT_MS } from "../../altitude/static/js/alpine/components/curation-writes.js"

test("A write with no answer, or a gateway's, may have been saved; an answer of the server's saved nothing", () => {
    // axios: a timeout, a dropped or reset connection
    assert.equal(isOutcomeUnknown({ code: "ECONNABORTED", message: "timeout of 60000ms exceeded" }), true)
    assert.equal(isOutcomeUnknown({ code: "ERR_NETWORK", message: "Network Error" }), true)
    assert.equal(isOutcomeUnknown({ response: { status: 502 } }), true)
    assert.equal(isOutcomeUnknown({ response: { status: 504 } }), true)

    for (const status of [400, 403, 404, 409, 500, 503]) {
        assert.equal(isOutcomeUnknown({ response: { status } }), false, `status ${status}`)
    }
})

test("The client waits longer than the server's write limit, 45 s", () => {
    assert.ok(REQUEST_TIMEOUT_MS > 45_000)
})
