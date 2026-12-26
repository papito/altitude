function contentUrl(repoId, dataType, assetId, contentKey = null) {
    const url = `/content/r/${repoId}/${dataType}/${assetId}`
    return contentKey ? `${url}?c=${contentKey}` : url
}

export function previewUrl(repoId, assetId, rev = 0, contentKey = null) {
    return rev > 0
        ? `${contentUrl(repoId, "preview", assetId)}?v=${rev}`
        : contentUrl(repoId, "preview", assetId, contentKey)
}

export function displayUrl(repoId, assetId, rev) {
    return `${contentUrl(repoId, "display", assetId)}?v=${rev}`
}

export function originalUrl(repoId, assetId, contentKey = null) {
    return contentUrl(repoId, "file", assetId, contentKey)
}

export async function isOriginalGone(url) {
    return (await statusOf(url)) === 404
}

export async function isOutOfReach(url) {
    return (await statusOf(url)) === 503
}

async function statusOf(url) {
    try {
        const response = await fetch(url, {
            credentials: "same-origin",
            cache: "no-store",
            headers: { Range: "bytes=0-0" },
        })
        response.body?.cancel()
        return response.status
    } catch {
        return null
    }
}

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
