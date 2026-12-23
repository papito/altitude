import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { requestBatchOpDialog } from "../assets/batch-op.js"
import { reloadTriageTodos } from "../search-results/todo-rows.js"

/**
 * Triage's row under the results toolbar, and the toolbar's button that moves assets out of Triage. The
 * Triage summary loads once and is reloaded after any change it counts, with the TODO rows of the cells:
 * after a change to assets by the after-change module (`assets/after-change.js`), and here after a Person
 * change or a Face correction, which can make a Person Unknown or named. The button moves picked
 * assets out of Triage on the click, with no confirmation; with nothing selected, and after Select all,
 * it moves everything the search matches but the Exclusions, which a dialog confirms first; what follows
 * is every confirmed Batch op's (`assets.js`).
 */
export function registerTriageListeners(app) {
    // A change of a Person or of a Face's Person names no asset: it can make any asset's people Unknown
    // or named, so every loaded cell's row is read again. With `countsOnly` the after-change module has
    // asked already
    document.body.addEventListener(Const.events.peopleChanged, (event) => {
        if (!event.detail?.countsOnly) {
            reloadTriageSummary()
            reloadTriageTodos()
        }
    })

    // Whether a sort of picked assets is out. Until it settles, failed or not, the button does nothing:
    // a second sort of the same IDs would wait for the first and answer that it sorted none, and once
    // the first had unpicked them a press would ask for the whole results' confirmation
    let sortingPicked = false

    document.body.addEventListener(
        Const.events.sortOutOfTriageRequested,
        () => {
            if (sortingPicked) {
                return
            }

            const selectedAssets = Alpine.store(Const.state.selectedAssets)

            // Only a sort takes everything with nothing selected too, so what is picked decides, and
            // not the all state alone, which decides for the other ops (`startBatchOp`)
            if (selectedAssets.size > 0) {
                sortingPicked = true
                app.assetActions
                    .sortAssets({ assetIds: selectedAssets.toArray() })
                    .finally(() => {
                        sortingPicked = false
                    })
                return
            }

            // The dialog counts the search the button's total counts, and its submit sends the search's
            // filters back, so the server sorts what the search matches by then. A search the server will
            // not sort whole (one with a description) opens no dialog: its refusal is reported as a failed
            // open is
            requestBatchOpDialog({ op: Const.batchOps.sort })
        },
    )
}

/**
 * Does nothing while no summary is shown: outside Triage, or over narrowed results. The host's
 * requests queue (htmx's default `hx-sync`), so a reload asked while one is in flight reads the counts
 * after it lands, and no response is swapped in after a newer one.
 */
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
