import { partialMatchKey } from "../../common/name-key.js"

const searchKey = (text) => partialMatchKey(text.replace(/\s+/g, " "))

export function sqlDebugPage() {
    return {
        filter: "",
        isNoneShown: false,

        narrow(listEl) {
            const key = searchKey(this.filter)
            const cards = [...listEl.querySelectorAll("[data-app-query-card]")]
            cards.forEach((card) => {
                card.hidden = !searchKey(card.textContent).includes(key)
            })
            this.isNoneShown = cards.every((card) => card.hidden)
        },
    }
}
