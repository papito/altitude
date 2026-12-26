import { cellsOf } from "../search-results/cells.js"
import { previewUrl, repointImage } from "../common/content-urls.js"
import { http } from "../http/client.js"

export const POLL_INTERVAL_MS = 1000
export const POLL_TIMEOUT_MS = 60000
export const MAX_FAILED_READS = 3

const pause = (ms) => new Promise((resolve) => setTimeout(resolve, ms))

export async function waitForRender({
    repoId,
    assetId,
    editVersion,
    isCancelled = () => false,
    intervalMs = POLL_INTERVAL_MS,
    timeoutMs = POLL_TIMEOUT_MS,
}) {
    const deadline = Date.now() + timeoutMs
    let failedReads = 0
    while (!isCancelled()) {
        let status = null
        try {
            const response = await http.get(
                `/api/edit/r/${repoId}/asset/${assetId}/status`,
            )
            status = response.data
            failedReads = 0
        } catch (error) {
            failedReads++
            console.warn(
                `Could not read the render status of ${assetId} (${failedReads} of ${MAX_FAILED_READS})`,
                error,
            )
            if (failedReads >= MAX_FAILED_READS) {
                return null
            }
        }

        if (isCancelled()) {
            return null
        }
        if (status) {
            if (status.editVersion !== editVersion) {
                return null
            }
            if (status.renderedVersion === editVersion) {
                return status
            }
        }
        if (Date.now() + intervalMs > deadline) {
            console.debug(
                `The render of ${assetId} at edit version ${editVersion} took longer than ${timeoutMs} ms`,
            )
            return null
        }
        await pause(intervalMs)
    }
    return null
}

export function swapGridPreviews({ repoId, assetId, rev }) {
    return cellsOf(assetId)
        .map((cellEl) => cellEl.querySelector("img[data-asset-id]"))
        .filter(
            (imgEl) =>
                imgEl &&
                repointImage(
                    imgEl,
                    previewUrl(repoId, assetId, rev, imgEl.dataset.contentKey),
                ),
        ).length
}

export async function refreshAfterRender({
    repoId,
    assetId,
    editVersion,
    isCancelled,
}) {
    const status = await waitForRender({
        repoId,
        assetId,
        editVersion,
        isCancelled,
    })
    if (status) {
        swapGridPreviews({ repoId, assetId, rev: status.rev })
    }
    return status
}
