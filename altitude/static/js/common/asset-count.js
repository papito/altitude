/**
 * The "(n)" asset count after a row's name in the explorer lists. A zero renders empty, so a row
 * without assets ends at its name and needs no column for the count.
 */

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

/**
 * A list's JSON as text with every `numOfAssets` left out. Two answers of the same shape differ in
 * their counts alone, which a count refresh patches in place; any other difference (a row come or
 * gone, a flag, a name, the status of an External folder) is the list's to render again.
 */
export function shapeOf(listJson) {
    return JSON.stringify(listJson, (key, value) =>
        key === "numOfAssets" ? undefined : value,
    )
}
