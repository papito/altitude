import { Alpine } from "../../lib/alpine.esm.min.js"
import { Const } from "../../constants.js"

/**
 * The button that moves assets out of Triage (`#sortOutOfTriage`, last in Triage's row): what it
 * offers to move, whether it offers anything, and its click. With a selection it offers the
 * selection. With none it offers everything the results count, unless they count nothing or the
 * search has a description: a likeness ranking is never moved as a whole, so a Describe search's
 * results leave by selection alone.
 */
export function sortOutOfTriage() {
    return {
        get selectedCount() {
            return Alpine.store(Const.state.selectedAssets).size
        },

        get isOffered() {
            if (this.selectedCount > 0) {
                return true
            }

            const { describe } = Alpine.store(
                Const.state.searchParams,
            ).countedParams()

            return Alpine.store(Const.state.resultsTotal).count > 0 && !describe
        },

        /** The whole results' wording is the confirmation dialog's (`htmx/batch_confirm_dialog`), a capped total with its "+" */
        get label() {
            if (this.selectedCount > 0) {
                return `Move ${this.selectedCount} selected out of Triage`
            }

            const total = Alpine.store(Const.state.resultsTotal)

            return total.count === 1 && !total.isCapped
                ? "Move 1 out of Triage"
                : `Move all ${total.label} out of Triage`
        },

        /**
         * Announces a click for `js/listeners/triage.js`, which does nothing while a selection's
         * sort is out. The later clicks of a double click are dropped here, since the sort can
         * answer between them: the first has then moved the selection, so they would land on a
         * button that by then offers the whole results, and ask for their confirmation. A key press
         * on the button counts no clicks and goes through.
         */
        request(event) {
            if (event.detail > 1) {
                return
            }

            this.$dispatch(Const.events.sortOutOfTriageRequested)
        },

        /**
         * A held key presses the button once: each repeat of its key down is cancelled, so a held
         * Enter clicks nothing more, for the same reason as a double click's later clicks are
         * dropped. Every key press counts no clicks, so `request` cannot tell a repeat by itself.
         */
        dropRepeat(event) {
            if (event.repeat) {
                event.preventDefault()
            }
        },
    }
}
