import { Alpine } from "../lib/alpine.esm.min.js"
import { unselectAdded } from "../assets/asset-actions.js"
import { requestPickedAssetsDialog, startBatchOp } from "../assets/batch-op.js"
import { Const } from "../constants.js"
import {
    focusAddAlbumControlIfFocusLost,
    reloadAlbumList,
} from "../common/album-list.js"
import { showSuccessSnackBar } from "../common/snackbar.js"
import { runSearch } from "../search-results/search.js"

/** A single-asset drop escalates to a batch when that asset is in the Selection */
export function registerAlbumListeners(app) {
    const selectedAssets = () => Alpine.store(Const.state.selectedAssets)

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

        if (selectedAssets().contains(assetId)) {
            app.dispatch(Const.events.batchAssetsAddedToAlbum, { albumId })
            return
        }

        app.assetActions.addAssetsToAlbum({ albumId, assetIds: [assetId] })
    })

    document.body.addEventListener(
        Const.events.batchAssetsAddedToAlbum,
        (event) => {
            const { albumId } = event.detail

            startBatchOp({
                op: Const.batchOps.addToAlbum,
                targetId: albumId,
                onPicked: (assetIds) =>
                    app.assetActions.addAssetsToAlbum({ albumId, assetIds }),
            })
        },
    )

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
    // (`created`) needs its row, so the list is reloaded; otherwise only the counts change
    document.body.addEventListener(Const.events.assetsAddedToAlbum, (event) => {
        app.assetActions.reportAddedToAlbum(event.detail)
        unselectAdded(event.detail)

        if (event.detail.created) {
            reloadAlbumList(app.context.getRepoId())
        } else {
            app.reloadAlbumCounts()
        }
    })
}
