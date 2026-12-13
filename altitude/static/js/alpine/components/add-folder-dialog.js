import { Alpine } from "../../lib/alpine.esm.min.js"
import { Const } from "../../constants.js"
import { dropRepeat } from "../../common/held-key.js"

/**
 * The Add folder dialog's form: whether the link under its field has brought the additional fields. A form
 * the server answers with them has them already, and no link.
 *
 * The link's press must not submit the form it changes. The Add folders button can land under the pointer,
 * where the dialog grows upward, and the field that takes the focus submits on Return: so a double click's
 * later clicks are dropped on the button, and a held Enter's repeats on the whole form.
 */
export function addFolderDialog() {
    return {
        hasAdditional: false,

        /** Puts the additional fields and their button in place of the link, and the focus in the first empty field */
        async bringAdditional(dialogTitle) {
            this.hasAdditional = true
            Alpine.store(Const.state.modal).title = dialogTitle
            await this.$nextTick()
            this.$root.querySelector("input:placeholder-shown").focus()
        },

        /** For the button's `click`, and for its `mousedown`, which would take the focus from the field */
        dropLaterClick(event) {
            if (event.detail > 1) {
                event.preventDefault()
            }
        },

        dropRepeat,
    }
}
