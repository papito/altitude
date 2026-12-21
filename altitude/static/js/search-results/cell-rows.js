import { Const } from "../constants.js"
import { reportFailure } from "../common/request-failure.js"
import { http } from "../http/client.js"
import { cellsOf, loadedAssetIds, thumbnailsOf } from "./cells.js"
import { keepingGridViewport } from "./page-window.js"
import { ALL, createRowRefresh } from "./row-refresh.js"

/**
 * ROWS OF CELLS
 *
 * Rows of the cells' metadata (TODO rows, Location rows) read again from their route after a
 * change. When and of which assets is `row-refresh.js`'s; this module reads the rows and hands them
 * to their kind's swap.
 */

/**
 * The function that asks for rows of a kind, as `ask` of `row-refresh.js` takes them:
 * - `isOn()`: whether the rows are read now
 * - `path()`: the route that answers them, read as each request goes
 * - `rowClass`: the class of the row that each entry of an answer holds
 * - `swap(metadataEl, rowEl)`: puts a copy of the asset's row (null when its entry holds none) in a
 *   cell's metadata
 */
export function createCellRows({ isOn, path, rowClass, swap }) {
    /**
     * One request for the rows of up to `Const.search.maxRowAssets` assets. It gives up after
     * `Const.http.requestTimeoutMs`, so the reads after it go on.
     */
    async function readRows(assetIds) {
        const response = await http.post(
            path(),
            { assetIds },
            { responseType: "text", timeout: Const.http.requestTimeoutMs },
        )
        // Never swapped in: its entries are templates, which the parser puts in the head when they
        // come before any content of the body
        const answerDoc = new DOMParser().parseFromString(
            response.data,
            "text/html",
        )
        const entryEls = answerDoc.querySelectorAll(
            `template[${Const.attributes.appAssetId}]`,
        )

        // Cells anywhere above the screen can grow or shrink with their rows
        keepingGridViewport(document.getElementById("assets"), () => {
            for (const entryEl of entryEls) {
                const rowEl = entryEl.content.querySelector(`.${rowClass}`)
                const assetId = entryEl.getAttribute(
                    Const.attributes.appAssetId,
                )
                for (const cellEl of cellsOf(assetId)) {
                    const metadataEl =
                        cellEl.querySelector(":scope > .metadata")
                    if (metadataEl) {
                        swap(
                            metadataEl,
                            rowEl && document.importNode(rowEl, true),
                        )
                    }
                }
            }
        })
    }

    return createRowRefresh({
        isOn,
        assetIdsOf: (asked) =>
            asked === ALL
                ? loadedAssetIds()
                : asked.filter((assetId) => thumbnailsOf(assetId).length > 0),
        refresh: readRows,
        onFailure: (error) => reportRowsFailure(error, rowClass),
        batchSize: Const.search.maxRowAssets,
    }).ask
}

/**
 * A failed read is reported as a failed htmx request is, by the same rule (`reportFailure`). A read
 * that got no answer (its time ran out, the connection was lost) is logged alone, as htmx leaves one
 * unreported.
 */
function reportRowsFailure(error, rowClass) {
    const response = error?.response
    if (!response) {
        console.error("Reading the %s rows got no answer", rowClass, error)
        return
    }

    reportFailure({
        status: response.status,
        contentType: response.headers?.["content-type"],
        text: response.data,
        path: error.config?.url,
    })
}
