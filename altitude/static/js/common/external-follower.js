/** Polls the folder tree for scan changes. Only page visibility requires a DOM stand-in in Node tests. */

const SOON_MS = 5_000
// The scans that follow an action, the last a minute and a half after the one before it, are over by then
// (`ExternalFolderService.LookAgain`)
const EXPECTED_FOR_MS = 120_000
const LATER_MS = 60_000

/** `read` asks for the tree; its answer comes back through `follow`, and a failure through `retry` or `stop` */
export function createExternalFollower({ read, now = Date.now }) {
    let timer = null
    // A read deferred until the page is visible.
    let isDue = false
    let expectedUntil = 0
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

        expectChanges() {
            expectedUntil = now() + EXPECTED_FOR_MS
        },

        /** Schedule a later read when the request that would schedule it failed or was deferred. */
        retry() {
            if (isFollowing) {
                readAfter(LATER_MS)
            }
        },

        stop,
    }
}
