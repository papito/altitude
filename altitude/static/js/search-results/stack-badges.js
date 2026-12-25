import { thumbnailsOf } from "./cells.js"

/** How many more assets the Stack has whose primary the thumbnail shows, 0 for an asset of none */
export function hiddenBy(thumbnailEl) {
    const { stackSize } = thumbnailEl.dataset
    return stackSize ? Number(stackSize) - 1 : 0
}

/** Has every cell of the asset say that it is the primary of a Stack of `size` assets */
export function setStackSize(assetId, size) {
    for (const thumbnailEl of thumbnailsOf(assetId)) {
        const badgeEl = thumbnailEl.querySelector(".stack-badge")
        badgeEl.hidden = false
        badgeEl.querySelector(".size").textContent = size
        thumbnailEl.dataset.stackSize = size
    }
}
