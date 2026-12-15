import { Const } from "../constants.js"

/**
 * The results grid's cells, addressed by asset. A Location grouping holds an asset once per Location
 * (`#asset-<id>-in-<locationId>`), so nothing looks a cell up by ID: every cell's thumbnail box carries
 * `data-asset-id`.
 */

/** In grid order */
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

/** Every cell's thumbnail box, in grid order */
export function loadedThumbnails() {
    return document.querySelectorAll(
        `#assets .cell > .drag-drop[${Const.attributes.assetId}]`,
    )
}

/** Every asset with a cell in the grid, once each, in grid order */
export function loadedAssetIds() {
    return [
        ...new Set(Array.from(loadedThumbnails(), (el) => el.dataset.assetId)),
    ]
}

/** Whether the asset is an External one, as each of its cells says (`htmx/result_cell`): with none in the grid it is not told */
export function isExternalAsset(assetId) {
    return cellsOf(assetId).some((cellEl) => cellEl.dataset.isExternal)
}

/** The cell's thumbnail box, or null with no cell */
export function thumbnailOf(cellEl) {
    return (
        cellEl?.querySelector(`.drag-drop[${Const.attributes.assetId}]`) ?? null
    )
}

export function assetIdOf(cellEl) {
    return thumbnailOf(cellEl)?.dataset.assetId ?? null
}

// A cell, a folded page's stand-in (`page-window.js`), and a group's header
export const CELL_CLASS = "cell"
export const SPACER_CLASS = "page-spacer"
export const HEADER_CLASS = "result-group"

/**
 * The element of `gridEl` carrying the cursor the next page continues from (`data-app-search-after`): a cell,
 * or a group header the cursor was handed to (`cursorHeirOf`). Never a page spacer, whose attribute is the
 * cursor of the page it folds. Null when no page follows or its request is in flight. This and `cursorHeirOf` read
 * nothing but `gridEl`, so the tests run them under Node.
 */
export function cursorHolderOf(gridEl) {
    return (
        Array.from(gridEl.children).findLast(
            (el) =>
                !el.classList.contains(SPACER_CLASS) &&
                Boolean(el.dataset.appSearchAfter),
        ) ?? null
    )
}

/**
 * Where the cursor goes once the element carrying it has left `gridEl`: the grid's last element, a cell or
 * the header of a group whose cells beyond the loaded pages the next page brings, so the page lands after
 * it and under that header. Null when a page spacer is last, whose reload gives its last cell a cursor of its
 * own, or when nothing is left.
 */
export function cursorHeirOf(gridEl) {
    const lastEl = gridEl.lastElementChild
    return lastEl &&
        (lastEl.classList.contains(CELL_CLASS) ||
            lastEl.classList.contains(HEADER_CLASS))
        ? lastEl
        : null
}
