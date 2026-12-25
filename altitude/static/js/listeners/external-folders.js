import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import {
    expectExternalChanges,
    externalFolderIds,
    refreshFolderCounts,
} from "../common/folder-tree.js"
import {
    showInfoSnackBar,
    showSuccessSnackBar,
    showWarningSnackBar,
} from "../common/snackbar.js"
import { runSearch } from "../search-results/search.js"

export function registerExternalFolderListeners(app) {
    document.body.addEventListener(
        Const.events.externalFoldersChanged,
        async ({ detail }) => {
            const { message, assetsLeft, assetsCame, kept, pending } = detail
            if (message) {
                if (kept) {
                    showWarningSnackBar(message)
                } else if (pending) {
                    showInfoSnackBar(message)
                } else {
                    showSuccessSnackBar(message)
                }
            }

            const listed = externalFolderIds()
            expectExternalChanges()
            await refreshFolderCounts(app.context.getRepoId())
            if (leaveFoldersGoneSince(listed)) {
                app.afterResultsReplaced()
                // The search on show would put the folder back
                runSearch()
            } else if (assetsLeft || assetsCame) {
                app.afterChange({ left: assetsLeft, came: assetsCame })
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
