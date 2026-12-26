import {
    closeModal,
    getActiveModalHost,
    ModalHost,
    setCloseGuard,
} from "../common/modal.js"

export function createDetailLeave({ panels }) {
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
