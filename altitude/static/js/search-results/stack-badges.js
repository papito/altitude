import { thumbnailsOf } from "./cells.js"

export function hiddenBy(thumbnailEl) {
    const { stackSize } = thumbnailEl.dataset
    return stackSize ? Number(stackSize) - 1 : 0
}

export function setStackSize(assetId, size) {
    for (const thumbnailEl of thumbnailsOf(assetId)) {
        const badgeEl = thumbnailEl.querySelector(".stack-badge")
        badgeEl.hidden = false
        badgeEl.querySelector(".size").textContent = size
        thumbnailEl.dataset.stackSize = size
    }
}
