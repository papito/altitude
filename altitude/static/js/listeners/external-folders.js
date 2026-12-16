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

/**
 * An External folder was added, changed, scanned, deleted or restored, or an Admin decided on its Removal hold. The tree is read at
 * once and often for a while, as the scan it started goes on. Where assets left the Library with it, or came back with it, which of
 * them is not known here, so the search on show runs again, with every count, as after a Batch op that the page cannot follow cell
 * by cell. New results clear the Selection, which assets that came back take nothing from: so where some are selected the grid
 * stays as it is then, and the next search shows those that came. With a search out the Selection goes as that one lands.
 */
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

/**
 * The search goes on without the folders that were `listed` and went with the change, keeping its other filters: for a folder that
 * is not there it would fail. Answers whether it named any
 */
function leaveFoldersGoneSince(listed) {
    const searchParams = Alpine.store(Const.state.searchParams)
    const gone = [...listed].filter(
        (id) =>
            !externalFolderIds().has(id) && searchParams.names("folderId", id),
    )
    gone.forEach((id) => searchParams.replaceId("folderId", id, null))

    return gone.length > 0
}
