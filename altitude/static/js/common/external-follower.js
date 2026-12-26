const SOON_MS = 5_000
const EXPECTED_FOR_MS = 120_000
const LATER_MS = 60_000

export function createExternalFollower({ read, now = Date.now }) {
    let timer = null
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

        retry() {
            if (isFollowing) {
                readAfter(LATER_MS)
            }
        },

        stop,
    }
}
