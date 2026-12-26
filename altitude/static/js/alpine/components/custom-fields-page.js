import { passesFilter } from "../../common/name-key.js"

/** The Custom fields page's filter, kept above the list so that a reload of the list keeps it */
export function customFieldsPage() {
    return {
        filter: "",

        shows(rowEl) {
            return passesFilter(rowEl.dataset.appFilterText, this.filter)
        },

        showsNone(rootEl) {
            return ![...rootEl.querySelectorAll("[data-app-filter-text]")].some(
                (rowEl) => this.shows(rowEl),
            )
        },
    }
}
