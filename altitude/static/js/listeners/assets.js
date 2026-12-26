import { Alpine } from "../lib/alpine.esm.min.js"
import { FIELDS } from "../assets/after-change.js"
import {
    requestPickedAssetsDialog,
    requestPickedBatchOpDialog,
    startBatchOp,
} from "../assets/batch-op.js"
import { Const } from "../constants.js"
import { announcePolitely } from "../common/snackbar.js"
import { isExternalAsset } from "../search-results/cells.js"

export function registerAssetListeners(app) {
    const selectedAssets = () => Alpine.store(Const.state.selectedAssets)

    /**
     * Select all, by its button or its key. The page takes the request, and says so by cancelling the event, where the server
     * rendered the button (`includes/search_results`) and the results hold something. Once everything is selected it takes it and
     * does nothing, the button being hidden then, and it does nothing for the repeats of a held key: left to the browser, the
     * key would highlight the page's text. A screen reader is told what is selected: the bar that says it appears in silence, and
     * the button goes as it is pressed.
     */
    document.body.addEventListener(Const.events.selectAllRequested, (event) => {
        const { canSelectAll, isAll } = selectedAssets()

        if (!document.getElementById("selectAll") || !(canSelectAll || isAll)) {
            return
        }

        event.preventDefault()

        if (canSelectAll && !event.detail.repeat) {
            selectedAssets().selectAll()
            announcePolitely(selectedAssets().label)
        }
    })

    document.body.addEventListener(Const.events.assetMoved, (event) => {
        const { assetId, folderId } = event.detail

        startBatchOp({
            op: Const.batchOps.move,
            targetId: folderId,
            droppedId: assetId,
            onPicked: (assetIds) =>
                app.assetActions.moveAssets({ folderId, assetIds }),
        })
    })

    // The dialog of picked assets has its selection field filled when it is hydrated
    // (fragments/move-to-folder.js). It lists the Triaged folders where triaged assets are in scope, and a new folder
    // made in it is one where it was opened in Triage
    document.body.addEventListener(
        Const.events.batchMoveToFolderRequested,
        () => {
            startBatchOp({
                op: Const.batchOps.move,
                onPicked: () =>
                    requestPickedAssetsDialog(
                        `/htmx/folder/r/${app.context.getRepoId()}/dialogs/move-to-folder`,
                        {
                            ...app.context.viewVals(),
                            ...app.context.triagedVals(),
                        },
                    ),
            })
        },
    )

    const recycle = {
        op: Const.batchOps.recycle,
        onPicked: (assetIds) => app.assetActions.recycleAssets({ assetIds }),
    }

    document.body.addEventListener(Const.events.assetTrashed, (event) => {
        startBatchOp({ ...recycle, droppedId: event.detail.assetId })
    })

    document.body.addEventListener(Const.events.batchAssetsRecycled, () => {
        startBatchOp(recycle)
    })

    // These open a dialog on picked assets too
    for (const [event, op] of [
        [Const.events.batchAssetsPurged, Const.batchOps.purge],
        [Const.events.batchAssetsRestored, Const.batchOps.restore],
        [Const.events.batchShiftDateRequested, Const.batchOps.shiftDate],
        [Const.events.batchEditFieldsRequested, Const.batchOps.editFields],
        [Const.events.batchExportRequested, Const.batchOps.export],
    ]) {
        document.body.addEventListener(event, () => {
            startBatchOp({
                op,
                onPicked: () => requestPickedBatchOpDialog(op),
            })
        })
    }

    // A value is given at once, and a field whose values are typed asks for one in its dialog. That names the assets only for one
    // outside the Selection: it is asked for again where the Selection has changed by its answer
    document.body.addEventListener(Const.events.fieldValueDropped, (event) => {
        const { field, value, assetId } = event.detail
        const op = Const.batchOps.editFields
        const values = {
            fieldId: field.id,
            ...(value && { value: value.value }),
        }
        const isPicked = selectedAssets().contains(assetId)

        startBatchOp({
            op,
            values,
            droppedId: assetId,
            onPicked: (assetIds) =>
                value
                    ? app.assetActions.giveFieldValue({
                          field,
                          value,
                          assetIds,
                      })
                    : requestPickedBatchOpDialog(op, {
                          values,
                          ...(!isPicked && { assetIds }),
                      }),
        })
    })

    // Neither is offered after Select all, where there are no IDs to send
    document.body.addEventListener(Const.events.batchStackRequested, () => {
        app.assetActions.stackAssets({ assetIds: selectedAssets().toArray() })
    })

    document.body.addEventListener(Const.events.batchUnstackRequested, () => {
        app.assetActions.unstackAssets({
            assetIds: selectedAssets().toArray(),
        })
    })

    /**
     * A Batch op confirmed in the shared dialog (`htmx/batch_confirm_dialog`), a date shift or a change of fields, is done. The
     * dialogs a folder, an album or a Location is chosen in announce events of their own. The numbers reported are the server's,
     * which can differ from the one the dialog stated.
     */
    document.body.addEventListener(Const.events.batchOpDone, (event) => {
        app.assetActions.reportBatchOp(event.detail)
        followUp(event.detail)
    })

    /**
     * The move the Move to folder dialog confirmed is done. Picked assets are followed up as after a drop, and everything a search
     * matched as after any op on it, whose detail names the op and the folder. This one names no op, since the dialog is of no
     * other, and the folder by its path.
     *
     * The move left the External assets among those picked. The header it answers in says how many and cannot hold their IDs, which
     * may be thousands, so here their cells say which they are: those stay as they are, picked too. One with no cell in the grid is
     * not told from the rest, and is unpicked with them.
     *
     * The path of a folder the move added ends at its parent, as the dialog had no ID for it. The one the server answers is put
     * on it here, before anything reads it, so the path of any move ends in the folder the assets are in. The page announces that
     * folder as the explorer's Add folder does, and last: the count refresh that follows a move stands down for the reload of the
     * tree (`common/folder-tree.js`), which is then rendered once.
     */
    document.body.addEventListener(
        Const.events.assetsMovedToFolder,
        (event) => {
            const { newFolder, ...moved } = event.detail
            const parentId = moved.folderPath.at(-1)

            if (newFolder) {
                moved.folderPath = [...moved.folderPath, newFolder.id]
            }

            if (moved.assetIds) {
                app.assetActions.assetsMoved({
                    ...moved,
                    assetIds: moved.assetIds.filter(
                        (assetId) => !isExternalAsset(assetId),
                    ),
                })
            } else {
                const detail = {
                    ...moved,
                    op: Const.batchOps.move,
                    targetId: moved.folderPath.at(-1),
                }
                app.assetActions.reportBatchOp(detail)
                followUp(detail)
            }

            if (newFolder) {
                app.dispatch(Const.events.folderAdded, {
                    parentId,
                    adoptedNames: newFolder.adoptedNames,
                })
            }
        },
    )

    /**
     * What follows an op that a dialog confirmed, by what its detail says the op was of. The assets left the results it was
     * confirmed over: the picked ones (`assetIds`, a purge's, a restore's and a date shift's alone), including any that the
     * server left out because it had left the Trash already, or everything `search` matched. A restore says how many it left in
     * the Trash (`duplicates`) and not which, as the header it answers in cannot hold thousands of IDs. A shifted asset may
     * still match the search, at another place in the results, so after a date shift every picked one counts as `stayed`. The
     * folder to which a move took any of a search's assets (`targetId`) is kept as a Recent destination. A change of fields leaves
     * the assets in the results.
     */
    function followUp({ op, assetIds, search, targetId, taken, duplicates }) {
        if (op === Const.batchOps.editFields) {
            app.afterChange({ assetIds, search, only: FIELDS })
            return
        }

        if (op === Const.batchOps.move) {
            app.assetActions.recordDestination(targetId, taken)
        }

        app.afterChange({
            assetIds,
            search,
            left: true,
            stayed:
                op === Const.batchOps.shiftDate ? assetIds?.length : duplicates,
        })
    }

    // Empty Trash puts its message in place of the results, so nothing is left to be selected
    document.body.addEventListener(Const.events.trashPurged, () => {
        app.afterResultsReplaced()
    })
}
