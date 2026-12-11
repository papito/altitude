/**
 * The results title, the toolbar and, in Triage, Triage's row stick to the top of the pane, one under
 * the other, and group headers stick under them all. No height is fixed (a folder path wraps, the
 * toolbar reflows, the row's text wraps and its summary loads after it), so the rendered heights are
 * written on the fragment and kept current: `--results-title-height` (the toolbar's offset, 0 without
 * a title), `--results-toolbar-bottom` (the title and the toolbar together, the row's offset) and
 * `--results-sticky-height` (all that sticks, the headers' offset: the toolbar's bottom where the
 * results have no row).
 */
const TITLE_HEIGHT_PROPERTY = "--results-title-height"
const TOOLBAR_BOTTOM_PROPERTY = "--results-toolbar-bottom"
const STICKY_HEIGHT_PROPERTY = "--results-sticky-height"

let observer = null

export function bindStickyOffsets({ fragmentEl }) {
    // The previous fragment is gone with its title, toolbar and row
    observer?.disconnect()
    observer = null

    const titleEl = fragmentEl.querySelector(".results-title")
    const controlsEl = fragmentEl.querySelector("#searchControl")
    // Rendered in Triage alone, and not over its empty state
    const rowEl = fragmentEl.querySelector("#triageRow")

    if (!controlsEl) {
        return
    }

    const writeHeights = () => {
        const titleHeight = titleEl?.offsetHeight ?? 0
        const toolbarBottom = titleHeight + controlsEl.offsetHeight
        // The row's lines of text give it a fraction of a pixel, which is dropped: rounded up, the
        // headers would stand clear of the row and the grid show between them, where rounded down
        // they reach under the row, which paints over them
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
