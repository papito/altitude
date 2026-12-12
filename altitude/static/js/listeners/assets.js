import { Alpine } from "../lib/alpine.esm.min.js"
import { reportBatchOp } from "../assets/asset-actions.js"
import { requestPickedPurgeDialog, startBatchOp } from "../assets/batch-op.js"
import { Const } from "../constants.js"
import { announcePolitely } from "../common/snackbar.js"
import { isSearchOut, searchAgain } from "../search-results/search.js"
import { NONE } from "../search-results/todo-refresh.js"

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

        if (selectedAssets().contains(assetId)) {
            app.dispatch(Const.events.batchAssetsMoved, { folderId })
            return
        }

        app.assetActions.moveAssets({ folderId, assetIds: [assetId] })
    })

    document.body.addEventListener(Const.events.batchAssetsMoved, (event) => {
        const { folderId } = event.detail

        startBatchOp({
            op: Const.batchOps.move,
            targetId: folderId,
            onPicked: (assetIds) =>
                app.assetActions.moveAssets({ folderId, assetIds }),
        })
    })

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

    // Nothing brings a purged asset back, so a purge of picked assets is confirmed too
    document.body.addEventListener(Const.events.batchAssetsPurged, () => {
        startBatchOp({
            op: Const.batchOps.purge,
            onPicked: requestPickedPurgeDialog,
        })
    })

    document.body.addEventListener(Const.events.batchAssetsRestored, () => {
        startBatchOp({
            op: Const.batchOps.restore,
            onPicked: (assetIds) =>
                app.assetActions.restoreAssets({ assetIds }),
        })
    })

    /**
     * A Batch op its dialog confirmed is done, any but an add, whose dialog announces an event of its own. The numbers reported are
     * the server's, which can differ from the one the dialog stated. What the op was of says what follows: picked assets, which its
     * detail names (`assetIds`, a purge's alone), leave the grid where they are, as after any action on them, and with them one the
     * server left out, which had left the Trash already.
     */
    document.body.addEventListener(Const.events.batchOpDone, (event) => {
        const { assetIds } = event.detail

        reportBatchOp(event.detail)

        if (assetIds) {
            app.assetActions.assetsLeftView(assetIds)
        } else {
            wholeResultsTaken(event.detail)
        }
    })

    /**
     * What follows an op on everything `search` matched. No cell is taken off the grid, which holds only some of what the op took:
     * the search runs again and shows what is left, or what arrived meanwhile, and also where the op found nothing to take, since
     * the results on show were then out of date already. The Selection goes at once, as picked assets are unpicked once an action
     * has taken them. The new results clear it too, but until they land it would say that everything is selected, over the old
     * cells, and a second op could be started from it. Every count reloads, with no TODO row read again (`NONE`): the search
     * renders every cell anew.
     *
     * The op has no time limit, and its dialog can be closed while it runs. What the user has selected since on other results is
     * then theirs, and a search would clear it, so the grid stays as it is and every loaded cell's TODO row is read again. With a
     * search out it would be cleared as that one lands, so there it is as if nothing were selected.
     */
    function wholeResultsTaken({ search }) {
        const isSelectedSince =
            !Alpine.store(Const.state.searchParams).shows(search) &&
            !selectedAssets().isEmpty &&
            !isSearchOut()

        if (isSelectedSince) {
            app.assetActions.refreshCounts()
            return
        }

        selectedAssets().reset()
        searchAgain()
        app.assetActions.refreshCounts({ assetIds: NONE })
    }

    // Purge recycle bin puts its message in place of the results, so nothing is left to be selected. The counts exclude
    // recycled assets, but every asset mutation refreshes them, so the rule has no exceptions
    document.body.addEventListener(Const.events.trashPurged, () => {
        selectedAssets().reset()
        app.reloadNav()
        app.reloadFolderCounts()
        app.reloadAlbumCounts()
        app.reloadLocationCounts()
    })
}
