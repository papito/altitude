import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { requestBatchOpDialog } from "../assets/batch-op.js"
import { reloadTriageTodos } from "../search-results/todo-rows.js"

export function registerTriageListeners(app) {
    document.body.addEventListener(Const.events.peopleChanged, (event) => {
        if (!event.detail?.countsOnly) {
            reloadTriageSummary()
            reloadTriageTodos()
        }
    })

    let sortingPicked = false

    document.body.addEventListener(
        Const.events.sortOutOfTriageRequested,
        () => {
            if (sortingPicked) {
                return
            }

            const selectedAssets = Alpine.store(Const.state.selectedAssets)

            if (selectedAssets.size > 0) {
                sortingPicked = true
                app.assetActions
                    .sortAssets({ assetIds: selectedAssets.toArray() })
                    .finally(() => {
                        sortingPicked = false
                    })
                return
            }

            requestBatchOpDialog({ op: Const.batchOps.sort })
        },
    )
}

export function reloadTriageSummary() {
    const hostEl = document.getElementById("triageSummary")
    if (!hostEl) {
        return
    }

    htmx.ajax("GET", hostEl.getAttribute("hx-get"), {
        source: hostEl,
        target: hostEl,
        swap: "innerHTML",
    })
}
