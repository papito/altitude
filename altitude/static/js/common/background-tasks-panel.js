import { focusBack, isLastPressByPointer } from "./focus.js"

const panelEl = document.getElementById("backgroundTasksPanel")
let openedByPointer = false

panelEl?.addEventListener("beforetoggle", (event) => {
    if (event.newState === "open") {
        openedByPointer = isLastPressByPointer()
    }
})

/** Returns whether the panel was open */
export function closeOpenBackgroundTasksPanel() {
    if (!panelEl?.matches(":popover-open")) {
        return false
    }

    panelEl.hidePopover()

    // Safari leaves the focus on the body after a click on the line. A control elsewhere, as in a dialog, keeps it
    const lineEl = document.getElementById("backgroundTasksLine")
    if ([lineEl, document.body].includes(document.activeElement)) {
        focusBack(lineEl, openedByPointer)
    }
    return true
}
