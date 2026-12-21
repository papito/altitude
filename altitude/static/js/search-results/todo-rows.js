import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { context } from "../context.js"
import { createRowReload } from "./cell-rows.js"
import { TRIAGE_TODOS_FIELD } from "./metadata-fields.js"

/**
 * TODO ROWS
 *
 * The TODO rows of Triage's cells read again after a change of their to-dos (`cell-rows.js`).
 *
 * The refresh is on in Triage while the "Triage To-dos" switch is, whatever the results show, since
 * narrowed results (a Triage subset among them) have rows to keep current and no summary. Rows hidden
 * by the switch are not read; turning it on reads every loaded cell's (`viewSettings`).
 */

/**
 * Reads the TODO rows of `assetIds` (any iterable) again; with none given, those of every loaded
 * cell, and with `NONE`, or an empty list, none (`row-refresh.js`). A change asks after its own
 * write has answered, so the read sees it; one that touched no loaded cell asks for nothing.
 */
export const reloadTriageTodos = createRowReload({
    isOn: () =>
        Boolean(Alpine.store(Const.state.currentView)?.isTriageView()) &&
        context.getGridMetadataFields().has(TRIAGE_TODOS_FIELD),
    path: () => `/htmx/triage/r/${context.getRepoId()}/todos`,
    rowClass: TRIAGE_TODOS_FIELD,
    // A to-do fixed inside its own Triage subset leaves the cell in the grid: only its badge goes
    swap: (metadataEl, rowEl) => {
        metadataEl.querySelector(`:scope > .${TRIAGE_TODOS_FIELD}`)?.remove()
        if (rowEl) {
            metadataEl.prepend(rowEl)
        }
    },
})
