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

const REFRESHES = {
    folderId: refreshFolderCounts,
    albumId: refreshAlbumCounts,
    locationId: refreshLocationCounts,
}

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
