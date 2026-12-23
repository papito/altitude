import { writeToolbarSteps } from "./toolbar-steps.js"

const TITLE_HEIGHT_PROPERTY = "--results-title-height"
const TOOLBAR_BOTTOM_PROPERTY = "--results-toolbar-bottom"
const STICKY_HEIGHT_PROPERTY = "--results-sticky-height"

let observer = null

export function bindStickyOffsets({ fragmentEl }) {
    observer?.disconnect()
    observer = null

    const titleEl = fragmentEl.querySelector(".results-title")
    const controlsEl = fragmentEl.querySelector("#searchControl")
    const rowEl = fragmentEl.querySelector("#triageRow")

    if (!controlsEl) {
        return
    }

    const writeHeights = () => {
        // First, as they change the toolbar's height
        writeToolbarSteps({
            toolbarEl: controlsEl,
            view: fragmentEl.dataset.resultsView,
        })

        const titleHeight = titleEl?.offsetHeight ?? 0
        const toolbarBottom = titleHeight + controlsEl.offsetHeight
        // Round down so the row covers the headers without a gap where the grid could show through.
        const rowHeight = rowEl
            ? Math.floor(rowEl.getBoundingClientRect().height)
            : 0

        fragmentEl.style.setProperty(TITLE_HEIGHT_PROPERTY, `${titleHeight}px`)
        fragmentEl.style.setProperty(
            TOOLBAR_BOTTOM_PROPERTY,
            `${toolbarBottom}px`,
        )
        fragmentEl.style.setProperty(
            STICKY_HEIGHT_PROPERTY,
            `${toolbarBottom + rowHeight}px`,
        )
    }

    observer = new ResizeObserver(writeHeights)
    observer.observe(controlsEl)

    if (titleEl) {
        observer.observe(titleEl)
    }

    if (rowEl) {
        observer.observe(rowEl)
    }

    writeHeights()
}
