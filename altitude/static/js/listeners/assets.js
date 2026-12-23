import { Alpine } from "../lib/alpine.esm.min.js"
import { reportBatchOp, unpickTaken } from "../assets/asset-actions.js"
import {
    requestPickedAssetsDialog,
    requestPickedBatchOpDialog,
    startBatchOp,
} from "../assets/batch-op.js"
import { Const } from "../constants.js"
import { announcePolitely } from "../common/snackbar.js"
import { isExternalAsset } from "../search-results/cells.js"
import { NONE } from "../search-results/row-refresh.js"
import { isSearchOut, searchAgain } from "../search-results/search.js"

/**
 * A single-asset drop escalates to a batch when the asset is in the Selection; an excluded one is not,
 * and goes alone
 */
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
        const move = (assetIds) =>
            app.assetActions.moveAssets({ folderId, assetIds })

        if (selectedAssets().contains(assetId)) {
            startBatchOp({
                op: Const.batchOps.move,
                targetId: folderId,
                onPicked: move,
            })
            return
        }

        move([assetId])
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

    document.body.addEventListener(Const.events.assetTrashed, (event) => {
        const assetId = event.detail.assetId

        if (selectedAssets().contains(assetId)) {
            app.dispatch(Const.events.batchAssetsRecycled)
            return
        }

        app.assetActions.recycleAssets({ assetIds: [assetId] })
    })

    document.body.addEventListener(Const.events.batchAssetsRecycled, () => {
        startBatchOp({
            op: Const.batchOps.recycle,
            onPicked: (assetIds) =>
                app.assetActions.recycleAssets({ assetIds }),
        })
    })

    // These open a dialog on picked assets too
    for (const [event, op] of [
        [Const.events.batchAssetsPurged, Const.batchOps.purge],
        [Const.events.batchAssetsRestored, Const.batchOps.restore],
        [Const.events.batchShiftDateRequested, Const.batchOps.shiftDate],
    ]) {
        document.body.addEventListener(event, () => {
            startBatchOp({
                op,
                onPicked: () => requestPickedBatchOpDialog(op),
            })
        })
    }

    /**
     * A Batch op confirmed in the shared dialog (`htmx/batch_confirm_dialog`), or a date shift, is done. The dialogs a
     * folder, an album or a Location is chosen in announce events of their own. The numbers reported are the server's, which
     * can differ from the one the dialog stated. What the op was of says what follows: picked assets, which its detail names
     * (`assetIds`), leave the grid where they are, as after any action on them, and with them one the server left out, which
     * had left the Trash already. This does not apply where a restore left some in the Trash, or after a date shift, whose
     * assets may change place in the results or drop out of a search by date.
     */
    document.body.addEventListener(Const.events.batchOpDone, (event) => {
        const { op, assetIds, duplicates } = event.detail

        reportBatchOp(event.detail)

        if (!assetIds) {
            wholeResultsTaken(event.detail)
        } else if (duplicates > 0 || op === Const.batchOps.shiftDate) {
            pickedNotAllGone(assetIds)
        } else {
            app.assetActions.assetsLeftView(assetIds)
        }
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
                reportBatchOp(detail)
                wholeResultsTaken(detail)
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
     * What follows an op on picked assets that may still match the search: a date shift, or a restore that left some in the
     * Trash. The server says how many a restore left and not which, as the header it answers in cannot hold thousands of
     * IDs. So no cell can be taken off the grid: they are unpicked, and the search shows what is left. Whatever is selected
     * after that the user has selected since, on these results or on others.
     */
    function pickedNotAllGone(assetIds) {
        unpickTaken(assetIds)
        showWhatIsLeft({ isSelectedSince: !selectedAssets().isEmpty })
    }

    /**
     * What follows an op on everything `search` matched. The folder a move took any of it to (`targetId`) is kept as a Recent
     * destination. No cell is taken off the grid, which holds only some of what the op took: the search shows what is left, also
     * where the op found nothing to take, since the results on show were then out of date already. What is selected on other
     * results the user has selected since.
     */
    function wholeResultsTaken({ op, search, targetId, taken }) {
        if (op === Const.batchOps.move) {
            app.assetActions.recordDestination(targetId, taken)
        }

        showWhatIsLeft({
            isSelectedSince:
                !Alpine.store(Const.state.searchParams).shows(search) &&
                !selectedAssets().isEmpty,
        })
    }

    /**
     * Runs the search on show again after an op whose cells the page cannot take off the grid: it shows what is left, or what
     * arrived meanwhile. The Selection goes at once, as picked assets are unpicked once an action has taken them. The new results
     * clear it too, but until they land it would say that everything is selected, over the old cells, and a second op could be
     * started from it. Every count reloads, with no row read again (`NONE`): the search renders every cell anew.
     *
     * The op has no time limit, and its dialog can be closed while it runs. What the user has selected since is then theirs, and
     * a search would clear it, so the grid stays as it is and every loaded cell's rows are read again. With a search out it
     * would be cleared as that one lands, so there it is as if nothing were selected.
     */
    function showWhatIsLeft({ isSelectedSince }) {
        if (isSelectedSince && !isSearchOut()) {
            app.assetActions.refreshCounts()
            return
        }

        selectedAssets().reset()
        searchAgain()
        app.assetActions.refreshCounts({ assetIds: NONE })
    }

    // Empty Trash puts its message in place of the results, so nothing is left to be selected. The counts exclude
    // recycled assets, but every asset mutation refreshes them, so the rule has no exceptions
    document.body.addEventListener(Const.events.trashPurged, () => {
        selectedAssets().reset()
        app.reloadNav()
        app.reloadFolderCounts()
        app.reloadAlbumCounts()
        app.reloadLocationCounts()
    })
}
