import { passesFilter } from "../../common/name-key.js"

export function helpPages() {
    return {
        filter: "",

        get isFiltered() {
            return this.filter.trim() !== ""
        },

        shows(el) {
            return [...el.querySelectorAll("a")].some((linkEl) =>
                passesFilter(linkEl.textContent, this.filter),
            )
        },
    }
}
