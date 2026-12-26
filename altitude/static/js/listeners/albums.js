import { Alpine } from "../lib/alpine.esm.min.js"
import { requestPickedAssetsDialog, startBatchOp } from "../assets/batch-op.js"
import { Const } from "../constants.js"
import { reloadAlbumList } from "../common/album-list.js"
import { showSuccessSnackBar } from "../common/snackbar.js"
import { runSearch } from "../search-results/search.js"

export function registerAlbumListeners(app) {
    document.body.addEventListener(Const.events.albumAdded, async () => {
        await reloadAlbumList(app.context.getRepoId())
    })

    document.body.addEventListener(Const.events.albumRenamed, async () => {
        await reloadAlbumList(app.context.getRepoId())
    })

    document.body.addEventListener(Const.events.albumDeleted, async (event) => {
        const id = event.detail.id
        const name =
            document.getElementById(`albumName-${id}`)?.textContent ?? id

        await reloadAlbumList(app.context.getRepoId())
        showSuccessSnackBar(
            `Album "${name}" deleted`,
            app.undoAction(event.detail.undo),
        )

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

    document.body.addEventListener(Const.events.assetsAddedToAlbum, (event) => {
        app.assetActions.assetsAddedToAlbum(event.detail)

        if (event.detail.created) {
            reloadAlbumList(app.context.getRepoId())
        }
    })
}
