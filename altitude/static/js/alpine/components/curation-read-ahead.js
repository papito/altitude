export function stopImages(images) {
    images.forEach((image) => {
        image.src = ""
    })
}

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

export function createReadAhead({ read, preload, lifetimeMs, now = Date.now }) {
    let readAhead = null
    let token = 0
    let openingLoads = []

    function dropOpeningLoads() {
        stopImages(openingLoads)
        openingLoads = []
    }

    return {
        holds(sequenceId) {
            return readAhead?.sequenceId === sequenceId
        },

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

        async take(sequenceId, signal = undefined) {
            const entry = readAhead
            if (entry?.sequenceId !== sequenceId) {
                return null
            }
            readAhead = null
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

        forget(sequenceId = null) {
            if (sequenceId === null || readAhead?.sequenceId === sequenceId) {
                readAhead = null
                token++
                dropOpeningLoads()
            }
        },
    }
}
