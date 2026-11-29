/**
 * How long Curation waits for its requests and what a failed write leaves known, apart from the component so it is tested
 * under Node (`scripts/test-js/curation-writes.test.mjs`): it reads no DOM.
 */

/**
 * Every request of Curation gives up after this long, so one that never answers cannot leave Curation busy for good. The server
 * gives a Curation write `Const.Curation.WRITE_LIMIT` (45 s) from its start, its waits for the database and its commit included;
 * past it the write is rolled back and answered with a 409 (the library is busy, nothing saved), so a write the server took is
 * answered before this and never commits after it; one still unanswered at this point was lost on its way (a dropped connection,
 * a proxy), and whether it was saved is unknown.
 */
export const REQUEST_TIMEOUT_MS = 60_000

/**
 * Whether a failed write may have been saved all the same: no answer came (its time ran out, the connection was lost or reset),
 * or a gateway answered for the server (502, 504). Any answer of the server's own saved nothing: a refusal (400, 403, 404), the
 * busy library (409), a stop (503), or a 500 whose transaction rolled back.
 */
export function isOutcomeUnknown(error) {
    const status = error?.response?.status
    return status === undefined || status === 502 || status === 504
}
