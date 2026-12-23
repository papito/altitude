import { Alpine } from "../lib/alpine.esm.min.js"
import { requestPickedAssetsDialog, startBatchOp } from "../assets/batch-op.js"
import { Const } from "../constants.js"
import {
    focusAddAlbumControlIfFocusLost,
    reloadAlbumList,
} from "../common/album-list.js"
import { showSuccessSnackBar } from "../common/snackbar.js"
import { runSearch } from "../search-results/search.js"

export function registerAlbumListeners(app) {
    document.body.addEventListener(Const.events.albumAdded, async () => {
        await reloadAlbumList(app.context.getRepoId())
        // The first album hides the empty-state button that opened the dialog
        focusAddAlbumControlIfFocusLost()
    })

    document.body.addEventListener(Const.events.albumRenamed, async () => {
        await reloadAlbumList(app.context.getRepoId())
    })

    document.body.addEventListener(Const.events.albumDeleted, async (event) => {
        // Capture the name before the list is rebuilt
        const id = event.detail.id
        const name =
            document.getElementById(`albumName-${id}`)?.textContent ?? id

        await reloadAlbumList(app.context.getRepoId())
        // Deleting the last album hides the top button the dialog returned focus to
        focusAddAlbumControlIfFocusLost()
        showSuccessSnackBar(`Album "${name}" deleted`)

        // The results shown were the deleted album's
        if (app.context.getCurrentAlbumId() === id) {
            runSearch({ params: { albumId: null } })
        }
    })

    document.body.addEventListener(Const.events.assetAddedToAlbum, (event) => {
        const { albumId, assetId } = event.detail

        startBatchOp({
            op: Const.batchOps.addToAlbum,
            targetId: albumId,
            droppedId: assetId,
            onPicked: (assetIds) =>
                app.assetActions.addAssetsToAlbum({ albumId, assetIds }),
        })
    })

    document.body.addEventListener(
        Const.events.batchAssetsRemovedFromAlbum,
        () => {
            startBatchOp({
                op: Const.batchOps.removeFromAlbum,
                onPicked: (assetIds) =>
                    app.assetActions.removeAssetsFromAlbum({
                        albumId: Alpine.store(
                            Const.state.searchParams,
                        ).shownAlbumId(),
                        assetIds,
                    }),
            })
        },
    )

    // The dialog of picked assets has its selection field filled when it is hydrated
    // (fragments/add-to-album.js)
    document.body.addEventListener(
        Const.events.batchAddToAlbumRequested,
        () => {
            startBatchOp({
                op: Const.batchOps.addToAlbum,
                onPicked: () =>
                    requestPickedAssetsDialog(
                        `/htmx/album/r/${app.context.getRepoId()}/dialogs/add-to-album`,
                    ),
            })
        },
    )

    // What the dialog added, picked assets or a whole search: `added` is the server's count. A new album
    // (`created`) needs its row: the list is reloaded after the follow-up, whose count read stands down for it
    document.body.addEventListener(Const.events.assetsAddedToAlbum, (event) => {
        app.assetActions.assetsAddedToAlbum(event.detail)

        if (event.detail.created) {
            reloadAlbumList(app.context.getRepoId())
        }
    })
}
