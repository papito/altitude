import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { refreshAlbumCounts } from "../common/album-list.js"
import { refreshFolderCounts } from "../common/folder-tree.js"
import { refreshLocationCounts } from "../common/location-list.js"
import {
    getRequestPath,
    getResponseHeader,
    getResponseText,
} from "../common/htmx-events.js"
import { showWarningSnackBar } from "../common/snackbar.js"
import { runSearch } from "./search.js"

/** By search parameter, what reads its list in the explorer again */
const REFRESHES = {
    folderId: refreshFolderCounts,
    albumId: refreshAlbumCounts,
    locationId: refreshLocationCounts,
}

/**
 * Handles a search that named a folder, an album or a Location no longer in the Library: another tab or account, the daily sweep
 * or an Undo deleted it while this page listed it, or an old link named it. The server's 404 names the parameter
 * (`App-Not-Found`, `SearchResultsController`) and says why. The page shows that, searches on without it, keeping its other
 * filters, and reads the explorer's list again. If a newer search has dropped it already, nothing is said.
 *
 * Answers whether the failed request `event` was such a search, which is then not reported as a failure.
 */
export function searchWithoutWhatIsGone(event) {
    const param = getResponseHeader(event, Const.http.notFoundHeader)
    if (!param) {
        return false
    }

    const searchParams = Alpine.store(Const.state.searchParams)
    const goneId = new URL(
        getRequestPath(event),
        "http://page",
    ).searchParams.get(param)
    if (goneId && searchParams.names(param, goneId)) {
        showWarningSnackBar(getResponseText(event))
        searchParams.replaceId(param, goneId, null)
        runSearch()
        REFRESHES[param](window.ctx.getRepoId())
    }

    return true
}
