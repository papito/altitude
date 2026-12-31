import { Const } from "../constants.js"
import { isStrayPress } from "./stray-press.js"

export const STAY = "stay"

let asking = null

document.addEventListener("click", (event) => {
    const choice = event.target
        ?.closest?.(`[${Const.attributes.dialogChoice}]`)
        ?.getAttribute(Const.attributes.dialogChoice)
    const isStray =
        choice === asking?.destructive && isStrayPress(event, asking?.openedAt)
    if (choice && !isStray) {
        finish(choice)
    }
})

document.addEventListener(
    "cancel",
    (event) => {
        if (asking && event.target === asking.el) {
            event.preventDefault()
            finish(STAY)
        }
    },
    // `cancel` does not bubble, so only capturing brings it here
    true,
)

function finish(choice) {
    const { el, resolve } = asking ?? {}
    asking = null
    if (el?.open) {
        el.close()
    }
    resolve?.(choice)
}

export function askInDialog(el, { destructive = null } = {}) {
    if (asking?.el === el && el.open) {
        return asking.answer
    }
    finish(STAY)
    const { promise: answer, resolve } = Promise.withResolvers()
    el.showModal()
    asking = { el, destructive, answer, resolve, openedAt: performance.now() }
    return answer
}

export function isChoiceDialogOpen() {
    return Boolean(asking?.el.isConnected && asking.el.open)
}

export function closeChoiceDialog() {
    if (!isChoiceDialogOpen()) {
        return false
    }
    finish(STAY)
    return true
}
