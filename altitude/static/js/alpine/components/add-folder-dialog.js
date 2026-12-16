import { Alpine } from "../../lib/alpine.esm.min.js"
import { Const } from "../../constants.js"

/**
 * The Add folder dialog's form: whether the link under its field has brought the additional fields, which the
 * title and the main action's label follow. A form the server answers with them has them already, and no link,
 * so it passes `hasAdditional` in.
 */
export function addFolderDialog(hasAdditional = false) {
    return {
        hasAdditional,

        /** Puts the additional fields in place of the link, and the focus in the first empty field */
        async bringAdditional(dialogTitle) {
            this.hasAdditional = true
            Alpine.store(Const.state.modal).title = dialogTitle
            await this.$nextTick()
            this.$root.querySelector("input:placeholder-shown").focus()
        },
    }
}
