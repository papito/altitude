import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { context } from "../context.js"
import { externalFolderIds } from "../common/folder-tree.js"
import { isExternalAsset } from "../search-results/cells.js"
import { isSearchOut } from "../search-results/search.js"
import { reportOnlyExternal } from "./asset-actions.js"

const selectedAssets = () => Alpine.store(Const.state.selectedAssets)
const searchParams = () => Alpine.store(Const.state.searchParams)

/**
 * A Batch op on the Selection, from whatever started it: a button, an item of the Move to menu or a drop
 * of one thumbnail, which names its asset (`droppedId`). A dropped asset that is not in the Selection,
 * excluded or not selected, goes to `onPicked` alone, with no dialog. Picked assets are named by their IDs
 * and go to `onPicked`, which acts on them with no confirmation, but for two cases: a move or an add whose
 * target is still to be chosen asks for the dialog it is chosen in (`requestPickedAssetsDialog`), and a purge,
 * a restore and a date shift ask for the op's dialog on them (`requestPickedBatchOpDialog`). After Select all
 * there are no IDs to name, so the server is asked to confirm the op on everything the results hold instead
 * (`requestBatchOpDialog`, which says what `targetId` is), and nothing changes until its dialog is submitted.
 *
 * A move and a recycle leave External assets. Where the page can tell that the Selection holds no other, it says so and asks for
 * nothing. Where it cannot, the dialog says it, or the answer of the action.
 */
export function startBatchOp({ op, targetId, onPicked, droppedId }) {
    if (droppedId && !selectedAssets().contains(droppedId)) {
        onPicked([droppedId])
        return
    }

    const externalAlone = LEAVES_EXTERNAL.includes(op) && onlyExternal()

    if (externalAlone) {
        reportOnlyExternal(op, externalAlone)
    } else if (selectedAssets().isAll) {
        requestBatchOpDialog({ op, targetId })
    } else {
        onPicked(selectedAssets().toArray())
    }
}

const LEAVES_EXTERNAL = [Const.batchOps.move, Const.batchOps.recycle]

/**
 * How many the Selection holds, as a text, where each is known to be an External asset: by its cell, or after Select all by the
 * folder whose results are on show. Null where one is not, or is not known to be
 */
function onlyExternal() {
    const { isAll, isAllExcluded, countLabel } = selectedAssets()
    if (isAll) {
        const { folderId } = searchParams().shownParams()
        return !isAllExcluded && externalFolderIds().has(folderId)
            ? countLabel
            : null
    }

    const assetIds = selectedAssets().toArray()
    return assetIds.length > 0 && assetIds.every(isExternalAsset)
        ? countLabel
        : null
}

/**
 * Opens the dialog that confirms an op (`Const.batchOps`) on the search whose results are on show, but
 * the Exclusions. `targetId` is the folder, album or Location a move or an add was dropped on. A move that
 * names none is confirmed by the dialog its folder is chosen in, and an add, with or without one, by the
 * dialog its album or Location is chosen in. A removal's is in the search itself. The op's own fields win
 * over a parameter of the search with their name.
 */
export function requestBatchOpDialog({ op, targetId }) {
    return requestConfirmation(() => ({
        ...searchParams().shownParams(),
        op,
        targetId,
        exceptIds: selectedAssets().excludedIds().join(","),
    }))
}

/**
 * Opens the dialog of a purge, a restore or a date shift for the picked assets. The server accepts picked
 * assets for no other op's dialog here. The request names them by their IDs and has nothing of the search, since the
 * server refuses the two together.
 */
export function requestPickedBatchOpDialog(op) {
    return requestConfirmation(() => ({
        op,
        assetIds: selectedAssets().toArray().join(","),
    }))
}

/**
 * Asks the server for the dialog that confirms a Batch op on what `fields` names, read as each request is
 * made. One that is not set is left out, since the server refuses an empty target.
 *
 * The request's source is the page's footer, which holds the Batch ops and is there whatever started
 * the op: a button can leave with its results, and a drop has none. A refusal opens nothing and is
 * reported as any failed open is.
 */
function requestConfirmation(fields) {
    return openWhileOnShow((options) =>
        htmx.ajax(
            "POST",
            `/htmx/batch/r/${context.getRepoId()}/dialogs/confirm`,
            {
                ...options,
                source: "#batchOpRequests",
                values: Object.fromEntries(
                    Object.entries(fields()).filter(([, value]) => value),
                ),
            },
        ),
    )
}

/**
 * Opens the dialog at `url` that picks the folder picked assets move to, or the album or the Location they
 * are added to. Its form is filled with their IDs as it opens (`fragments/dialog-subject.js`)
 */
export function requestPickedAssetsDialog(url, values = {}) {
    return openWhileOnShow((options) =>
        htmx.ajax("GET", url, { ...options, values }),
    )
}

/**
 * Opens a dialog on the Selection, and keeps it for as long as the page shows what it was asked for:
 * the server can take its time, and the user and the page go on meanwhile. `request` sends for the dialog
 * with the options it is given, whose `isStale` `common/modal.js` asks as the answer lands, which then opens
 * nothing, and while the dialog is open, which then closes. It tells of any change to the results or the
 * Selection, and as the answer lands of a search still out, whose results would close the dialog at once.
 *
 * A dialog that came too late is asked for again, for what is selected by then, where the Selection still
 * has the form it had over the same search: only an Exclusion or a pick came or went, or the results were
 * read anew, so the press that asked still stands. Otherwise it does not: the user has cleared the
 * Selection or made another, or is on the way to other results.
 */
async function openWhileOnShow(request) {
    const asked = onShow()
    const search = searchParams().shownParams()
    let cameTooLate = false

    await request({
        swap: "innerHTML",
        target: "#modalContent",
        isStale: () => {
            // The stores first: the effect that asks while the dialog is open follows what this reads of them
            const now = onShow()
            return (
                Object.keys(asked).some((key) => now[key] !== asked[key]) ||
                isSearchOut()
            )
        },
        onStale: () => (cameTooLate = true),
    })

    if (
        cameTooLate &&
        !isSearchOut() &&
        searchParams().shows(search) &&
        onShow().form === asked.form
    ) {
        await openWhileOnShow(request)
    }
}

/**
 * What an op would take as the page shows it: the results on show, which are others each time a search
 * lands, the form of the Selection, and the assets picked or excluded
 */
function onShow() {
    const { isAll, isEmpty } = selectedAssets()
    const assetIds = isAll
        ? selectedAssets().excludedIds()
        : selectedAssets().toArray()

    return {
        results: searchParams().shown,
        form: isAll ? "all" : isEmpty ? "none" : "picked",
        assetIds: assetIds.sort().join(","),
    }
}
