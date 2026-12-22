/**
 * THE REFRESH OF ROWS OF CELLS
 *
 * When to read a kind of row of the cells again (TODO rows, Location rows), and of which assets;
 * `cell-rows.js` gives it the reads and the swaps. A change asks for the assets it touched (a list,
 * which names none when empty), or with none given (`ALL`) for every loaded cell's. A change whose
 * own search renders every cell anew asks for no row by name (`NONE`), never by an empty list or by
 * leaving its assets out, which would ask for every row. A read that fails, its time run out
 * included, is reported and the reads after it go on.
 * The asks of one task join after a microtask, as the Triage summary's reloads do: their IDs as one
 * set, an ask for every cell taking all of them in. Only assets with a cell are read, at most
 * `batchSize` a request, one request at a time, so an answer never lands after a newer one: an ask
 * made while one is out waits for it to land and is read after it, joined with every other ask made
 * meanwhile. DOM-free, so `scripts/test-js/` runs it under Node.
 */

// An ask for every loaded cell's row, what an ask with no assets given is
export const ALL = Symbol("every loaded cell")

// An ask for no row: a change that runs a search beside it, which renders every cell anew, while the
// cells on screen until it lands are the outgoing grid's
export const NONE = Symbol("no cell")

/**
 * - `isOn()`: whether rows are refreshed now; an ask made otherwise is dropped
 * - `assetIdsOf(asked)`: the assets among `asked` (an array of IDs, or `ALL`) that have a cell, each once
 * - `refresh(assetIds)`: reads and swaps the rows of up to `batchSize` assets, resolving once done;
 *   it must settle, so a request it sends gives up after a time
 * - `onFailure(error)`: a `refresh` that rejected; the asks go on
 */
export function createRowRefresh({
    isOn,
    assetIdsOf,
    refresh,
    onFailure,
    batchSize,
}) {
    // What the next read takes: null for nothing, ALL, or a Set of asset IDs
    let asked = null
    // Whether a microtask is queued to start the reads
    let queued = false
    // Whether reads are out; the asks made meanwhile wait for them
    let reading = false

    /**
     * Asks for the rows of `assetIds` (any iterable of IDs), or with none given for every loaded
     * cell's; `NONE` asks for nothing, and so does an empty list, which names no asset
     */
    function ask(assetIds = ALL) {
        if (assetIds === NONE || !isOn()) {
            return
        }

        if (assetIds === ALL) {
            asked = ALL
        } else {
            const ids = [...assetIds]
            if (ids.length === 0) {
                return
            }
            if (asked !== ALL) {
                asked = new Set([...(asked ?? []), ...ids])
            }
        }

        if (!queued) {
            queued = true
            queueMicrotask(() => {
                queued = false
                if (!reading) {
                    readAll()
                }
            })
        }
    }

    /** Reads until nothing is asked, each round taking what was asked while the one before was out */
    async function readAll() {
        reading = true
        try {
            while (asked !== null) {
                const taken = asked
                asked = null
                const assetIds = assetIdsOf(taken === ALL ? ALL : [...taken])
                for (const batch of batchesOf(assetIds, batchSize)) {
                    try {
                        await refresh(batch)
                    } catch (error) {
                        onFailure(error)
                    }
                }
            }
        } finally {
            reading = false
        }
    }

    return { ask }
}

/** `items` in order, in arrays of at most `size` */
export function batchesOf(items, size) {
    const batches = []
    for (let start = 0; start < items.length; start += size) {
        batches.push(items.slice(start, start + size))
    }
    return batches
}
