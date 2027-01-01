import { context } from "../context.js"
import { createRowReload } from "./cell-rows.js"
import { thumbnailOf } from "./cells.js"

const DATE_FIELD = "originalCreatedAt"
const NO_DATE_MARKER = ".no-date-marker"

export const reloadDateRows = createRowReload({
    isOn: () => context.seesTriaged(),
    path: () => `/htmx/asset/r/${context.getRepoId()}/date-rows`,
    rowClass: DATE_FIELD,
    swap: (metadataEl, rowEl, entry) => {
        metadataEl.querySelector(`:scope > .${DATE_FIELD}`).replaceWith(rowEl)
        markNoDate(
            metadataEl.closest(".cell"),
            entry.querySelector(NO_DATE_MARKER),
        )
    },
})

function markNoDate(cellEl, markerEl) {
    const { resultsSort } = cellEl.closest(
        '[data-app-fragment="search-results"]',
    ).dataset
    const isMarked = Boolean(markerEl) && resultsSort === "original_created_at"
    const thumbnailEl = thumbnailOf(cellEl)

    cellEl.toggleAttribute("alt-has-no-date", isMarked)
    thumbnailEl.querySelector(NO_DATE_MARKER)?.remove()
    if (isMarked) {
        thumbnailEl
            .querySelector("img")
            .before(document.importNode(markerEl, true))
    }
}
