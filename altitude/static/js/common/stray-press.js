import { isTextEditingTarget } from "./text-editing.js"

const READING_MS = 500

// A submit event does not say which click caused it.
let lastClick = null
document.addEventListener("click", (event) => (lastClick = event), true)

export function isStrayPress(event, shownAt) {
    const isSubmit = event?.type === "submit"
    if (!isSubmit && event?.type !== "click") {
        return false
    }
    const click = isSubmit ? clickOn(event.submitter) : event

    return (
        click?.detail > 1 ||
        (performance.now() - shownAt < READING_MS &&
            !(isSubmit && isTextEditingTarget(document.activeElement)))
    )
}

function clickOn(buttonEl) {
    return buttonEl?.contains(lastClick?.target) ? lastClick : null
}
