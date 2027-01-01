import { Alpine } from "../lib/alpine.esm.min.js"
import { FIELDS } from "../assets/after-change.js"
import {
    requestPickedAssetsDialog,
    requestPickedBatchOpDialog,
    startBatchOp,
} from "../assets/batch-op.js"
import { Const } from "../constants.js"
import { announcePolitely, showWarningSnackBar } from "../common/snackbar.js"
import { isExternalAsset } from "../search-results/cells.js"
import { selectStrong } from "../search-results/select-strong.js"
import { visibleAssetIds } from "../search-results/visible-thumbnails.js"

const CHANGES_DATES = [Const.batchOps.shiftDate, Const.batchOps.setDate]

export function registerAssetListeners(app) {
    const selectedAssets = () => Alpine.store(Const.state.selectedAssets)

    document.body.addEventListener(Const.events.selectAllRequested, (event) => {
        if (document.getElementById("selectStrong")) {
            event.preventDefault()
            if (!event.detail.repeat) {
                showWarningSnackBar("Cannot select all on a Describe search")
            }
            return
        }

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

    document.body.addEventListener(
        Const.events.selectStrongRequested,
        selectStrong,
    )

    document.body.addEventListener(Const.events.selectVisibleRequested, () => {
        const assetIds = visibleAssetIds()

        if (assetIds.length > 0) {
            assetIds.forEach((id) => selectedAssets().select(id))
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

    for (const [event, op] of [
        [Const.events.batchAssetsPurged, Const.batchOps.purge],
        [Const.events.batchAssetsRestored, Const.batchOps.restore],
        [Const.events.batchShiftDateRequested, Const.batchOps.shiftDate],
        [Const.events.batchSetDateRequested, Const.batchOps.setDate],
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

    document.body.addEventListener(Const.events.batchStackRequested, () => {
        app.assetActions.stackAssets({ assetIds: selectedAssets().toArray() })
    })

    document.body.addEventListener(Const.events.batchUnstackRequested, () => {
        app.assetActions.unstackAssets({
            assetIds: selectedAssets().toArray(),
        })
    })

    document.body.addEventListener(Const.events.batchOpDone, (event) => {
        app.assetActions.reportBatchOp(event.detail)
        followUp(event.detail)
    })

    document.body.addEventListener(
        Const.events.assetsMovedToFolder,
        (event) => {
            const { newFolder, ...moved } = event.detail
            const parentId = moved.folderPath.at(-1)

            if (newFolder) {
                moved.folderPath = [...moved.folderPath, newFolder.id]
            }

            if (moved.search) {
                const detail = {
                    ...moved,
                    op: Const.batchOps.move,
                    targetId: moved.folderPath.at(-1),
                }
                app.assetActions.reportBatchOp(detail)
                followUp(detail)
            } else {
                app.assetActions.assetsMoved({
                    ...moved,
                    assetIds: moved.assetIds.filter(
                        (assetId) => !isExternalAsset(assetId),
                    ),
                })
            }

            if (newFolder) {
                app.dispatch(Const.events.folderAdded, {
                    parentId,
                    adoptedNames: newFolder.adoptedNames,
                })
            }
        },
    )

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
            stayed: CHANGES_DATES.includes(op) ? assetIds?.length : duplicates,
        })
    }

    document.body.addEventListener(Const.events.trashPurged, () => {
        app.afterResultsReplaced()
    })
}
