import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"

/**
 * What a Batch op's dialog is of, for its success detail: the picked `assetIds`, where its form has the hidden field for them,
 * filled here from the Selection on the form's first render; or with no such field, over a whole search, that `search`, the one
 * whose results are on show. The page goes by it once the op is done, since its answer can come after the dialog is closed and
 * other results have landed. A dialog whose Selection or results change closes (`assets/batch-op.js`), so what is picked now is
 * what it was asked for. A field that holds IDs keeps them: a validation re-render writes the submitted ones, and the dialog of
 * a purge or a restore the ones it takes, without those that have left the Trash. Those are picked all the same, and the page
 * drops them with the others.
 */
export function dialogSubject(fragmentEl) {
    const assetIdsEl = fragmentEl.querySelector('input[name="assetIds"]')
    if (!assetIdsEl) {
        return {
            search: Alpine.store(Const.state.searchParams).shownParams(),
        }
    }

    const assetIds = Alpine.store(Const.state.selectedAssets).toArray()
    assetIdsEl.value ||= assetIds.join(",")

    return { assetIds }
}
