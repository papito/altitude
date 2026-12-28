import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"

export function dialogSubject(fragmentEl) {
    const search = Alpine.store(Const.state.searchParams).shownParams()
    const assetIdsEl = fragmentEl.querySelector('input[name="assetIds"]')
    if (!assetIdsEl) {
        return { search }
    }

    const selectedAssets = Alpine.store(Const.state.selectedAssets)
    const assetIds = selectedAssets.toArray()
    assetIdsEl.value ||= assetIds.join(",")

    return selectedAssets.mayIncludeUnseen ? { assetIds, search } : { assetIds }
}
