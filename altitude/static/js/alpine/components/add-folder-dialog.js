import { Alpine } from "../../lib/alpine.esm.min.js"
import { Const } from "../../constants.js"

export function addFolderDialog(hasAdditional = false) {
    return {
        hasAdditional,

        async bringAdditional(dialogTitle) {
            this.hasAdditional = true
            Alpine.store(Const.state.modal).title = dialogTitle
            await this.$nextTick()
            this.$root.querySelector("input:placeholder-shown").focus()
        },
    }
}
