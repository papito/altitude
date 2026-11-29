/**
 * Curation's read-ahead of the next set, apart from the component so it is tested under Node
 * (`scripts/test-js/curation-read-ahead.test.mjs`): it reads no DOM.
 */

/** Stops the loads of preloaded images: an image whose `src` is emptied lets its request go */
export function stopImages(images) {
    images.forEach((image) => {
        image.src = ""
    })
}

/**
 * `promise`, or a rejection with the signal's reason as soon as `signal` aborts, whichever comes first:
 * an awaited read made without the signal still ends its waiter at once
 */
function untilAborted(promise, signal) {
    if (!signal) {
        return promise
    }
    return new Promise((resolve, reject) => {
        const onAbort = () =>
            reject(signal.reason ?? new DOMException("Aborted", "AbortError"))
        if (signal.aborted) {
            onAbort()
            return
        }
        signal.addEventListener("abort", onAbort, { once: true })
        promise
            .then(resolve, reject)
            .finally(() => signal.removeEventListener("abort", onAbort))
    })
}

/**
 * The next open row's set, read ahead once and shown when the walk reaches the row, so each set is
 * rendered once. `read(sequenceId)` reads a set's fragment (null for a Sequence with too few frames
 * left), `preload(html)` starts the loads of its opening frames and answers their images, so the set
 * paints at once, and `now()` is the clock. A set read ahead is taken while under `lifetimeMs` old,
 * and dropped by a write to its Sequence (`forget`).
 */
export function createReadAhead({ read, preload, lifetimeMs, now = Date.now }) {
    // `{ sequenceId, reading, readAt }`: `reading` the read's promise, `readAt` null until it answers
    let readAhead = null
    // Each read ahead takes a token: one that answers after it was taken, forgotten or replaced finds it stale
    let token = 0
    // The loads of the read-ahead set's opening frames, stopped when another set is read ahead, or it is
    // dropped; a taker holds them on
    let openingLoads = []

    function dropOpeningLoads() {
        stopImages(openingLoads)
        openingLoads = []
    }

    return {
        /** Whether `sequenceId`'s set is read ahead, or on its way */
        holds(sequenceId) {
            return readAhead?.sequenceId === sequenceId
        },

        /**
         * Reads `sequenceId`'s set ahead, stopping the loads of the set read ahead before. A failure
         * costs only the head start; it is rethrown for the caller to log.
         */
        async start(sequenceId) {
            dropOpeningLoads()
            const mine = ++token
            const entry = {
                sequenceId,
                reading: read(sequenceId),
                readAt: null,
            }
            readAhead = entry
            try {
                const html = await entry.reading
                if (mine !== token) {
                    return
                }
                entry.readAt = now()
                if (html) {
                    openingLoads = preload(html)
                }
            } catch (error) {
                if (mine === token) {
                    readAhead = null
                }
                throw error
            }
        },

        /**
         * `sequenceId`'s set read ahead, taken once: `{ html, images }`, `html` null for a Sequence
         * with too few frames left, and `images` the loads of its opening frames, which the taker holds
         * until its panes have them (the panes take the same requests, and a load stopped before they
         * bind would be made again). A read still on its way is awaited rather than made a second time,
         * and starts no loads: the set's panes load its frames. Null when no set of the row is read
         * ahead, it is older than `lifetimeMs`, or its read failed: the row is then read as usual. A
         * `signal` that aborts while the read is on its way (a later move overtook the taker) rejects at
         * once with its reason, as the move's own read would, so an overtaken move holds nothing up.
         */
        async take(sequenceId, signal = undefined) {
            const entry = readAhead
            if (entry?.sequenceId !== sequenceId) {
                return null
            }
            readAhead = null
            // The read's own continuation now leaves the set to this taker
            token++
            const images = openingLoads
            openingLoads = []

            let html
            try {
                html = await untilAborted(entry.reading, signal)
            } catch (error) {
                if (signal?.aborted) {
                    stopImages(images)
                    throw error
                }
                return null
            }
            if (entry.readAt !== null && now() - entry.readAt >= lifetimeMs) {
                stopImages(images)
                return null
            }
            return { html, images }
        },

        /**
         * Drops the set read ahead, or only when it is `sequenceId`'s, which a write has changed, and
         * stops its loads; a read of it still on its way is dropped when it answers
         */
        forget(sequenceId = null) {
            if (sequenceId === null || readAhead?.sequenceId === sequenceId) {
                readAhead = null
                token++
                dropOpeningLoads()
            }
        },
    }
}
