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

export const MAX_LOADED_CELLS = 600

const windows = new WeakMap()

const pendingReloads = new WeakMap()

let spacerObserver = null

export function bindPageWindow({ assetsElement, scrollElement, rowAbove }) {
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

    assetsElement.addEventListener("htmx:before:swap", () => noteAnchor(grid))
    rowAbove?.addEventListener("htmx:before:swap", () => {
        if (scrollElement.scrollTop > 0) {
            noteAnchor(grid)
        }
    })
    rowAbove?.addEventListener("htmx:after:swap", () => restoreAnchor(grid))
    assetsElement.addEventListener("htmx:after:settle", (event) =>
        recordPage(grid, event),
    )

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

export function pagesOf(assetsElement) {
    return windows.get(assetsElement)?.pages
}

export function keepingGridViewport(assetsElement, change) {
    const grid = windows.get(assetsElement)

    if (grid) {
        keepingViewport(grid, change)
    } else {
        change()
    }
}

export function foldPagesIfNeeded(assetsElement) {
    const grid = windows.get(assetsElement)

    if (grid) {
        keepingViewport(grid, () => foldPages(grid))
    }
}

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

function recordPage(grid, event) {
    const nodes = Array.from(event.detail.newContent)
    const reloaded = pageOfSpacer(grid, event.target)

    if (reloaded) {
        reloaded.nodes = nodes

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

    if (!bounds) {
        forget(grid, page)
        return
    }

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

function isNearViewport(page) {
    const bounds = cellBounds(page)
    const margin = window.innerHeight

    return bounds !== null && bounds.bottom > -margin && bounds.top < 2 * margin
}

function cellBounds(page) {
    // Without the headers: a stuck sticky element's rect says where it sticks,
    // not where its page is
    const cells = connectedElements(page).filter(isCell)

    if (cells.length === 0) {
        return null
    }

    return {
        top: cells[0].getBoundingClientRect().top,
        bottom: cells.at(-1).getBoundingClientRect().bottom,
    }
}

function keepingViewport(grid, change) {
    const anchor = anchorOf(grid)
    change()
    keepInPlace(grid, anchor)
}

function noteAnchor(grid) {
    grid.anchor = anchorOf(grid)
}

function restoreAnchor(grid) {
    const { anchor } = grid
    grid.anchor = null
    keepInPlace(grid, anchor)
}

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

function noteGridChange() {
    Alpine.store(Const.state.selectedAssets).noteGridChange()
}
