import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import {
    CELL_CLASS,
    cursorHeirOf,
    cursorHolderOf,
    HEADER_CLASS,
} from "./cells.js"
import { runSearch } from "./search.js"

/**
 * INFINITE SCROLL
 *
 * The last cell of a page carries the cursor the next page continues from (`data-app-search-after`).
 * When it comes into view, the page is requested through the search funnel and appended after it;
 * the cell loses the attribute as it loads, so each page loads once.
 *
 * The page window (`page-window.js`) folds pages far above into spacers and drops pages far below. It
 * learns which cursor an arriving page was requested with from the request in flight here.
 *
 * The cursor lives on one element, so it must outlive that element leaving the grid: a dropped page
 * hands it back to the last cell, and a removed cell (a recycle, a move, Curation's recycling) to the
 * grid's last element, which may be a group header whose rest the next page brings (`keepingCursor`).
 * A cell removed while its own page is in flight hands on the cursor that page was asked with once the
 * request settles, since the page has nowhere to land.
 *
 * An appended page shows no asset twice: a cell it brings that the grid already holds is dropped as it
 * lands (`dropRepeatedCells`). Keyset pages repeat a cell when the order moved under the cursor: a
 * Sequence's first capture moved by a move, a merge or an Undo putting a Pick back, or a Pick Curation
 * cleared now matching under No sequence.
 *
 * The server knows nothing of the Selection, so a page's cells are painted from its store as they land,
 * appended or reloaded into a folded page's spacer: a picked or excluded cell that left with its page
 * comes back as it was, and after Select all every new one arrives selected.
 *
 * A continuation is sent with the layout and grouping its results fragment was rendered with, not the
 * store's: the crowded-pin panel's grid is a plain grid while the store says map.
 */

// A cell that has already loaded its page keeps the class but loses the attribute, so only the one
// page still to be loaded is ever picked up
const CONTINUATION_SELECTOR = ".last-cell[data-app-search-after]"

// The page request in flight per last cell, with its cursor: a second caller (the modal stepping past
// the cell the scroll is loading, or the reverse) shares it, and the page window reads the cursor off
// it when the page settles
const pendingPageLoads = new WeakMap()

let nextPageObserver = null

/**
 * Loads the page `fromEl` continues to, after the element carrying its cursor: `fromEl` itself, or the
 * group header after it that the cursor was handed to once the cells beyond it left the grid. A page
 * already in flight shares its request.
 */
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

    // One request per cell, whatever the scroll does afterwards: a page that fails is not asked for
    // again, and the snackbar's report of it is all there is to see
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

/** `el`, or the group header right after it that carries the cursor or its request in flight */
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

/**
 * Makes `el`, a cell or a group header, the one the next page continues from at `after`, watched as a
 * last cell is, so it loads at once when in view
 */
export function continueFrom(el, after) {
    el.dataset.appSearchAfter = after
    observeContinuationCell(el)
}

/**
 * Runs `remove`, which takes elements out of `gridEl`, so that the next page's cursor outlives the element
 * carrying it: the cursor goes to the grid's last element left (`cursorHeirOf`). A page spacer left last
 * needs none, as its reload brings its own. An element removed while the page after it is in flight is
 * the cursor's holder too: that page lands after the element, so with it gone the page is lost, and the
 * cursor it was asked with goes on once the request settles (`continueWhenSettled`). Answers false when
 * the grid is left empty with pages still to load, which only a new search can reach.
 */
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

/**
 * The element of `gridEl` whose next page is in flight, or null. It was the grid's last element when it
 * asked, and the page lands right after it, so one that is no longer last has its page in already.
 */
function loadingElOf(gridEl) {
    const lastEl = gridEl.lastElementChild
    return lastEl && pendingPageLoads.has(lastEl) ? lastEl : null
}

/**
 * Hands the cursor a removed element's page was asked with to the grid's last element once that request
 * settles, the page it brings having had nowhere to land. Nothing when the grid has gone, or a cursor or
 * a request of its own is in it by then (a new search, or a page spacer's reload).
 */
function continueWhenSettled(gridEl, loadingEl) {
    const { after, request } = pendingPageLoads.get(loadingEl)
    // A failed request was reported where it failed; the cursor goes on all the same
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

/** The cursor of the page `lastCellEl` is loading, or undefined when none is in flight */
export function pendingCursorOf(lastCellEl) {
    return pendingPageLoads.get(lastCellEl)?.after
}

/** The layout and grouping the grid holding `cellEl` was rendered with, from its results fragment */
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

/**
 * Watches the grid's last cell and those of the pages appended to it. A page arriving is the one
 * moment cells enter the grid, so the selection store is told then: it paints them, and the group
 * headers recount.
 */
export function bindInfiniteScroll({ assetsElement }) {
    const observer = getNextPageObserver()

    if (assetsElement.dataset.appInfiniteScrollBound !== "true") {
        assetsElement.dataset.appInfiniteScrollBound = "true"

        // Fires once per swap with the nodes htmx inserted: the next page, with its own last cell
        // among them, or a page reloaded above the window, whose last cell nothing continues from
        assetsElement.addEventListener("htmx:after:settle", (event) => {
            const nodes = Array.from(event.detail.newContent)
            // An appended page alone: a reloaded spacer's page may overlap the one below it, as the page
            // window allows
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

/**
 * Drops the cells of an appended page (`nodes`) that the grid already shows, by their ID, so an asset keeps
 * the cell it had: the footer total and the headers' counts are the server's counts of matches, which a
 * repeat does not change. The page's last cell may be one, so the cursor goes on (`keepingCursor`). A
 * header the page brought that is left with no cell under it goes too, unless it is the grid's last
 * element and so holds the cursor for the rest of its group.
 */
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

/** Watches `cellEl`, the last cell again once the page after it was dropped; fires at once if it is in view */
export function observeContinuationCell(cellEl) {
    getNextPageObserver().observe(cellEl)
}

/**
 * Observes the cursor cells under `root` that nothing follows: a reloaded page's last cell carries a
 * cursor too, but the page it leads to is already there.
 */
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
