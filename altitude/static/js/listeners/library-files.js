import { reloadFailedImages } from "../common/failed-images.js"

// What the feed said last of the Library's files. Null until it has said anything over the connection that is open
let known = null

/** For a new connection. A state may have come and gone unheard, and its images may have failed meanwhile */
export function forgetFilesState() {
    known = null
}

/**
 * Follows the state of the Library's files, "not_checked", "reachable" or "unreachable" (**The progress feed**,
 * `docs/progress.md`): shows or hides the notice above the results, and once the files can be reached loads what did not
 * load before. Every message tells the state, so one that is known already does nothing.
 */
export function followFilesState(state, { showMediaAgain }) {
    if (state === known) {
        return
    }
    known = state
    showNotice(state === "unreachable")
    if (state === "reachable") {
        reloadFailedImages()
        showMediaAgain()
    }
}

/** A Library on This server has no notice. The feed names no reason, so an Admin's notice asks for it as it shows */
function showNotice(isShown) {
    const noticeEl = document.querySelector("[data-app-files-notice]")
    if (!noticeEl || noticeEl.hidden === !isShown) {
        return
    }
    noticeEl.hidden = !isShown

    const reasonEl = noticeEl.querySelector("[data-app-unreachable-reason]")
    if (isShown && reasonEl) {
        reasonEl.replaceChildren()
        htmx.trigger(reasonEl, "reasonAsked")
    }
}
