function imageUrl(kind, repoId, assetId, fileKey) {
    const url = `/content/r/${repoId}/${kind}/${assetId}`
    return fileKey ? `${url}?c=${fileKey}` : url
}

export function previewUrl(repoId, assetId, fileKey = "") {
    return imageUrl("preview", repoId, assetId, fileKey)
}

export function previewSources(repoId, assetId, fileKey = "") {
    const src = previewUrl(repoId, assetId, fileKey)
    const large = imageUrl("large-preview", repoId, assetId, fileKey)
    return { src, srcset: `${src} 200w, ${large} 384w` }
}

export function exportUrl(repoId, assetId, olderVersion = null) {
    const url = `/export/r/${repoId}/file/${assetId}`
    if (!olderVersion) {
        return url
    }
    const { version, fileKey } = olderVersion
    return `${url}?version=${version}${fileKey ? `&c=${fileKey}` : ""}`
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

export function repointImage(imgEl, { src, srcset }) {
    if (imgEl.dataset.src === src) {
        return false
    }
    const loaded = imgEl.getAttribute("src") === imgEl.dataset.src
    imgEl.dataset.src = src
    imgEl.dataset.srcset = srcset
    if (loaded) {
        imgEl.srcset = srcset
        imgEl.src = src
    }
    return true
}
