/**
 * The URLs of an asset's content (`ContentViewController`), and whether an original is there. DOM-free, so the tests run it
 * under Node.
 *
 * Edited images carry their revision (`?v=<rev>`, `asset.edit_rev`) as a cache key: each render
 * writes a revision never used before for the asset, so a page never builds a URL whose bytes it
 * has seen change. The original's Preview is at revision 0, as in `Urls.Content.preview`.
 *
 * An External asset keeps its ID as its file is rewritten in its directory, so its original and its
 * original's Preview carry the key of their content (`?c=<key>`, `Asset.contentKey`), which the
 * server gives with the asset. Any other asset has none.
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
 * Whether there is no original at the URL: it is asked for its first byte. What failed to load or to play may be there all the
 * same, in a format the browser does not take, and a server that does not answer says nothing of it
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

/**
 * Sets the `data-src` the lazy loader reads, and `src` only when the image is loaded rather than
 * released to the placeholder. Answers whether anything changed.
 */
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
