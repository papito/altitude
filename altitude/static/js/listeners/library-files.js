import { allowReloads, holdReloads } from "../common/failed-images.js"

let known = null

export function forgetFilesState() {
    known = null
    holdReloads()
}

export function followFilesState(state, { showMediaAgain }) {
    const noticeEl = document.querySelector("[data-app-files-notice]")
    if (state === known || !noticeEl) {
        return
    }
    known = state
    showNotice(noticeEl, state === "unreachable")
    if (state === "reachable") {
        allowReloads()
        showMediaAgain()
    } else {
        holdReloads({ isOutage: state === "unreachable" })
    }
}

function showNotice(noticeEl, isShown) {
    if (noticeEl.hidden === !isShown) {
        return
    }
    noticeEl.hidden = !isShown

    const reasonEl = noticeEl.querySelector("[data-app-unreachable-reason]")
    if (isShown && reasonEl) {
        reasonEl.replaceChildren()
        htmx.trigger(reasonEl, "reasonAsked")
    }
}
