import { reloadAlbumList } from "../common/album-list.js"
import { reloadFolderTree } from "../common/folder-tree.js"
import { reloadLocationList } from "../common/location-list.js"

/** The explorer tabs' list hosts arrive empty and are rendered client-side from the JSON endpoints */
export function hydrateFolderTreeFragment({ context }) {
    followTriagedVals(context)
    reloadFolderTree(context.getRepoId())
}

export function hydrateAlbumListFragment({ context }) {
    reloadAlbumList(context.getRepoId())
}

export function hydrateLocationListFragment({ context }) {
    followTriagedVals(context)
    reloadLocationList(context.getRepoId())
}

let followsTriagedVals = false

/**
 * The folder tree and the Location list hold the triaged rows where triaged assets are in scope, so
 * both are rendered again when that changes, as the People tab is. Watched from the first of the two
 * shown, once the page has seeded its search, and only the one shown fetches: the other is fetched
 * when its tab opens.
 */
function followTriagedVals(context) {
    if (followsTriagedVals) {
        return
    }
    followsTriagedVals = true

    context.onTriagedValsChange(() => {
        reloadFolderTree(context.getRepoId())
        reloadLocationList(context.getRepoId())
    })
}
