import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"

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
