import { askInDialog, STAY } from "../common/choice-dialog.js"
import { Const } from "../constants.js"

export const LeaveChoice = Object.freeze({
    save: "save",
    discard: "discard",
    stay: STAY,
})

export async function askToLeave({ message }) {
    const el = document.getElementById("detailLeaveDialog")
    if (!el) {
        return LeaveChoice.save
    }
    if (!el.open) {
        el.querySelector(
            `[${Const.attributes.detailLeaveMessage}]`,
        ).textContent = message
    }
    return askInDialog(el, { destructive: LeaveChoice.discard })
}
