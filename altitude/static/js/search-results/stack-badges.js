import { thumbnailsOf } from "./cells.js"

/** How many more assets the Stack has whose primary the thumbnail shows, 0 for an asset of none */
export function hiddenBy(thumbnailEl) {
    const { stackSize } = thumbnailEl.dataset
    return stackSize ? Number(stackSize) - 1 : 0
}

/** Has every cell of the asset say that it is the primary of a Stack of `size` assets, or with fewer than two of none */
export function setStackSize(assetId, size) {
    for (const thumbnailEl of thumbnailsOf(assetId)) {
        const badgeEl = thumbnailEl.querySelector(".stack-badge")
        badgeEl.hidden = size < 2
        badgeEl.querySelector(".size").textContent = size

        if (size < 2) {
            delete thumbnailEl.dataset.stackSize
        } else {
            thumbnailEl.dataset.stackSize = size
        }
    }
}
