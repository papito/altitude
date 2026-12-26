import { getHttpErrorMessage, http } from "../http/client.js"

const CONCURRENCY = 3
const RETRIES = 2
const RETRY_DELAYS_MS = [1000, 3000]

function pause(ms, signal) {
    return new Promise((resolve) => {
        const timer = setTimeout(resolve, ms)
        signal.addEventListener(
            "abort",
            () => {
                clearTimeout(timer)
                resolve()
            },
            { once: true },
        )
    })
}

function isTransient(error) {
    const { status, data } = error?.response ?? {}
    const isOutage = status === 503 && data?.error
    return !status || (status >= 500 && !isOutage)
}

export async function runUpload({
    importsUrl,
    name,
    destFolderId,
    files,
    signal,
    onProgress,
}) {
    const opened = await http.post(importsUrl, {
        ...(name ? { name } : {}),
        ...(destFolderId ? { destFolderId } : {}),
        expectedFiles: files.length,
    })
    const importUrl = `${importsUrl}/${opened.data.id}`

    let next = 0
    let done = 0
    let failed = 0
    let doneBytes = 0
    let stopped = null
    const inFlight = new Map()

    const report = () => {
        const sending = [...inFlight.values()].reduce((sum, n) => sum + n, 0)
        onProgress({ done, failed, bytes: doneBytes + sending })
    }

    async function recordFailed({ file, relPath }) {
        try {
            await http.post(`${importUrl}/failures`, {
                relPath,
                sizeBytes: file.size,
            })
        } catch (error) {
            console.warn(`Could not record ${relPath} as failed`, error)
        }
    }

    async function send(upload, index) {
        for (let attempt = 0; ; attempt++) {
            try {
                const response = await http.post(
                    `${importUrl}/files`,
                    upload.file,
                    {
                        params: { relPath: upload.relPath },
                        headers: { "Content-Type": "application/octet-stream" },
                        signal,
                        onUploadProgress: (event) => {
                            inFlight.set(index, event.loaded)
                            report()
                        },
                    },
                )
                return response.data.outcome !== "failed"
            } catch (error) {
                if (signal.aborted) {
                    return false
                }

                const status = error?.response?.status
                if (status === 400) {
                    console.warn(`${upload.relPath} was refused`, error)
                    return false
                }
                if (!isTransient(error)) {
                    stopped = getHttpErrorMessage(error)
                    return false
                }
                if (attempt === RETRIES) {
                    await recordFailed(upload)
                    return false
                }

                await pause(RETRY_DELAYS_MS[attempt], signal)
                if (signal.aborted) {
                    return false
                }
            } finally {
                inFlight.delete(index)
            }
        }
    }

    async function sendNext() {
        while (next < files.length && !signal.aborted && !stopped) {
            const index = next++
            const sent = await send(files[index], index)

            if (!signal.aborted && !stopped) {
                done++
                doneBytes += files[index].file.size
                if (!sent) {
                    failed++
                }
                report()
            }
        }
    }

    async function close() {
        for (let attempt = 0; ; attempt++) {
            try {
                await http.post(`${importUrl}/close`)
                return true
            } catch (error) {
                if (!isTransient(error) || attempt === RETRIES) {
                    console.warn("Could not close the Import", error)
                    return false
                }
                await new Promise((resolve) =>
                    setTimeout(resolve, RETRY_DELAYS_MS[attempt]),
                )
            }
        }
    }

    const closeOnLeave = () => navigator.sendBeacon(`${importUrl}/close`)
    window.addEventListener("pagehide", closeOnLeave)

    try {
        await Promise.all(
            Array.from(
                { length: Math.min(CONCURRENCY, files.length) },
                sendNext,
            ),
        )
        const closed = await close()

        return { done, failed, cancelled: signal.aborted, stopped, closed }
    } finally {
        window.removeEventListener("pagehide", closeOnLeave)
    }
}
