import { focusBack, isLastPressByPointer } from "./focus.js"

export const closeOpenBackgroundTasksPanel = panelCloser(
    "backgroundTasksPanel",
    "backgroundTasksLine",
)
export const closeOpenSnackbarList = panelCloser("snackbarList", "snackbarMore")

/** Returns a function that closes the panel, a `popover="auto"`, and returns whether it was open */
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

        // Safari leaves the focus on the body after a click on the opener. A focused
        // control elsewhere, as in a dialog, keeps the focus
        const openerEl = document.getElementById(openerId)
        if ([openerEl, document.body].includes(document.activeElement)) {
            focusBack(openerEl, openedByPointer)
        }
        return true
    }
}
