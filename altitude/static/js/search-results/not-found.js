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

/** What reads the explorer's list again of the rows that a search parameter names */
const REFRESHES = {
    folderId: refreshFolderCounts,
    albumId: refreshAlbumCounts,
    locationId: refreshLocationCounts,
}

/**
 * A search that named a folder, an album or a Location which is no longer in the Library: another tab or account deleted it for
 * good, the daily sweep did, or the Undo of the add that made it, while this page listed it, or a link or a reload named it. The
 * server answers a 404 that names the parameter (`App-Not-Found`, `SearchResultsController`) and says why. The page says so,
 * searches on without it, its other filters kept, and reads the explorer's list again, which has it no more. Where a newer search
 * has dropped it already, that one is what the page shows, and nothing is said.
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
