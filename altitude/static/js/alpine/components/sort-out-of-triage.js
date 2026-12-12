import { Alpine } from "../../lib/alpine.esm.min.js"
import { Const } from "../../constants.js"

/**
 * The button that moves assets out of Triage (`#sortOutOfTriage`, first in Triage's row): what it
 * offers to move, whether it offers anything, and its click. With picked assets it offers those. With
 * nothing selected, and after Select all, it offers everything the results count but the Exclusions,
 * unless that is nothing or the search has a description: a likeness ranking is never moved as a whole,
 * so a Describe search's results leave as picked assets alone.
 */
export function sortOutOfTriage() {
    return {
        get pickedCount() {
            return Alpine.store(Const.state.selectedAssets).size
        },

        /** A capped total says that more match than it counts, so something is left whatever is excluded */
        get isOffered() {
            if (this.pickedCount > 0) {
                return true
            }

            const { describe } = Alpine.store(
                Const.state.searchParams,
            ).countedParams()
            const { count, isCapped } = Alpine.store(Const.state.resultsTotal)
            const { excludedCount } = Alpine.store(Const.state.selectedAssets)

            return !describe && (isCapped || count > excludedCount)
        },

        /**
         * The whole results' wording is the confirmation dialog's (`htmx/batch_confirm_dialog`), but it
         * names the Exclusions, where the dialog's number is without them: "all 2 but 1", not "1"
         */
        get label() {
            if (this.pickedCount > 0) {
                return `Move ${this.pickedCount} selected out of Triage`
            }

            const { allLabel } = Alpine.store(Const.state.selectedAssets)

            return allLabel === "1"
                ? "Move 1 out of Triage"
                : `Move all ${allLabel} out of Triage`
        },

        /**
         * Announces a click for `js/listeners/triage.js`, which does nothing while a sort of picked
         * assets is out. The later clicks of a double click are dropped here, since the sort can
         * answer between them: the first has then moved the picked assets, so they would land on a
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
