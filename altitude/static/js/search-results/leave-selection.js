import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"

export function leaveSelection(leave, stay = () => {}) {
    if (Alpine.store(Const.state.selectedAssets)?.isEmpty ?? true) {
        leave()
        return
    }

    document.body.dispatchEvent(
        new CustomEvent(Const.events.leaveSelectionRequested, {
            detail: { leave, stay },
        }),
    )
}
