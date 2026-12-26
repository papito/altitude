import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { cellsOf } from "./cells.js"
import { decrementDateGroupOf } from "./date-groups.js"
import { keepingCursor } from "./infinite-scroll.js"
import { searchAgain } from "./search.js"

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

    const gridEl = document.getElementById("assets")
    const continues = !gridEl || keepingCursor(gridEl, removeCells)

    if (removedIds.length > 0) {
        selectedAssets.forget(removedIds)
        selectedAssets.noteGridChange()
        resultsTotal.decrement(removedIds.length)
    }

    const isEmptied =
        removedIds.length > 0 &&
        !resultsTotal.isCapped &&
        resultsTotal.count === 0

    if (!continues || isEmptied) {
        searchAgain()
    }
}
