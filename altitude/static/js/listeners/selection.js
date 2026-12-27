import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { closeOpenContextMenu } from "../alpine/components/context-menu.js"
import { closeModal, getModalOpenId, onModalClosed } from "../common/modal.js"
import { isStrayPress } from "../common/stray-press.js"
import { openTemplateDialog } from "../fragments/dialog-openers.js"
import { closeOpenSearchPanel } from "../search-results/search-panel.js"

export function registerSelectionListeners(app) {
    const selectedAssets = () => Alpine.store(Const.state.selectedAssets)

    document.body.addEventListener(
        Const.events.leaveSelectionRequested,
        (event) => {
            const { leave, stay } = event.detail

            closeOpenContextMenu({
                reason: "dialog opening",
                returnFocus: true,
            })
            closeOpenSearchPanel()
            openTemplateDialog({
                templateEl: document.getElementById("leaveSelectionDialog"),
                hydrate: (el) => app.hydrateFragments(el),
            })

            const shownAt = performance.now()
            let isLeaving = false

            document
                .querySelector(
                    `#modalContent [${Const.attributes.leaveSelection}]`,
                )
                .addEventListener("click", (clickEvent) => {
                    if (!isStrayPress(clickEvent, shownAt)) {
                        isLeaving = true
                        closeModal()
                    }
                })

            onModalClosed(getModalOpenId(), () => {
                if (isLeaving) {
                    selectedAssets().reset()
                    leave()
                } else {
                    stay()
                }
            })
        },
    )

    window.addEventListener("beforeunload", (event) => {
        if (!selectedAssets().isEmpty) {
            event.preventDefault()
            event.returnValue = ""
        }
    })
}
