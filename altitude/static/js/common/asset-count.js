// A zero count leaves the cell empty so it takes no space.

// A stable ID, so counts can be patched in place without a rebuild
export function buildAssetCountEl(id, numOfAssets) {
    const el = document.createElement("span")
    el.id = id
    el.className = "asset-count"
    setAssetCount(el, numOfAssets)
    return el
}

export function setAssetCount(el, numOfAssets) {
    el.textContent = numOfAssets > 0 ? `(${numOfAssets})` : ""
}

export function numberOfAssets(count) {
    return count === 1 ? "1 asset" : `${count} assets`
}

/** Equal shapes let a refresh patch counts without replacing any rows. */
export function shapeOf(listJson) {
    return JSON.stringify(listJson, (key, value) =>
        key === "numOfAssets" ? undefined : value,
    )
}
