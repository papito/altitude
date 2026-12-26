export const ALL = Symbol("every loaded cell")

export function createRowRefresh({
    isOn,
    assetIdsOf,
    refresh,
    onFailure,
    batchSize,
}) {
    let asked = null
    let queued = false
    let reading = false

    function ask(assetIds = ALL) {
        if (!isOn()) {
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

export function batchesOf(items, size) {
    const batches = []
    for (let start = 0; start < items.length; start += size) {
        batches.push(items.slice(start, start + size))
    }
    return batches
}
