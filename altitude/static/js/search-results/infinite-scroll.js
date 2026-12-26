import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import {
    CELL_CLASS,
    cursorHeirOf,
    cursorHolderOf,
    HEADER_CLASS,
} from "./cells.js"
import { runSearch } from "./search.js"

const CONTINUATION_SELECTOR = ".last-cell[data-app-search-after]"

const pendingPageLoads = new WeakMap()

let nextPageObserver = null

export function loadNextPage(fromEl) {
    const lastCellEl = cursorHolderAfter(fromEl)
    const pending = pendingPageLoads.get(lastCellEl)
    if (pending) {
        return pending.request
    }

    const after = lastCellEl.dataset.appSearchAfter
    if (!after) {
        return Promise.resolve()
    }

    nextPageObserver?.unobserve(lastCellEl)
    delete lastCellEl.dataset.appSearchAfter

    console.debug("Loading more after: %s", after)

    const request = runSearch({
        transient: {
            ...renderedGridParamsOf(lastCellEl),
            after,
            isContinuousScroll: true,
        },
        target: lastCellEl,
        swap: "afterend",
    }).finally(() => pendingPageLoads.delete(lastCellEl))

    pendingPageLoads.set(lastCellEl, { after, request })

    return request
}

function cursorHolderAfter(el) {
    for (
        let holderEl = el.nextElementSibling;
        holderEl?.classList.contains(HEADER_CLASS);
        holderEl = holderEl.nextElementSibling
    ) {
        if (holderEl.dataset.appSearchAfter || pendingPageLoads.has(holderEl)) {
            return holderEl
        }
    }
    return el
}

export function continueFrom(el, after) {
    el.dataset.appSearchAfter = after
    observeContinuationCell(el)
}

export function keepingCursor(gridEl, remove) {
    const holderEl = cursorHolderOf(gridEl)
    const after = holderEl?.dataset.appSearchAfter
    const loadingEl = loadingElOf(gridEl)
    remove()

    if (loadingEl && !loadingEl.isConnected) {
        continueWhenSettled(gridEl, loadingEl)
        if (gridEl.children.length === 0) {
            return false
        }
    }

    if (!holderEl || holderEl.isConnected) {
        return true
    }

    nextPageObserver?.unobserve(holderEl)
    if (gridEl.children.length === 0) {
        return false
    }

    const heirEl = cursorHeirOf(gridEl)
    if (heirEl) {
        console.debug(
            "The cursor's element left the grid; continuing after: %s",
            after,
        )
        continueFrom(heirEl, after)
    }
    return true
}

function loadingElOf(gridEl) {
    const lastEl = gridEl.lastElementChild
    return lastEl && pendingPageLoads.has(lastEl) ? lastEl : null
}

function continueWhenSettled(gridEl, loadingEl) {
    const { after, request } = pendingPageLoads.get(loadingEl)
    request
        .catch(() => {})
        .then(() => {
            if (
                !gridEl.isConnected ||
                cursorHolderOf(gridEl) ||
                loadingElOf(gridEl)
            ) {
                return
            }

            const heirEl = cursorHeirOf(gridEl)
            if (heirEl) {
                console.debug(
                    "The element a page was loading after left the grid; continuing after: %s",
                    after,
                )
                continueFrom(heirEl, after)
            }
        })
}

export function pendingCursorOf(lastCellEl) {
    return pendingPageLoads.get(lastCellEl)?.after
}

export function renderedGridParamsOf(cellEl) {
    const fragment = cellEl.closest('[data-app-fragment="search-results"]')
    if (!fragment) {
        return {}
    }

    const { resultsLayout, resultsGroupBy, resultsGroupDirection } =
        fragment.dataset

    return {
        layout: resultsLayout || null,
        groupBy: resultsGroupBy || null,
        groupDirection: resultsGroupDirection || null,
    }
}

export function bindInfiniteScroll({ assetsElement }) {
    const observer = getNextPageObserver()

    if (assetsElement.dataset.appInfiniteScrollBound !== "true") {
        assetsElement.dataset.appInfiniteScrollBound = "true"

        assetsElement.addEventListener("htmx:after:settle", (event) => {
            const nodes = Array.from(event.detail.newContent)
            if (pendingPageLoads.has(event.target)) {
                dropRepeatedCells(assetsElement, nodes)
            }
            const landedEls = nodes.filter(
                (node) => node instanceof Element && node.isConnected,
            )
            landedEls.forEach((el) => {
                observeLastCell({ root: el, observer })
            })

            const selectedAssets = Alpine.store(Const.state.selectedAssets)
            selectedAssets.paintCells(
                landedEls.filter((el) => el.classList.contains(CELL_CLASS)),
            )
            selectedAssets.noteGridChange()
        })
    }

    observeLastCell({ root: assetsElement, observer })
}

function dropRepeatedCells(gridEl, nodes) {
    const arriving = new Set(nodes)
    const shown = new Set(
        Array.from(gridEl.children)
            .filter(
                (el) => !arriving.has(el) && el.classList.contains(CELL_CLASS),
            )
            .map((el) => el.id),
    )
    const repeated = nodes.filter(
        (node) =>
            node instanceof Element &&
            node.classList.contains(CELL_CLASS) &&
            shown.has(node.id),
    )
    if (repeated.length === 0) {
        return
    }

    console.debug("Dropping %d cells the grid already shows", repeated.length)
    keepingCursor(gridEl, () => repeated.forEach((cellEl) => cellEl.remove()))
    for (const headerEl of nodes) {
        if (
            headerEl instanceof Element &&
            headerEl.isConnected &&
            headerEl.classList.contains(HEADER_CLASS) &&
            !headerEl.dataset.appSearchAfter
        ) {
            const nextEl = headerEl.nextElementSibling
            if (!nextEl || nextEl.classList.contains(HEADER_CLASS)) {
                headerEl.remove()
            }
        }
    }
}

export function observeContinuationCell(cellEl) {
    getNextPageObserver().observe(cellEl)
}

function observeLastCell({ root, observer }) {
    const cellEls = root.matches(CONTINUATION_SELECTOR)
        ? [root]
        : root.querySelectorAll(CONTINUATION_SELECTOR)

    cellEls.forEach((cellEl) => {
        if (!cellEl.nextElementSibling) {
            observer.observe(cellEl)
        }
    })
}

function getNextPageObserver() {
    if (nextPageObserver) {
        return nextPageObserver
    }

    nextPageObserver = new IntersectionObserver((entries) => {
        entries.forEach((entry) => {
            if (entry.isIntersecting) {
                loadNextPage(entry.target)
            }
        })
    })

    return nextPageObserver
}
