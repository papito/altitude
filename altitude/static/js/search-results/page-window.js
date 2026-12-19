import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { getResponseStatus } from "../common/htmx-events.js"
import {
    CELL_CLASS,
    cursorHeirOf,
    HEADER_CLASS,
    SPACER_CLASS,
} from "./cells.js"
import {
    continueFrom,
    observeContinuationCell,
    pendingCursorOf,
    renderedGridParamsOf,
} from "./infinite-scroll.js"
import { runSearch } from "./search.js"

/**
 * PAGE WINDOW
 *
 * The grid keeps a window of loaded pages around the viewport, so what it holds is bounded by the
 * viewport, not by how far the session scrolled. `#assets` holds one spacer per folded page above the
 * loaded pages; a spacer reloaded out of order, after a jump of the scroll, sits among them.
 *
 * Once an appended page takes the loaded cells past MAX_LOADED_CELLS, the topmost page folds into a
 * `.page-spacer` of its height carrying its cursor, unless it is within a viewport of the screen or
 * only two pages are loaded. The header of a group still open at the page's end stays before the
 * spacer, sticking over and counting the group's loaded cells. A spacer within a viewport is reloaded
 * as a continuation (a 204 means its assets are gone, and the spacer goes); a reload that overfills
 * the window drops the bottom page, whose cursor goes back on what is now last, a cell or a group
 * header (`cursorHeirOf`).
 *
 * Rows above the viewport re-wrap on every change and `#assets` has `overflow-anchor: none`, so the
 * scroll position is restored here from the first cell on screen. A spacer is no `.cell`, header or
 * asset, so the modal's walk, selection, drag and lazy loading never see it.
 */

export const MAX_LOADED_CELLS = 600

// Per grid (`#assets` is replaced on every search): the scroll pane, the page records in grid
// order, and the scroll anchor noted before a change
const windows = new WeakMap()

// The reload in flight per spacer
const pendingReloads = new WeakMap()

let spacerObserver = null

export function bindPageWindow({ assetsElement, scrollElement }) {
    if (windows.has(assetsElement)) {
        return
    }

    const grid = {
        assetsElement,
        scrollElement,
        pages: [
            {
                after: null,
                nodes: Array.from(assetsElement.children),
                keptHeader: null,
                spacer: null,
            },
        ],
        anchor: null,
    }
    windows.set(assetsElement, grid)

    // A page is swapped after a cell or a spacer of this grid, so the request's events bubble
    // here: the anchor is noted before the swap moves anything, and the page recorded once it is in
    assetsElement.addEventListener("htmx:before:swap", () => noteAnchor(grid))
    assetsElement.addEventListener("htmx:after:settle", (event) =>
        recordPage(grid, event),
    )

    // A 204 swaps nothing, so it dispatches no settle: the reload's cursor leads to no assets now
    assetsElement.addEventListener("htmx:after:request", (event) => {
        const page = pageOfSpacer(grid, event.target)

        if (page && getResponseStatus(event) === 204) {
            console.debug(
                "The folded page after %s has no assets left, dropping its spacer",
                page.after,
            )
            keepingViewport(grid, () => {
                detachSpacer(page)
                forget(grid, page)
            })
        }
    })
}

/** The page records of the grid, for a look from the browser's console: no module asks */
export function pagesOf(assetsElement) {
    return windows.get(assetsElement)?.pages
}

/**
 * Runs `change`, a change of cells' heights anywhere in the grid (a TODO row read again), keeping the
 * cells on screen where they are however the rows above them re-wrap. A grid with no page window
 * (none bound to it) is just changed.
 */
export function keepingGridViewport(assetsElement, change) {
    const grid = windows.get(assetsElement)

    if (grid) {
        keepingViewport(grid, change)
    } else {
        change()
    }
}

/** Folds the pages above the window, as an appended page does. For the browser's console, as `pagesOf` */
export function foldPagesIfNeeded(assetsElement) {
    const grid = windows.get(assetsElement)

    if (grid) {
        keepingViewport(grid, () => foldPages(grid))
    }
}

