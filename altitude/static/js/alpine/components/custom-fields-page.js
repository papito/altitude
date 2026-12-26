import { passesFilter } from "../../common/name-key.js"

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
