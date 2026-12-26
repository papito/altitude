import { partialMatchKey } from "../../common/name-key.js"

/** A text as the search compares it: a statement's line breaks and indentation count as one space */
const searchKey = (text) => partialMatchKey(text.replace(/\s+/g, " "))

/** The SQL Debug page's search box, kept outside the cards so that a reload of the cards keeps it */
export function sqlDebugPage() {
    return {
        filter: "",
        isNoneShown: false,

        /** Shows the cards whose text holds what is typed */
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
