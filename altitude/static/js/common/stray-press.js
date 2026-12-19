/** A dialog button can land under the second click of the double click that opened it. */
import { isTextEditingTarget } from "./text-editing.js"

// Allow time to read a newly opened dialog before a click can confirm it.
const READING_MS = 500

// A form submit does not expose the click that caused it.
let lastClick = null
document.addEventListener("click", (event) => (lastClick = event), true)

/**
 * `shownAt` is a performance.now() timestamp. Return in a text field can submit immediately because
 * the user is already interacting with the dialog.
 */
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
