import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { cellsOf } from "./cells.js"
import { decrementDateGroupOf } from "./date-groups.js"
import { keepingCursor } from "./infinite-scroll.js"
import { searchAgain } from "./search.js"

/**
 * The one place an asset's cells leave the grid on a user action (a page's repeated cells are dropped as
 * it lands, `dropRepeatedCells` in `infinite-scroll.js`). Each cell leaves its group's header count, but the footer
 * total counts assets, so it drops by one per asset that had a cell. The asset leaves the
 * Selection with its cells, picked or excluded (`forget`): the search no longer matches it. The
 * next page's cursor stays in the grid when its cell leaves (`keepingCursor`); a grid left empty
 * with pages still to load is searched again. So are results whose last match left: what the
 * server renders for a search that finds nothing (the empty state among it) replaces a title, a
 * toolbar and a Triage row that speak of assets no longer there.
 */
export function removeAssetsFromGrid(assetIds) {
    const selectedAssets = Alpine.store(Const.state.selectedAssets)
    const resultsTotal = Alpine.store(Const.state.resultsTotal)
    const removedIds = []

    const removeCells = () => {
        for (const assetId of assetIds) {
            const cellEls = cellsOf(assetId)
            if (cellEls.length === 0) {
                continue
            }

            for (const cellEl of cellEls) {
                decrementDateGroupOf(cellEl)
                cellEl.remove()
            }
            removedIds.push(assetId)
        }
    }

    // With no grid there is no cell to remove either
    const gridEl = document.getElementById("assets")
    const continues = !gridEl || keepingCursor(gridEl, removeCells)

    if (removedIds.length > 0) {
        selectedAssets.forget(removedIds)
        selectedAssets.noteGridChange()
        resultsTotal.decrement(removedIds.length)
    }

    // A capped total never reaches zero here: emptying more than the cap takes an op on everything
    // the results hold, which searches again itself
    const isEmptied =
        removedIds.length > 0 &&
        !resultsTotal.isCapped &&
        resultsTotal.count === 0

    if (!continues || isEmptied) {
        searchAgain()
    }
}
