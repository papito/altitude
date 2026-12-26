/**
 * What is asked before Asset detail closes or steps to another asset: each of its panels where something is not saved, one
 * after the other. A panel has `hasUnsaved()`, and `beforeLeave()`, which resolves true to go on.
 */
import {
    closeModal,
    getActiveModalHost,
    ModalHost,
    setCloseGuard,
} from "../common/modal.js"

export function createDetailLeave({ panels }) {
    // Whether a close was approved, so its guard lets it through
    let closeApproved = false

    function start() {
        setCloseGuard(ModalHost.assetDetail, guardClose)
    }

    async function beforeLeave() {
        for (const panel of panels) {
            if (!(await panel.beforeLeave())) {
                return false
            }
        }
        return true
    }

    /**
     * Asset detail's close guard (`modal.js`): with something not saved the close is held for the warning's answer, and the
     * guard answers a promise of whether Asset detail closed after all
     */
    function guardClose() {
        if (closeApproved || !panels.some((panel) => panel.hasUnsaved())) {
            closeApproved = false
            return true
        }
        return beforeLeave().then((ok) => {
            if (ok && getActiveModalHost() === ModalHost.assetDetail) {
                closeApproved = true
                closeModal()
            }
            return ok
        })
    }

    return { start, beforeLeave }
}
