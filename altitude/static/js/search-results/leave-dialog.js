/**
 * Asset detail's warning of what is not saved, in the words of the panel that asks. It is a native modal `<dialog>` inside
 * the fragment, so it stacks over Asset detail rather than replacing it as another dialog host would, and the browser keeps
 * focus in it. Save takes the initial focus as the safe answer; Escape is Keep editing. A press that was not made for it, as the second
 * click of the double click that asked to leave, discards nothing (`common/stray-press.js`).
 */
import { isStrayPress } from "../common/stray-press.js"
import { Const } from "../constants.js"

const DIALOG_ID = "detailLeaveDialog"

export const LeaveChoice = Object.freeze({
    save: "save",
    discard: "discard",
    stay: "stay",
})

// The open warning's answer, and its promise, which a second ask while it is open shares
let resolveOpen = null
let openAnswer = null
let openedAt = 0
let bound = false

function dialogEl() {
    return document.getElementById(DIALOG_ID)
}

/** Binds the warning's buttons and its `cancel` once per page: the dialog comes with each Asset detail fragment */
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
    // `cancel` does not bubble: it is caught on its way down
    document.addEventListener(
        "cancel",
        (event) => {
            if (event.target?.id === DIALOG_ID) {
                event.preventDefault()
                finish(LeaveChoice.stay)
            }
        },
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

/**
 * Asks what to do with what is not saved, saying `message`; resolves to a `LeaveChoice`. Without the dialog, which only an
 * account that can change something has, it is saved.
 */
export function askToLeave({ message }) {
    bind()
    const el = dialogEl()
    if (!el) {
        return Promise.resolve(LeaveChoice.save)
    }
    if (openAnswer && el.open) {
        return openAnswer
    }
    // An ask whose dialog left with its fragment is over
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

/** Closes the open warning as Keep editing; answers whether it was open */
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
