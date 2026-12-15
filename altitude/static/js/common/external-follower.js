/**
 * Reads the folder tree again while it has an External folder, so that what its scans find, and what becomes of its directory,
 * shows with nobody reloading the page. The server tells a page nothing of it: the status feed is the Import page's, and of
 * Imports alone. It reads no DOM but whether the page is on show, so the tests run it under Node.
 */

// While one scans, and for a while after a change: a person is watching
const SOON_MS = 5_000
// The scans that follow an action, the last a minute and a half after the one before it, are over by then
// (`ExternalFolderService.LookAgain`)
const EXPECTED_FOR_MS = 120_000
const LATER_MS = 60_000

/** `read` asks for the tree; its answer comes back through `follow`, and a failure through `retry` or `stop` */
export function createExternalFollower({ read, now = Date.now }) {
    let timer = null
    // A read that came due while the page was hidden
    let isDue = false
    let expectedUntil = 0
    // Whether the tree last read had an External folder, and nobody said to stop since
    let isFollowing = false

    const readAfter = (delay) => {
        clearTimeout(timer)
        timer = setTimeout(() => {
            timer = null
            if (document.hidden) {
                isDue = true
            } else {
                read()
            }
        }, delay)
    }

    // Nothing is asked for a page that nobody sees. On show again, it catches up at once
    document.addEventListener("visibilitychange", () => {
        if (isDue && !document.hidden) {
            isDue = false
            read()
        }
    })

    const isExpecting = () => now() < expectedUntil

    const stop = () => {
        isFollowing = false
        clearTimeout(timer)
        timer = null
    }

    return {
        /** The tree as it was just read, by whichever request; `hasChanged` says that more than its counts did */
        follow(tree, { hasChanged = false } = {}) {
            const statuses = tree.children
                .map((folder) => folder.externalFolderStatus)
                .filter(Boolean)
            isDue = false

            if (statuses.length === 0) {
                stop()
                return
            }
            isFollowing = true
            if (hasChanged) {
                expectedUntil = Math.max(expectedUntil, now() + SOON_MS * 2)
            }
            readAfter(
                statuses.includes("scanning") || isExpecting()
                    ? SOON_MS
                    : LATER_MS,
            )
        },

        /** Something was done that the rows are about to show */
        expectChanges() {
            expectedUntil = now() + EXPECTED_FOR_MS
        },

        /** A read failed, or was put off, whose answer would have set the next: there is one later, while a tree is followed */
        retry() {
            if (isFollowing) {
                readAfter(LATER_MS)
            }
        },

        /** Nothing more is read until somebody's doing has the tree read again */
        stop,
    }
}
