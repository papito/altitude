import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"

/**
 * Fills a batch dialog's hidden `assetIds` field from the selection on its first render. A validation re-render keeps
 * the submitted value: the modal traps focus, so the selection cannot have changed meanwhile. The form of an add over a
 * whole search has no such field, its assets being what its hidden search fields match, so it is left as it is.
 */
export function fillSelectionField(fragmentEl) {
    const assetIdsEl = fragmentEl.querySelector('input[name="assetIds"]')
    if (assetIdsEl && !assetIdsEl.value) {
        assetIdsEl.value = Alpine.store(Const.state.selectedAssets)
            .toArray()
            .join(",")
    }
}
