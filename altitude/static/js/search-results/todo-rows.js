import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { context } from "../context.js"
import { createRowReload } from "./cell-rows.js"
import { TRIAGE_TODOS_FIELD } from "./metadata-fields.js"

export const reloadTriageTodos = createRowReload({
    isOn: () =>
        Boolean(Alpine.store(Const.state.currentView)?.isTriageView()) &&
        context.getGridMetadataFields().has(TRIAGE_TODOS_FIELD),
    path: () => `/htmx/triage/r/${context.getRepoId()}/todos`,
    rowClass: TRIAGE_TODOS_FIELD,
    swap: (metadataEl, rowEl) => {
        metadataEl.querySelector(`:scope > .${TRIAGE_TODOS_FIELD}`)?.remove()
        if (rowEl) {
            metadataEl.prepend(rowEl)
        }
    },
})