/** Reloads the page a spacer stands for; a reload in flight is shared */
export function reloadSpacer(spacerEl) {
    const pending = pendingReloads.get(spacerEl)
    if (pending) {
        return pending
    }

    const grid = windows.get(spacerEl.parentElement)
    const page = grid && pageOfSpacer(grid, spacerEl)
    if (!page) {
        return Promise.resolve()
    }

    console.debug("Reloading the folded page after: %s", page.after)

    // The first page is requested with no cursor, as the fragment was
    const request = runSearch({
        transient: {
            ...renderedGridParamsOf(spacerEl),
            ...(page.after ? { after: page.after } : {}),
            isContinuousScroll: true,
        },
        target: spacerEl,
        swap: "afterend",
    }).finally(() => pendingReloads.delete(spacerEl))

    pendingReloads.set(spacerEl, request)

    return request
}

export function isSpacer(el) {
    return el.classList.contains(SPACER_CLASS)
}

/** Records the page a settled swap brought, reloaded into a spacer or appended, and keeps the window within its size */
function recordPage(grid, event) {
    const nodes = Array.from(event.detail.newContent)
    const reloaded = pageOfSpacer(grid, event.target)

    if (reloaded) {
        reloaded.nodes = nodes

        // The server renders the page's last cell with its cursor. The page it leads to is there
        // already, loaded or folded, unless it was dropped while this one was folded: then nothing
        // follows, and the cursor stays for the scroll to load it again
        const lastCellEl = nodes.filter(isCell).at(-1)
        if (lastCellEl) {
            if (nodes.at(-1).nextElementSibling) {
                delete lastCellEl.dataset.appSearchAfter
            } else {
                observeContinuationCell(lastCellEl)
            }
        }

        reloaded.keptHeader?.remove()
        reloaded.keptHeader = null
        detachSpacer(reloaded)
        dropPages(grid)
    } else {
        const after = pendingCursorOf(event.target)

        // Not a page: a swap of something else inside the grid
        if (after === undefined) {
            return
        }

        grid.pages.push({ after, nodes, keptHeader: null, spacer: null })
        foldPages(grid)
    }

    restoreAnchor(grid)
}

function foldPages(grid) {
    while (isOverfull(grid)) {
        const page = loadedPages(grid)[0]

        if (isNearViewport(page)) {
            return
        }

        foldPage(grid, page)
    }
}

/**
 * A page within a viewport stays: dropped, the page on screen would come straight back through its
 * last cell. So the window grows past its size while the modal walks up away from the viewport, and
 * the next scroll trims it.
 */
function dropPages(grid) {
    while (isOverfull(grid)) {
        const page = loadedPages(grid).at(-1)

        if (isNearViewport(page)) {
            return
        }

        dropPage(grid, page)
    }
}

function isOverfull(grid) {
    return (
        grid.assetsElement.querySelectorAll(".cell").length >
            MAX_LOADED_CELLS && loadedPages(grid).length > 2
    )
}

function foldPage(grid, page) {
    const bounds = cellBounds(page)

    // Its cells all left the grid, so there is nothing to fold or bring back; its headers stay for
    // the groups they still count
    if (!bounds) {
        forget(grid, page)
        return
    }

    // The header of a group still open at the page's end (the next page continues it with no header
    // of its own) stays with the group's loaded cells
    const elements = connectedElements(page)
    const nextPage = loadedPages(grid)[1]
    const nextFirstEl = nextPage && connectedElements(nextPage)[0]
    const groupContinues = !nextFirstEl || !isHeader(nextFirstEl)
    const keptHeader = groupContinues
        ? (elements.findLast(isHeader) ?? null)
        : null

    const spacerEl = document.createElement("div")
    spacerEl.className = SPACER_CLASS
    spacerEl.dataset.appSearchAfter = page.after ?? ""
    spacerEl.style.height = `${bounds.bottom - bounds.top}px`

    // After the page's last element, so it follows the kept header and precedes the next page
    elements.at(-1).after(spacerEl)
    page.nodes.forEach((node) => {
        if (node !== keptHeader) {
            node.remove()
        }
    })

    Object.assign(page, { nodes: [], keptHeader, spacer: spacerEl })
    getSpacerObserver().observe(spacerEl)

    console.debug(
        "Folded the page after %s into a spacer of %dpx",
        page.after,
        bounds.bottom - bounds.top,
    )
    noteGridChange()
}

