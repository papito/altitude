import { Alpine } from "../../lib/alpine.esm.min.js"
import { Const } from "../../constants.js"

/**
 * The Add folder dialog's form: whether the link under its field has brought the additional fields. A form
 * the server answers with them has them already, and no link.
 *
 * The Add folders button can land where the link was, as the dialog grows upward. A double click's later
 * click submits nothing there, as in every dialog (`common/stray-press.js`), and its press leaves the focus
 * in the field.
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

        /** For the button's `mousedown`, which would take the focus from the field */
        keepFieldFocus(event) {
            if (event.detail > 1) {
                event.preventDefault()
            }
        },
    }
}
