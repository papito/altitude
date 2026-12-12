import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"

/**
 * Fills a batch dialog's hidden `assetIds` field from the Selection on its first render, and answers what the dialog is of, for
 * its success detail: the picked `assetIds`, or with no such field, over a whole search, that `search`, the one whose results are
 * on show. The page goes by it once the op is done, since its answer can come after the dialog is closed and other results have
 * landed. A dialog whose Selection or results change closes (`assets/batch-op.js`), so what is picked now is what it was asked
 * for. A field that holds IDs keeps them: a validation re-render writes the submitted ones, and a purge's dialog the ones it
 * takes, without those that have left the Trash. Those are picked all the same, and the page drops them with the others.
 */
export function fillSelectionField(fragmentEl) {
    const assetIdsEl = fragmentEl.querySelector('input[name="assetIds"]')
    if (!assetIdsEl) {
        return {
            search: Alpine.store(Const.state.searchParams).countedParams(),
        }
    }

    const assetIds = Alpine.store(Const.state.selectedAssets).toArray()
    assetIdsEl.value ||= assetIds.join(",")

    return { assetIds }
}
