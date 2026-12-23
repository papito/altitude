import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { requestBatchOpDialog } from "../assets/batch-op.js"

/**
 * Triage's row under the results toolbar, and the toolbar's button that moves assets out of Triage. The
 * Triage summary loads once and is reloaded after any change it counts, with the TODO rows of the cells
 * (`app.reloadTriage`): `peopleChanged` covers asset mutations, Person changes and Face corrections, any
 * of which can make a Person Unknown or named or take an asset out of triage. The button moves picked
 * assets out of Triage on the click, with no confirmation; with nothing selected, and after Select all,
 * it moves everything the search matches but the Exclusions, which a dialog confirms first; what follows
 * is every confirmed Batch op's (`assets.js`).
 */
export function registerTriageListeners(app) {
    // An asset mutation names the assets it touched (`refreshCounts`), whose rows alone can change.
    // A change of a Person or of a Face's Person names none: it can make any asset's people Unknown
    // or named, so every loaded cell's row is read again
    document.body.addEventListener(Const.events.peopleChanged, (event) => {
        app.reloadTriage({ assetIds: event.detail?.assetIds })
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

// Whether a reload is already asked for in the running task
let reloadPending = false

/**
 * Does nothing while no summary is shown: outside Triage, or over narrowed results. One change
 * asks several times in one task (`refreshCounts` reloads the nav and the Location counts and
 * announces `peopleChanged`), so the asks join one microtask: one change, one request. The host's
 * requests queue (htmx's default `hx-sync`), so a reload asked while one is in flight reads the counts
 * after it lands, and no response is swapped in after a newer one.
 */
export function reloadTriageSummary() {
    if (reloadPending || !document.getElementById("triageSummary")) {
        return
    }

    reloadPending = true

    queueMicrotask(() => {
        reloadPending = false

        const hostEl = document.getElementById("triageSummary")
        htmx.ajax("GET", hostEl.getAttribute("hx-get"), {
            source: hostEl,
            target: hostEl,
            swap: "innerHTML",
        })
    })
}
