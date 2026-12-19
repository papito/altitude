/**
 * STRAY PRESSES
 *
 * A dialog opens where the control was that asked for it, so one of its own buttons can come to lie under a press that was made
 * for something else: the second click of a double click, or the next press of somebody who has not seen the dialog yet. Asked of
 * each operation that a dialog submits (`fragments/dialog-operations.js`) and of the Edit panel's warning, so that nothing is
 * deleted by a press nobody has read a word for.
 */
import { isTextEditingTarget } from "./text-editing.js"

// Nobody has read what a dialog asks, and pressed, sooner than this
const READING_MS = 500

// The last click of the page. A form's `submit` follows one on its button, and does not tell of it
let lastClick = null
document.addEventListener("click", (event) => (lastClick = event), true)

/**
 * Whether the press that `event` is of, a click or the `submit` of a form, was not made for the dialog that is on show since
 * `shownAt` (by `performance.now()`): a later click of a double click, or any press as early as that. Return in a field is
 * neither, as whoever has typed there has seen the dialog. Nor is an event of another kind, which is no press.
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

/** The last click, where it was on the button. Return in a field presses the button too, by a click of no count */
function clickOn(buttonEl) {
    return buttonEl?.contains(lastClick?.target) ? lastClick : null
}
