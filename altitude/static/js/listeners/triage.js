import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { reportSorted } from "../assets/asset-actions.js"
import { runSearch } from "../search-results/search.js"
import { NONE } from "../search-results/todo-refresh.js"

/**
 * Triage's row under the results toolbar. The Triage summary loads once and is reloaded after any
 * change it counts, with the TODO rows of the cells (`app.reloadTriage`): `peopleChanged` covers
 * asset mutations, Person changes and Face corrections, any of which can make a Person Unknown or
 * named or take an asset out of triage. The row's button moves a selection out of Triage on the
 * click, with no confirmation; with no selection it moves everything the search matches, which a
 * dialog confirms first.
 */
export function registerTriageListeners(app) {
    // An asset mutation names the assets it touched (`refreshCounts`), whose rows alone can change.
    // A change of a Person or of a Face's Person names none: it can make any asset's people Unknown
    // or named, so every loaded cell's row is read again
    document.body.addEventListener(Const.events.peopleChanged, (event) => {
        app.reloadTriage({ assetIds: event.detail?.assetIds })
    })

    // Whether a selection's sort is out. Until it settles, failed or not, the button does nothing: a
    // second sort of the same IDs would wait for the first and answer that it sorted none, and once
    // the first had cleared the selection a press would ask for the whole results' confirmation
    let sortingSelection = false

    document.body.addEventListener(
        Const.events.sortOutOfTriageRequested,
        () => {
            if (sortingSelection) {
                return
            }

            const selectedAssets = Alpine.store(Const.state.selectedAssets)

            if (!selectedAssets.isEmpty) {
                sortingSelection = true
                app.assetActions
                    .sortAssets({ assetIds: selectedAssets.toArray() })
                    .finally(() => {
                        sortingSelection = false
                    })
                return
            }

            // The dialog counts the search the button's total counts, whatever was asked for since,
            // and its submit sends the search's filters back, so the server sorts what the search
            // matches by then. A search the server will not sort whole (one with a description)
            // opens no dialog: its refusal is reported as a failed open is. The button is the
            // source, as it declares the JSON body (`hx-json-enc`) and holds no field: with no
            // source htmx takes the target for it, and would send the fields of the dialog last
            // opened there with these
            htmx.ajax(
                "POST",
                `/htmx/batch/r/${app.context.getRepoId()}/dialogs/confirm`,
                {
                    source: "#sortOutOfTriage",
                    swap: "innerHTML",
                    target: "#modalContent",
                    values: {
                        op: Const.batchOps.sort,
                        ...Alpine.store(
                            Const.state.searchParams,
                        ).countedParams(),
                    },
                },
            )
        },
    )

    /**
     * The sort its dialog confirmed is done. The same search runs again, since what it matched has
     * left Triage: the results now hold what arrived meanwhile, or nothing, and narrowed results then
     * show the empty state. The number reported is the server's, which can differ from the one the
     * dialog showed. Every count a sort changes reloads, as after a selection's sort, and so do the
     * folder tree and the Location list in full where the sort took a Triaged one into Browse. No
     * TODO row is read again (`NONE`): the search renders every cell anew, and the cells still on
     * screen until it lands are the outgoing grid's.
     */
    document.body.addEventListener(Const.events.batchOpDone, (event) => {
        if (event.detail.op !== Const.batchOps.sort) {
            return
        }

        reportSorted(event.detail.taken)
        runSearch()
        app.assetActions.refreshCounts({ assetIds: NONE })
    })
}

// Whether a reload is already asked for in the running task
let reloadPending = false

/**
 * Does nothing while no summary is shown: outside Triage, or over narrowed results. One change
 * asks several times in one task (`refreshCounts` reloads the nav and the Location counts and
 * announces `peopleChanged`), so the asks join one microtask: one change, one request. The host's requests queue (htmx's default `hx-sync`), so a reload asked while
 * one is in flight reads the counts after it lands, and no response is swapped in after a newer one.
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
