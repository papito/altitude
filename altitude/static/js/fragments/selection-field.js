import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"

/**
 * Fills a batch dialog's hidden `assetIds` field from the Selection on its first render, and answers what the dialog is of, for
 * its success detail: the `assetIds` the field holds, or with no such field, over a whole search, that `search`, the one whose
 * results are on show. The page goes by it once the op is done, since its answer can come after the dialog is closed and other
 * results have landed. A validation re-render keeps the submitted value: a dialog whose Selection or results change closes
 * (`assets/batch-op.js`), so neither has.
 */
export function fillSelectionField(fragmentEl) {
    const assetIdsEl = fragmentEl.querySelector('input[name="assetIds"]')
    if (!assetIdsEl) {
        return {
            search: Alpine.store(Const.state.searchParams).countedParams(),
        }
    }

    if (!assetIdsEl.value) {
        assetIdsEl.value = Alpine.store(Const.state.selectedAssets)
            .toArray()
            .join(",")
    }

    return { assetIds: assetIdsEl.value.split(",") }
}
