import { allowReloads, holdReloads } from "../common/failed-images.js"

// What the feed said last of the Library's files. Null until it has said anything over the connection that is open
let known = null

/** For a connection that was lost, or a new one. A state may have come and gone unheard, and images may have failed by it */
export function forgetFilesState() {
    known = null
    holdReloads()
}

/**
 * Follows the state of the Library's files, "not_checked", "reachable" or "unreachable" (**The progress feed**,
 * `docs/progress.md`): shows or hides the notice above the results, and once the files can be reached loads what an outage
 * kept from loading. Every message tells the state, so one that is known already does nothing. Nor does any for a Library on
 * This server, whose files are always "reachable" and whose page has no notice.
 */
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

/** The feed names no reason, so an Admin's notice asks for it as it shows */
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
