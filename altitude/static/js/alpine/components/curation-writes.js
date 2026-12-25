/**
 * What a Curation write leaves known, apart from the component so it is tested under Node
 * (`scripts/test-js/curation-writes.test.mjs`): it reads no DOM.
 *
 * Every request of Curation gives up after `Const.http.requestTimeoutMs` (60 s), so one that never answers cannot leave Curation
 * busy for good. The server gives a Curation write `Const.Curation.WRITE_LIMIT` (45 s) from its start, its waits for the database
 * and its commit included; past it the write is rolled back and answered with a 409 (the library is busy, nothing saved), so a
 * write the server took is answered before the client gives up and never commits after it; one still unanswered then was lost
 * on its way (a dropped connection, a proxy), and whether it was saved is unknown.
 */

/**
 * Whether a failed write may have been saved all the same: no answer came (its time ran out, the connection was lost or reset),
 * or a gateway answered for the server (502, 504). Any answer of the server's own saved nothing: a refusal (400, 403, 404), the
 * busy library (409), a stop (503), or a 500 whose transaction rolled back.
 */
export function isOutcomeUnknown(error) {
    const status = error?.response?.status
    return status === undefined || status === 502 || status === 504
}

/**
 * Whether an outcome changed anything, for an Undo to take back: frames were recycled, a Sequence was cleared, or the set was
 * stacked. A Keep all on part of a Sequence, or on frames of none, changes nothing.
 */
export function hasChanged({ recycled, sequenceOf }, { isStacked }) {
    return (
        isStacked || recycled.length > 0 || Object.keys(sequenceOf).length > 0
    )
}
