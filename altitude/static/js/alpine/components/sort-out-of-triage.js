import { Alpine } from "../../lib/alpine.esm.min.js"
import { Const } from "../../constants.js"
import { dropRepeat } from "../../common/held-key.js"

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

        get countLabel() {
            const selectedAssets = Alpine.store(Const.state.selectedAssets)

            return selectedAssets.isEmpty
                ? Alpine.store(Const.state.resultsTotal).label
                : selectedAssets.shortLabel
        },

        request(event) {
            if (event.detail > 1) {
                return
            }

            this.$dispatch(Const.events.sortOutOfTriageRequested)
        },

        dropRepeat,
    }
}
