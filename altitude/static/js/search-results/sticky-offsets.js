import { writeToolbarSteps } from "./toolbar-steps.js"

const TITLE_HEIGHT_PROPERTY = "--results-title-height"
const TOOLBAR_BOTTOM_PROPERTY = "--results-toolbar-bottom"
const STICKY_HEIGHT_PROPERTY = "--results-sticky-height"

let observer = null

export function stickyHeightOf(fragmentEl) {
    return (
        parseFloat(fragmentEl.style.getPropertyValue(STICKY_HEIGHT_PROPERTY)) ||
        0
    )
}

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
        writeToolbarSteps({
            toolbarEl: controlsEl,
            view: fragmentEl.dataset.resultsView,
        })

        const titleHeight = titleEl?.offsetHeight ?? 0
        const toolbarBottom = titleHeight + controlsEl.offsetHeight
        // `offsetHeight` can round up, which would leave a gap below the row
        // where the grid shows through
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
