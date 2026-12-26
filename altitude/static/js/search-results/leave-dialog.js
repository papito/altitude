import { isStrayPress } from "../common/stray-press.js"
import { Const } from "../constants.js"

const DIALOG_ID = "detailLeaveDialog"

export const LeaveChoice = Object.freeze({
    save: "save",
    discard: "discard",
    stay: "stay",
})

let resolveOpen = null
let openAnswer = null
let openedAt = 0
let bound = false

function dialogEl() {
    return document.getElementById(DIALOG_ID)
}

function bind() {
    if (bound) {
        return
    }
    bound = true
    document.addEventListener("click", (event) => {
        const choice = event.target
            ?.closest?.(`[${Const.attributes.detailLeave}]`)
            ?.getAttribute(Const.attributes.detailLeave)
        const isStray =
            choice === LeaveChoice.discard && isStrayPress(event, openedAt)
        if (choice && !isStray) {
            finish(choice)
        }
    })
    document.addEventListener(
        "cancel",
        (event) => {
            if (event.target?.id === DIALOG_ID) {
                event.preventDefault()
                finish(LeaveChoice.stay)
            }
        },
        // `cancel` does not bubble, so only capturing brings it here
        true,
    )
}

function finish(choice) {
    const resolve = resolveOpen
    resolveOpen = null
    openAnswer = null
    const el = dialogEl()
    if (el?.open) {
        el.close()
    }
    resolve?.(choice)
}

export function askToLeave({ message }) {
    bind()
    const el = dialogEl()
    if (!el) {
        return Promise.resolve(LeaveChoice.save)
    }
    if (openAnswer && el.open) {
        return openAnswer
    }
    if (openAnswer) {
        finish(LeaveChoice.stay)
    }
    el.querySelector(`[${Const.attributes.detailLeaveMessage}]`).textContent =
        message
    openAnswer = new Promise((resolve) => (resolveOpen = resolve))
    el.showModal()
    openedAt = performance.now()
    return openAnswer
}

export function closeLeaveDialog() {
    if (!dialogEl()?.open) {
        return false
    }
    finish(LeaveChoice.stay)
    return true
}

export function isLeaveDialogOpen() {
    return Boolean(dialogEl()?.open)
}
