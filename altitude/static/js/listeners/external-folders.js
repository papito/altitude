import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import {
    expectExternalChanges,
    externalFolderIds,
    refreshFolderCounts,
} from "../common/folder-tree.js"
import { showSuccessSnackBar, showWarningSnackBar } from "../common/snackbar.js"
import {
    isSearchOut,
    runSearch,
    searchAgain,
} from "../search-results/search.js"
import { NONE } from "../search-results/todo-refresh.js"

export function registerExternalFolderListeners(app) {
    document.body.addEventListener(
        Const.events.externalFoldersChanged,
        async ({ detail }) => {
            const { message, assetsLeft, assetsCame, kept } = detail
            if (message) {
                const show = kept ? showWarningSnackBar : showSuccessSnackBar
                show(message)
            }

            const listed = externalFolderIds()
            expectExternalChanges()
            await refreshFolderCounts(app.context.getRepoId())
            const wasViewed = leaveFoldersGoneSince(listed)
            const selection = Alpine.store(Const.state.selectedAssets)
            const isToStay = !assetsLeft && !wasViewed && !selection.isEmpty
            // Re-running the search would clear the Selection even though a restore leaves its assets in place.
            if (assetsCame && isToStay && !isSearchOut()) {
                app.assetActions.refreshCounts()
            } else if (assetsLeft || assetsCame || wasViewed) {
                selection.reset()
                if (wasViewed) {
                    runSearch()
                } else {
                    searchAgain()
                }
                app.assetActions.refreshCounts({ assetIds: NONE })
            }
        },
    )
}

// Drop removed folders from the search before reissuing it so its other filters still apply.
function leaveFoldersGoneSince(listed) {
    const searchParams = Alpine.store(Const.state.searchParams)
    const gone = [...listed].filter(
        (id) =>
            !externalFolderIds().has(id) && searchParams.names("folderId", id),
    )
    gone.forEach((id) => searchParams.replaceId("folderId", id, null))

    return gone.length > 0
}
