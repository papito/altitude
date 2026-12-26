import { Const } from "../constants.js"

export function cellsOf(assetId) {
    return Array.from(thumbnailsOf(assetId), (thumbnailEl) =>
        thumbnailEl.closest(".cell"),
    ).filter(Boolean)
}

export function thumbnailsOf(assetId) {
    return document.querySelectorAll(
        `#assets .cell > .drag-drop[${Const.attributes.assetId}="${CSS.escape(assetId)}"]`,
    )
}

export function loadedThumbnails() {
    return document.querySelectorAll(
        `#assets .cell > .drag-drop[${Const.attributes.assetId}]`,
    )
}

export function loadedAssetIds() {
    return [
        ...new Set(Array.from(loadedThumbnails(), (el) => el.dataset.assetId)),
    ]
}

export function isExternalAsset(assetId) {
    return cellsOf(assetId).some((cellEl) => cellEl.dataset.isExternal)
}

export function thumbnailOf(cellEl) {
    return (
        cellEl?.querySelector(`.drag-drop[${Const.attributes.assetId}]`) ?? null
    )
}

export function assetIdOf(cellEl) {
    return thumbnailOf(cellEl)?.dataset.assetId ?? null
}

export const CELL_CLASS = "cell"
export const SPACER_CLASS = "page-spacer"
export const HEADER_CLASS = "result-group"

export function cursorHolderOf(gridEl) {
    return (
        Array.from(gridEl.children).findLast(
            (el) =>
                !el.classList.contains(SPACER_CLASS) &&
                Boolean(el.dataset.appSearchAfter),
        ) ?? null
    )
}

export function cursorHeirOf(gridEl) {
    const lastEl = gridEl.lastElementChild
    return lastEl &&
        (lastEl.classList.contains(CELL_CLASS) ||
            lastEl.classList.contains(HEADER_CLASS))
        ? lastEl
        : null
}
