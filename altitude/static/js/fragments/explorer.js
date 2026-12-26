import { reloadAlbumList } from "../common/album-list.js"
import { reloadFieldList } from "../common/field-list.js"
import { reloadFolderTree } from "../common/folder-tree.js"
import { reloadLocationList } from "../common/location-list.js"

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

export function hydrateFieldListFragment({ context }) {
    followTriagedVals(context)
    reloadFieldList(context.getRepoId())
}

let followsTriagedVals = false

function followTriagedVals(context) {
    if (followsTriagedVals) {
        return
    }
    followsTriagedVals = true

    context.onTriagedValsChange(() => {
        reloadFolderTree(context.getRepoId())
        reloadLocationList(context.getRepoId())
        reloadFieldList(context.getRepoId())
    })
}
