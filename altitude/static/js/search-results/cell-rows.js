import { Const } from "../constants.js"
import { reportUnaskedReadFailure } from "../common/request-failure.js"
import { http } from "../http/client.js"
import { cellsOf, loadedAssetIds, thumbnailsOf } from "./cells.js"
import { keepingGridViewport } from "./page-window.js"
import { ALL, createRowRefresh } from "./row-refresh.js"

export function createRowReload({ isOn, path, rowClass, swap }) {
    async function readRows(assetIds) {
        const response = await http.post(
            path(),
            { assetIds },
            { responseType: "text", timeout: Const.http.requestTimeoutMs },
        )
        const answerDoc = new DOMParser().parseFromString(
            response.data,
            "text/html",
        )
        const entryEls = answerDoc.querySelectorAll(
            `template[${Const.attributes.appAssetId}]`,
        )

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
                            entryEl.content,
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
        onFailure: reportUnaskedReadFailure,
        batchSize: Const.search.maxRowAssets,
    }).ask
}
