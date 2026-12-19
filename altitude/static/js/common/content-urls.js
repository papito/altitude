/**
 * The content URLs mirror `Urls.Content`. Edited images get a new revision on each render to invalidate
 * cached bytes. External assets also need a content key because replacing their original keeps the asset ID.
 */

function contentUrl(repoId, dataType, assetId, contentKey = null) {
    const url = `/content/r/${repoId}/${dataType}/${assetId}`
    return contentKey ? `${url}?c=${contentKey}` : url
}

export function previewUrl(repoId, assetId, rev = 0, contentKey = null) {
    return rev > 0
        ? `${contentUrl(repoId, "preview", assetId)}?v=${rev}`
        : contentUrl(repoId, "preview", assetId, contentKey)
}

/** The Display image exists only for an edited asset, so `rev` is above 0 */
export function displayUrl(repoId, assetId, rev) {
    return `${contentUrl(repoId, "display", assetId)}?v=${rev}`
}

export function originalUrl(repoId, assetId, contentKey = null) {
    return contentUrl(repoId, "file", assetId, contentKey)
}

/**
 * Probe the first byte to distinguish a missing original from a format the browser cannot display.
 * A server that does not answer leaves the original's availability unknown.
 */
export async function isOriginalGone(url) {
    try {
        const response = await fetch(url, {
            credentials: "same-origin",
            // What the browser kept of it says nothing of the file
            cache: "no-store",
            headers: { Range: "bytes=0-0" },
        })
        response.body?.cancel()
        return response.status === 404
    } catch {
        return false
    }
}

/** Returns whether the URL changed. Keeps the placeholder if the lazy loader released the image. */
export function repointImage(imgEl, url) {
    if (imgEl.dataset.src === url) {
        return false
    }
    const loaded = imgEl.getAttribute("src") === imgEl.dataset.src
    imgEl.dataset.src = url
    if (loaded) {
        imgEl.src = url
    }
    return true
}
