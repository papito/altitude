import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { requestBatchOpDialog, startBatchOp } from "../assets/batch-op.js"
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

            const op = Const.batchOps.sort

            if (Alpine.store(Const.state.selectedAssets).isEmpty) {
                requestBatchOpDialog({ op })
                return
            }

            startBatchOp({
                op,
                onPicked: (assetIds) => {
                    sortingPicked = true
                    app.assetActions.sortAssets({ assetIds }).finally(() => {
                        sortingPicked = false
                    })
                },
            })
        },
    )
}

export const reloadTriageSummary = () => reloadHost("triageSummary")

export const reloadDuplicatesNotice = () => reloadHost("duplicatesNotice")

function reloadHost(id) {
    const hostEl = document.getElementById(id)
    if (!hostEl) {
        return
    }

    htmx.ajax("GET", hostEl.getAttribute("hx-get"), {
        source: hostEl,
        target: hostEl,
        swap: "innerHTML",
    })
}
