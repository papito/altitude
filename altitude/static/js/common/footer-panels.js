import { focusBack, isLastPressByPointer } from "./focus.js"

export const closeOpenBackgroundTasksPanel = panelCloser(
    "backgroundTasksPanel",
    "backgroundTasksLine",
)
export const closeOpenSnackbarList = panelCloser("snackbarList", "snackbarMore")

function panelCloser(panelId, openerId) {
    const panelEl = document.getElementById(panelId)
    let openedByPointer = false

    panelEl?.addEventListener("beforetoggle", (event) => {
        if (event.newState === "open") {
            openedByPointer = isLastPressByPointer()
        }
    })

    return () => {
        if (!panelEl?.matches(":popover-open")) {
            return false
        }

        panelEl.hidePopover()

        const openerEl = document.getElementById(openerId)
        // Safari does not focus a clicked button: the body has the focus there
        if ([openerEl, document.body].includes(document.activeElement)) {
            focusBack(openerEl, openedByPointer)
        }
        return true
    }
}
