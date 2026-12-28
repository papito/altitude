import { focusBack, isLastPressByPointer } from "../../common/focus.js"
import { dropRepeat } from "../../common/held-key.js"
import { Const } from "../../constants.js"
import { leaveSelection } from "../../search-results/leave-selection.js"
import {
    openSearchPanel,
    searchByFilters,
    searchOfForm,
    showFormFilterCount,
} from "../../search-results/search-panel.js"
import { idsOf } from "../../stores/search-params.js"
import { carriedBy } from "./filter-combobox.js"

const { all, any } = Const.search.peopleMatch

const CHIP_REMOVE = `[${Const.attributes.chipRemove}]`

export function searchPanel() {
    // In a call from a nested component, Alpine's `$root` is that component's
    // root, not the form
    let formEl = null

    return {
        matchesAll: true,
        view: null,
        triaged: null,
        fieldValuesStatus: "",
        dropRepeat,

        init() {
            formEl = this.$el
            this.matchesAll = formEl.elements.peopleMatch?.value !== any
            this.view = formEl.elements.view?.value ?? null
            this.triaged = formEl.elements.triaged?.value ?? null
            this.countFilters()
        },

        searchesIn(view, triaged) {
            return this.view === view && this.triaged === triaged
        },

        searchIn(view, triaged) {
            this.view = formEl.elements.view.value = view
            this.triaged = formEl.elements.triaged.value = triaged
            this.countFilters()
        },

        countFilters() {
            showFormFilterCount(formEl)
        },

        toggleMatch() {
            this.setMatch(!this.matchesAll)
        },

        setMatch(matchesAll) {
            this.matchesAll = matchesAll
            if (formEl.elements.peopleMatch) {
                formEl.elements.peopleMatch.value = matchesAll ? all : any
            }
        },

        onFieldValueClick(event) {
            const removeEl = event.target.closest(CHIP_REMOVE)
            if (!removeEl) {
                return
            }

            const chipEl = removeEl.closest(`[${Const.attributes.optionId}]`)
            const { id, label } = carriedBy(chipEl)
            const picksEl = formEl.elements.fieldValues
            const nextEl =
                chipEl.nextElementSibling ?? chipEl.previousElementSibling

            this.fieldValuesStatus = `${label} removed`
            if (nextEl) {
                picksEl.value = idsOf(picksEl.value)
                    .filter((pick) => pick !== id)
                    .join(",")
                chipEl.remove()
                focusBack(
                    nextEl.querySelector(CHIP_REMOVE),
                    isLastPressByPointer(),
                )
            } else {
                this.$refs.fieldValues.remove()
                formEl.elements.describe.focus()
            }
            this.countFilters()
        },

        searchOnEnter(event) {
            if (event.shiftKey || event.isComposing) {
                return
            }

            event.preventDefault()
            if (!event.repeat) {
                formEl.requestSubmit()
            }
        },

        clear() {
            const describeEl = formEl.elements.describe

            describeEl.value = ""
            formEl.elements.q.value = ""
            this.setMatch(true)
            this.$refs.fieldValues?.remove()
            formEl
                .querySelectorAll("[x-data]")
                .forEach((fieldEl) =>
                    fieldEl.dispatchEvent(
                        new CustomEvent("search-panel-clear"),
                    ),
                )
            this.countFilters()
            describeEl.focus()
        },

        search() {
            const filters = searchOfForm(formEl)

            filters.q = filters.q.trim()
            if (
                filters.peopleMatch === all ||
                idsOf(filters.personId).length < 2
            ) {
                filters.peopleMatch = null
            }

            leaveSelection(
                () => searchByFilters(filters),
                () => openSearchPanel(filters),
            )
        },
    }
}
