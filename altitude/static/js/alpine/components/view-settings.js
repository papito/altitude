import { Alpine } from "../../lib/alpine.esm.min.js"
import { Const } from "../../constants.js"
import { context } from "../../context.js"
import { reloadLocationRows } from "../../search-results/location-rows.js"
import { leaveSelection } from "../../search-results/leave-selection.js"
import {
    LOCATION_FIELD,
    TRIAGE_TODOS_FIELD,
} from "../../search-results/metadata-fields.js"
import { runSearch } from "../../search-results/search.js"
import { reloadTriageTodos } from "../../search-results/todo-rows.js"

const rowReloads = new Map([
    [TRIAGE_TODOS_FIELD, reloadTriageTodos],
    [LOCATION_FIELD, reloadLocationRows],
])

export function viewSettings() {
    return {
        isShown(field) {
            return context.getGridMetadataFields().has(field)
        },

        toggle(field) {
            if (this.isShown(field)) {
                context.removeGridMetadataField(field)
                return
            }

            context.addGridMetadataField(field)
            rowReloads.get(field)?.()
        },

        hasTodosOption() {
            return Alpine.store(Const.state.currentView).isTriageView()
        },

        hasTriageOption() {
            return Alpine.store(Const.state.currentView).isDefaultViewView()
        },

        showsTriaged() {
            return Alpine.store(Const.state.searchParams).showsTriaged()
        },

        toggleTriaged() {
            const params = { triaged: String(!this.showsTriaged()) }
            leaveSelection(() => runSearch({ params }))
        },
    }
}