function dropPage(grid, page) {
    page.nodes.forEach((node) => node.remove())
    forget(grid, page)

    // What is now last continues to the dropped page: a cell, or the header of a group the page went
    // on under (a cursor handed to it, `keepingCursor`), so the page comes back under it. A spacer last
    // needs nothing: its reload keeps the cursor its last cell is rendered with, since nothing follows
    const heirEl = cursorHeirOf(grid.assetsElement)
    if (heirEl) {
        continueFrom(heirEl, page.after)
    }

    console.debug("Dropped the page after %s", page.after)
    noteGridChange()
}

function detachSpacer(page) {
    spacerObserver?.unobserve(page.spacer)
    page.spacer.remove()
    page.spacer = null
}

function forget(grid, page) {
    grid.pages.splice(grid.pages.indexOf(page), 1)
}

/** Within a viewport of the screen, the spacers' observer margin, so a page folded here is not reloaded at once */
function isNearViewport(page) {
    const bounds = cellBounds(page)
    const margin = window.innerHeight

    return bounds !== null && bounds.bottom > -margin && bounds.top < 2 * margin
}

/**
 * The viewport top of the page's first cell and bottom of its last, or null with no cell left. Headers
 * are left out: one above the pane sticks to its top, so its box says nothing of where the page is.
 */
function cellBounds(page) {
    const cells = connectedElements(page).filter(isCell)

    if (cells.length === 0) {
        return null
    }

    return {
        top: cells[0].getBoundingClientRect().top,
        bottom: cells.at(-1).getBoundingClientRect().bottom,
    }
}

/**
 * Keeps the cells on screen where they are across `change`, however the rows above them re-wrap. Its
 * anchor is its own, so a change made while a page's swap is out leaves the swap's anchor alone
 */
function keepingViewport(grid, change) {
    const anchor = anchorOf(grid)
    change()
    keepInPlace(grid, anchor)
}

/** Notes the anchor before a page's swap moves anything, for `restoreAnchor` once the page is in */
function noteAnchor(grid) {
    grid.anchor = anchorOf(grid)
}

function restoreAnchor(grid) {
    const { anchor } = grid
    grid.anchor = null
    keepInPlace(grid, anchor)
}

/** The first cell on screen, or the first below it, with its viewport offset; null with none */
function anchorOf(grid) {
    const paneTop = grid.scrollElement.getBoundingClientRect().top

    for (const el of grid.assetsElement.children) {
        if (!isCell(el)) {
            continue
        }

        const { top, bottom } = el.getBoundingClientRect()
        if (bottom > paneTop) {
            return { el, top }
        }
    }
    return null
}

/** Scrolls by however far the anchor moved, so it is back at its offset */
function keepInPlace(grid, anchor) {
    if (!anchor?.el.isConnected) {
        return
    }

    const shift = anchor.el.getBoundingClientRect().top - anchor.top
    if (shift !== 0) {
        grid.scrollElement.scrollTop += shift
    }
}

function getSpacerObserver() {
    spacerObserver ??= new IntersectionObserver(
        (entries) => {
            entries.forEach((entry) => {
                if (entry.isIntersecting) {
                    reloadSpacer(entry.target)
                }
            })
        },
        {
            // One viewport above and below, as the lazy images are loaded
            rootMargin: "100% 0px",
        },
    )

    return spacerObserver
}

function pageOfSpacer(grid, el) {
    return grid.pages.find((page) => page.spacer === el)
}

function loadedPages(grid) {
    return grid.pages.filter((page) => !page.spacer)
}

function connectedElements(page) {
    return page.nodes.filter(
        (node) => node instanceof Element && node.isConnected,
    )
}

function isCell(node) {
    return node instanceof Element && node.classList.contains(CELL_CLASS)
}

function isHeader(node) {
    return node.classList.contains(HEADER_CLASS)
}

/** Cells left the grid: the group headers recount */
function noteGridChange() {
    Alpine.store(Const.state.selectedAssets).noteGridChange()
}
