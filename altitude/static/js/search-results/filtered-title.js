import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { literalsOf } from "../fragments/helpers.js"
import { ID_LISTS, idsOf } from "../stores/search-params.js"
import { leaveSelection } from "./leave-selection.js"
import { openSearchPanel, searchByFilters } from "./search-panel.js"
import { runSearch } from "./search.js"

const FILTER_KEY = "appFilter"

export function bindFilteredTitle({ fragmentEl }) {
    const chipEls = () =>
        Array.from(fragmentEl.querySelectorAll(`[${Const.attributes.filter}]`))

    chipEls().forEach((chipEl) => {
        chipEl
            .querySelector(`[${Const.attributes.chipRemove}]`)
            .addEventListener("click", () => {
                leaveSelection(() => {
                    chipEl.remove()
                    searchByFilters(filtersOf(chipEls()))
                })
            })
    })

    fragmentEl
        .querySelector(`[${Const.attributes.editFilters}]`)
        ?.addEventListener("click", () => openSearchPanel())
}

export function searchAgainForPersonChip(personId) {
    if (!showsPersonChip(personId)) {
        return false
    }

    runSearch()
    return true
}

export function showsPersonChip(personId) {
    return Array.from(
        document.querySelectorAll(`[${Const.attributes.filter}]`),
    ).some((chipEl) => literalsOf(chipEl, FILTER_KEY).personId === personId)
}

function filtersOf(chipEls) {
    const filters = {
        peopleMatch:
            Alpine.store(Const.state.searchParams)?.peopleMatch ?? null,
    }

    chipEls.forEach((chipEl) => {
        Object.entries(literalsOf(chipEl, FILTER_KEY)).forEach(
            ([param, value]) => {
                filters[param] = ID_LISTS.includes(param)
                    ? [...idsOf(filters[param]), value].join(",")
                    : value
            },
        )
    })

    return filters
}
