import { Alpine } from "../../lib/alpine.esm.min.js"
import { Const } from "../../constants.js"
import { dropRepeat } from "../../common/held-key.js"

/**
 * The button that moves assets out of Triage (`#sortOutOfTriage`, first of the toolbar's Triage actions): what it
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

        get isOffered() {
            if (this.pickedCount > 0) {
                return true
            }

            const { describe } = Alpine.store(
                Const.state.searchParams,
            ).shownParams()
            const { count } = Alpine.store(Const.state.resultsTotal)
            const { isAllExcluded } = Alpine.store(Const.state.selectedAssets)

            return !describe && count > 0 && !isAllExcluded
        },

        /**
         * The whole results' wording is the confirmation dialog's (`htmx/batch_confirm_dialog`), but it
         * names the Exclusions, where the dialog's number is without them: "all 2 but 1", not "1"
         */
        get label() {
            if (this.pickedCount > 0) {
                const { shortLabel } = Alpine.store(Const.state.selectedAssets)
                return `Move ${shortLabel} selected out of Triage`
            }

            const { allLabel } = Alpine.store(Const.state.selectedAssets)

            return allLabel === "1"
                ? "Move 1 out of Triage"
                : `Move all ${allLabel} out of Triage`
        },

        /** How many it offers to move, with what the picked Stacks hide ("1 +4"), where a narrow pane leaves room for a number alone */
        get countLabel() {
            const selectedAssets = Alpine.store(Const.state.selectedAssets)

            return selectedAssets.isEmpty
                ? Alpine.store(Const.state.resultsTotal).label
                : selectedAssets.shortLabel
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

        // A held Enter clicks once, for the same reason as a double click's later clicks are dropped
        dropRepeat,
    }
}
