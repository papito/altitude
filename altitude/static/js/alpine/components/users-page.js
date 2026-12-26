import { passesFilter } from "../../common/name-key.js"

export function usersPage() {
    return {
        tab: "User",
        filter: "",

        init() {
            this.tab =
                this.$el.querySelector("#accounts")?.dataset.appStartTab ??
                this.tab
        },

        isTab(accountType) {
            return this.tab === accountType
        },

        showTab(accountType) {
            this.tab = accountType
        },

        shows(cardEl) {
            return passesFilter(cardEl.dataset.appFilterText, this.filter)
        },
    }
}
