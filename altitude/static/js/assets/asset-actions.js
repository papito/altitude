import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { Folder } from "../models/folder.js"
import {
    showErrorSnackBar,
    showSuccessSnackBar,
    showWarningSnackBar,
} from "../common/snackbar.js"
import { getHttpErrorMessage, http } from "../http/client.js"
import { cellsOf } from "../search-results/cells.js"
import { decrementDateGroupOf } from "../search-results/date-groups.js"
import { setFolderOf } from "../search-results/folder-paths.js"
import { keepingCursor } from "../search-results/infinite-scroll.js"
import { searchAgain } from "../search-results/search.js"
import { recordRecentDestination } from "./recent-destinations.js"

const { batchOps } = Const
const selectedAssets = () => Alpine.store(Const.state.selectedAssets)

/**
 * What every action leaves of the Selection: the assets it took are no longer picked, with a cell
 * in the grid or not, and what was picked while it ran stays. After Select all it changes nothing:
 * the action took an excluded asset alone, or started on picked assets before Select all, and
 * unpicking those would end it, leaving every loaded cell picked
 */
export function unpickTaken(assetIds) {
    if (!selectedAssets().isAll) {
        selectedAssets().deselect(assetIds)
    }
}

/**
 * What an add its dialog confirmed leaves of the Selection, by what its detail says was added
 * (`dialogSubject`). Picked assets are unpicked as by any action on them (`unpickTaken`). An add of
 * everything a search matched ends the all state it was made in, and no other: the answer can come once the
 * dialog is closed, and what was selected since, on other results or by hand, stays.
 */
function unselectAdded({ assetIds, search }) {
    if (assetIds) {
        unpickTaken(assetIds)
    } else if (
        selectedAssets().isAll &&
        Alpine.store(Const.state.searchParams).shows(search)
    ) {
        selectedAssets().reset()
    }
}

/** The assets a message speaks of, by the number the server answered */
function countedAssets(count) {
    if (count === 0) {
        return "No assets"
    }
    return count === 1 ? "Asset" : `${count} assets`
}

/** `assetIds` without those the server's answer names as left where they were (`leftIds`), which stay picked and in the grid */
function withoutLeft(assetIds, leftIds) {
    const left = new Set(leftIds)
    return assetIds.filter((assetId) => !left.has(assetId))
}

/** The assets a message speaks of where an action takes every picked one or fails: the server answers no number */
const pickedAssets = (assetIds) => (assetIds.length > 1 ? "Assets" : "Asset")

// What an action did to the `assets` it names, in the same words for picked assets and for everything the results held.
// A move to the root folder has no `name`: the one it is stored under is shown nowhere, and "/" is its row's in the tree
const moved = (assets, name) =>
    `${assets} moved to ${name ? `folder "${name}"` : "the root folder"}`
const recycled = (assets) => `${assets} moved to Trash`
const purged = (assets) => `${assets} permanently deleted`
const removedFromAlbum = (assets, name) =>
    `${assets} removed from album "${name}"`
const removedFromLocation = (assets, name) =>
    `${assets} removed from Location "${name}"`

/** Nothing done is no success: the assets can have gone between the asking and the server's reading them */
function reportDone(count, message) {
    if (count > 0) {
        showSuccessSnackBar(message)
    } else {
        showWarningSnackBar(message)
    }
}

/** An asset whose content was imported again after it was recycled stays in the trash; the server names both */
export function reportRestore({ restored, duplicates }) {
    reportRestored(restored.length, duplicates.length)
}

function reportRestored(count, duplicates) {
    reportWithLeft({
        doneMessage: `${countedAssets(count)} restored`,
        doneCount: count,
        left: [leftInTrash(duplicates)],
    })
}

/** What was done, and where any were `left` a warning that says so, after what was done if anything was */
function reportWithLeft({ doneMessage, doneCount, left }) {
    const stay = left.filter(Boolean)

    if (stay.length === 0) {
        reportDone(doneCount, doneMessage)
    } else {
        showWarningSnackBar(
            [...(doneCount > 0 ? [doneMessage] : []), ...stay].join("; "),
        )
    }
}

/** Wherever assets leave the trash (a restore, a move), those whose content is live again stay there, `count` of them */
const leftInTrash = (count) =>
    count > 0 && `${count} skipped because identical assets already exist`

/** The External assets a move or a recycle, as `op` says, leaves, said after what the op did */
const leftExternal = (op, count) => {
    if (!(count > 0)) {
        return false
    }
    const verb = op === batchOps.recycle ? "moved to Trash" : "moved"
    return count === 1
        ? `one asset is in an External folder and cannot be ${verb}`
        : `${count} assets are in External folders and cannot be ${verb}`
}

/**
 * A move or a recycle of External assets alone has nothing to take, which its dialog says in the same words
 * (`BatchOp.externalStay`). `count` is how many they are, or the text of a total that is capped
 */
export function reportOnlyExternal(op, count) {
    const verb = op === batchOps.recycle ? "moved to Trash" : "moved"
    showWarningSnackBar(
        String(count) === "1"
            ? `This asset cannot be ${verb} because it belongs to an External folder.`
            : `These ${count} assets cannot be ${verb} because they belong to External folders.`,
    )
}

/**
 * A move of `taken` assets into the folder `name`, or with none the root folder, which left `external` ones in their External
 * folders. Those are what is picked still
 */
function reportMoved({ name, taken, duplicates, external }) {
    if (taken + duplicates === 0 && external > 0) {
        reportOnlyExternal(batchOps.move, external)
        return
    }

    reportWithLeft({
        doneMessage: moved(countedAssets(taken), name),
        doneCount: taken,
        left: [leftInTrash(duplicates), leftExternal(batchOps.move, external)],
    })
}

/** As `reportMoved` */
function reportRecycled({ taken, external }) {
    if (taken === 0 && external > 0) {
        reportOnlyExternal(batchOps.recycle, external)
        return
    }

    reportWithLeft({
        doneMessage: recycled(countedAssets(taken)),
        doneCount: taken,
        left: [leftExternal(batchOps.recycle, external)],
    })
}

/**
 * The server's count of the assets it took out of Triage: those it still found there, among a
 * selection's or among everything a search matched as it was confirmed
 */
function reportSorted(count) {
    reportDone(
        count,
        count > 0
            ? `Moved ${count === 1 ? "1 asset" : `${count} assets`} out of Triage`
            : "No assets moved out of Triage",
    )
}

const batchOpReports = {
    [batchOps.move]: reportMoved,
    [batchOps.recycle]: reportRecycled,
    [batchOps.restore]: ({ taken, duplicates }) =>
        reportRestored(taken, duplicates),
    [batchOps.purge]: ({ taken }) =>
        reportDone(taken, purged(countedAssets(taken))),
    [batchOps.removeFromAlbum]: ({ name, taken }) =>
        reportDone(taken, removedFromAlbum(countedAssets(taken), name)),
    [batchOps.removeFromLocation]: ({ name, taken }) =>
        reportDone(taken, removedFromLocation(countedAssets(taken), name)),
    [batchOps.sort]: ({ taken }) => reportSorted(taken),
}

/**
 * What an op its dialog confirmed did, off the dialog's success detail: the numbers are the server's, and
 * `name` is what its folder, album or Location is called, which the explorer may not show
 */
export function reportBatchOp(detail) {
    batchOpReports[detail.op](detail)
}

export function createAssetActions({
    context,
    reloadNav,
    reloadFolderCounts,
    reloadAlbumCounts,
    reloadLocationCounts,
}) {
    // After every successful mutation. Album and Location counts too: recycling drops an asset from
    // its albums and Locations, and a restore puts it back. A sort out of Triage moves an asset from
    // Triage's counts to the sorted Library's: the nav's, the folders', the People tab's, the Triage
    // summary's and, its Sequence cleared, the Sequences to curate. A sort, a move or an add to a
    // Location can also take a Triaged folder or Location into Browse: the folder tree and the
    // Location list then render in full from the answer their count refresh fetched. `assetIds`, the
    // assets the mutation touched where it names them, are the TODO and Location rows read again;
    // with none given every loaded cell's are, and `NONE` reads none, for a caller that runs a search
    // beside it, which renders every cell anew (`app.reloadTriage`). `peopleChanged` carries them
    // for the same reason
    function refreshCounts({ assetIds } = {}) {
        reloadNav({ assetIds })
        reloadFolderCounts()
        reloadAlbumCounts()
        reloadLocationCounts({ assetIds })
        Alpine.store(Const.state.sequencesToCurate).refresh()
        document.body.dispatchEvent(
            new CustomEvent(Const.events.peopleChanged, {
                detail: { assetIds },
            }),
        )
    }

    // An asset can have several cells (a Location grouping shows it under each of its Locations)
    /*
     * While a move is in flight the cell's markers stay hidden (`.move-pending` in
     * search_results.css), so a cell that a successful move takes off the grid never repaints them
     * between the drop and its removal.
     */
    function setMovePending(assetIds, isPending) {
        for (const assetId of assetIds) {
            for (const cellEl of cellsOf(assetId)) {
                cellEl.classList.toggle("move-pending", isPending)
            }
        }
    }

    /**
     * The one place an asset's cells leave the grid on a user action (a page's repeated cells are dropped as
     * it lands, `dropRepeatedCells` in `infinite-scroll.js`). Each cell leaves its group's header count, but the footer
     * total counts assets, so it drops by one per asset that had a cell. The asset leaves the
     * Selection with its cells, picked or excluded (`forget`): the search no longer matches it. The
     * next page's cursor stays in the grid when its cell leaves (`keepingCursor`); a grid left empty
     * with pages still to load is searched again. So are results whose last match left: what the
     * server renders for a search that finds nothing (the empty state among it) replaces a title, a
     * toolbar and a Triage row that speak of assets no longer there.
     */
    function removeAssetsFromGrid(assetIds) {
        const resultsTotal = Alpine.store(Const.state.resultsTotal)
        const removedIds = []

        const removeCells = () => {
            for (const assetId of assetIds) {
                const cellEls = cellsOf(assetId)
                if (cellEls.length === 0) {
                    continue
                }

                for (const cellEl of cellEls) {
                    decrementDateGroupOf(cellEl)
                    cellEl.remove()
                }
                removedIds.push(assetId)
            }
        }

        // With no grid there is no cell to remove either
        const gridEl = document.getElementById("assets")
        const continues = !gridEl || keepingCursor(gridEl, removeCells)

        if (removedIds.length > 0) {
            selectedAssets().forget(removedIds)
            selectedAssets().noteGridChange()
            resultsTotal.decrement(removedIds.length)
        }

        // A capped total never reaches zero here: emptying more than the cap takes an op on everything
        // the results hold, which searches again itself
        const isEmptied =
            removedIds.length > 0 &&
            !resultsTotal.isCapped &&
            resultsTotal.count === 0

        if (!continues || isEmptied) {
            searchAgain()
        }
    }

    /**
     * Whether assets moved to the folder `folderPath` ends in have left what the grid shows. A move takes
     * an asset out of the Trash; that view is a page of its own, so the answer to the Move to folder dialog,
     * which is not offered there, never reaches it. A triaged asset stays in Triage, so in the Triage view,
     * as in Browse, its cell leaves only a viewed folder that is not on the path: the destination is outside
     * of it. The viewed folder is that of the results on show, whose cells these are. The search last asked
     * for can be another one, still out or failed.
     */
    function moveLeavesView(folderPath) {
        if (Alpine.store(Const.state.currentView).isTrashBinView()) {
            return true
        }

        const { folderId } = Alpine.store(
            Const.state.searchParams,
        ).shownParams()

        return Boolean(folderId) && !folderPath.includes(folderId)
    }

    /**
     * What follows once assets have left the view the grid shows (a recycle, a purge, a restore, a sort
     * out of Triage): their cells leave the grid, they are no longer picked, and every count reloads
     */
    function assetsLeftView(assetIds) {
        removeAssetsFromGrid(assetIds)
        unpickTaken(assetIds)
        refreshCounts({ assetIds })
    }

    /** Keeps the folder a move took `taken` assets to as the Library's latest Recent destination, where it took any */
    function recordDestination(folderId, taken) {
        if (taken > 0) {
            recordRecentDestination(context.getRepoId(), folderId)
        }
    }

    /**
     * What follows a move of `assetIds` into a folder, by a drop or by the Move to folder dialog: the
     * message, the folder kept as a Recent destination, their cells off a grid they have left, the folder put
     * on the cells that stay, the assets no longer picked, and every count reloaded. The caller leaves out those
     * it knows the server left where they were. `folderPath` holds the IDs of the folders from the root folder's
     * down to the destination's, fixed as the folder was chosen, but for the ID of one added with the move, which
     * its answer gives, and the destination's alone where the explorer does not list it. What the grid shows is
     * read here alone: a move has no time limit, so other results can have landed since.
     *
     * The message says the number the server answers that it moved, `taken`. One recycled since it was picked
     * stays in the Trash and is not counted. The answer to the dialog does not name it, so it is unpicked with
     * the others, and its cell leaves where theirs do. `duplicates` counts those left in the Trash beside them,
     * and `external` those left in their External folders.
     */
    function assetsMoved({
        assetIds,
        folderPath,
        name,
        taken,
        duplicates,
        external,
    }) {
        reportMoved({ name, taken, duplicates, external })
        recordDestination(folderPath.at(-1), taken)

        if (moveLeavesView(folderPath)) {
            removeAssetsFromGrid(assetIds)
        }
        // Before the counts reload: the folder tree read for them gives each cell the path of its folder
        if (taken > 0) {
            setFolderOf(assetIds, folderPath.at(-1))
        }
        unpickTaken(assetIds)

        // A cell left in Triage's grid may gain or lose No folder: the tree's root counts as none
        refreshCounts({ assetIds })
    }

    /**
     * A move out of the trash answers as a restore does (`{restored, duplicates}`), with how many assets it
     * moved and the `external` ones beside. An asset whose content was imported again after it was recycled stays
     * in the trash, and an External one in the folder its file is in. The answer names both, so their cells stay,
     * and they stay selected, with a cell in the grid or not, to be dealt with next
     */
    async function moveAssets({ folderId, assetIds }) {
        const destFolder = Folder.find(folderId)
        if (!destFolder) {
            console.debug(
                `Destination folder ${folderId} not in DOM, assuming outside any other viewed folder`,
            )
        }
        const folderPath = destFolder?.path() ?? [folderId]
        const destFolderName = destFolder?.isRoot
            ? null
            : (destFolder?.name() ?? folderId)
        const payload = { assetIds, folderId }

        // In the drop's synchronous turn, before the drag handler drops `.dragging` off the cell,
        // so the marker never flashes back
        setMovePending(assetIds, true)

        try {
            const response = await http.put(
                `/api/asset/r/${context.getRepoId()}/move`,
                payload,
            )
            const { moved: taken, duplicates, external } = response.data

            assetsMoved({
                assetIds: withoutLeft(assetIds, [...duplicates, ...external]),
                folderPath,
                name: destFolderName,
                taken,
                duplicates: duplicates.length,
                external: external.length,
            })
        } catch (error) {
            showErrorSnackBar(
                `Error moving assets: ${getHttpErrorMessage(error)}`,
            )
        } finally {
            // On failure this brings the marker back, since the asset is still triaged
            setMovePending(assetIds, false)
        }
    }

    /** An External asset is not recycled: the answer names those it left, which stay as after a move */
    async function recycleAssets({ assetIds }) {
        const payload = { assetIds }

        try {
            const response = await http.delete(
                `/api/asset/r/${context.getRepoId()}/move`,
                { data: payload },
            )
            const { recycled: taken, external } = response.data

            reportRecycled({ taken, external: external.length })
            assetsLeftView(withoutLeft(assetIds, external))
        } catch (error) {
            showErrorSnackBar(
                `Error moving assets to Trash: ${getHttpErrorMessage(error)}`,
            )
        }
    }

    /**
     * Takes assets out of Triage for good. The server leaves out an asset that is no longer a live
     * triaged one (recycled or sorted meanwhile) and answers how many it sorted, which the message
     * reports; none of the asked ones is in Triage after it, so every cell leaves the grid.
     */
    async function sortAssets({ assetIds }) {
        const payload = { assetIds }

        try {
            const response = await http.put(
                `/api/asset/r/${context.getRepoId()}/sort`,
                payload,
            )
            reportSorted(response.data.sorted)

            assetsLeftView(assetIds)
        } catch (error) {
            showErrorSnackBar(
                `Error moving assets out of Triage: ${getHttpErrorMessage(error)}`,
            )
        }
    }

    function albumName(albumId) {
        return (
            document.getElementById(`albumName-${albumId}`)?.textContent ??
            "album"
        )
    }

    /**
     * The server skips assets already in the album, so nothing `added` is a warning. An album the
     * dialog has just `created` held none: what its search matched had gone by the time it was read. The
     * dialog passes `name`: the album's row is not rendered under another explorer tab, nor yet for a
     * created album.
     */
    function reportAddedToAlbum({ albumId, added, name, created }) {
        const label = name ?? albumName(albumId)

        if (added === 0 && !created) {
            showWarningSnackBar(`Already in album "${label}"`)
            return
        }

        reportDone(added, `${countedAssets(added)} added to album "${label}"`)
    }

    /**
     * What follows an add to an album, by a drop or by the Add to album dialog, whose `detail` says what was added
     * by `assetIds` or by `search`: the message, the Selection and the album counts. Albums only point at assets,
     * so the grid does not change
     */
    function assetsAddedToAlbum(detail) {
        reportAddedToAlbum(detail)
        unselectAdded(detail)
        reloadAlbumCounts()
    }

    async function addAssetsToAlbum({ albumId, assetIds }) {
        const payload = { albumId, assetIds }

        try {
            const response = await http.put(
                `/api/album/r/${context.getRepoId()}/assets`,
                payload,
            )
            assetsAddedToAlbum({
                albumId,
                assetIds,
                added: response.data.added,
            })
        } catch (error) {
            showErrorSnackBar(
                `Error adding assets to album: ${getHttpErrorMessage(error)}`,
            )
        }
    }

    /** Removes the pointers only: the assets leave the displayed album results and nothing else */
    async function removeAssetsFromAlbum({ albumId, assetIds }) {
        const payload = { albumId, assetIds }

        try {
            await http.delete(`/api/album/r/${context.getRepoId()}/assets`, {
                data: payload,
            })

            showSuccessSnackBar(
                removedFromAlbum(pickedAssets(assetIds), albumName(albumId)),
            )

            removeAssetsFromGrid(assetIds)
            unpickTaken(assetIds)
            reloadAlbumCounts()
        } catch (error) {
            showErrorSnackBar(
                `Error removing assets from album: ${getHttpErrorMessage(error)}`,
            )
        }
    }

    function locationName(locationId) {
        return (
            document.getElementById(`locationName-${locationId}`)
                ?.textContent ?? "location"
        )
    }

    /** As `reportAddedToAlbum`; the dialog passes `name` from its select */
    function reportAddedToLocation({ locationId, added, name }) {
        const label = name ?? locationName(locationId)

        if (added === 0) {
            showWarningSnackBar(`Already in Location "${label}"`)
            return
        }

        showSuccessSnackBar(
            `${countedAssets(added)} added to Location "${label}"`,
        )
    }

    /**
     * As `assetsAddedToAlbum`, for a Location. The cells stay, in a Triage subset too, where an asset in its
     * first Location loses No Location: the rows of the `assetIds` are read again, and with none named, after an
     * add of a whole search, every loaded cell's
     */
    function assetsAddedToLocation(detail) {
        reportAddedToLocation(detail)
        unselectAdded(detail)
        reloadLocationCounts({ assetIds: detail.assetIds })
    }

    async function addAssetsToLocation({ locationId, assetIds }) {
        const payload = { locationId, assetIds }

        try {
            const response = await http.put(
                `/api/location/r/${context.getRepoId()}/assets`,
                payload,
            )
            assetsAddedToLocation({
                locationId,
                assetIds,
                added: response.data.added,
            })
        } catch (error) {
            showErrorSnackBar(
                `Error adding assets to a Location: ${getHttpErrorMessage(error)}`,
            )
        }
    }

    /** Removes the pointers only: the assets leave the displayed Location results and nothing else */
    async function removeAssetsFromLocation({ locationId, assetIds }) {
        const payload = { locationId, assetIds }

        try {
            await http.delete(`/api/location/r/${context.getRepoId()}/assets`, {
                data: payload,
            })

            showSuccessSnackBar(
                removedFromLocation(
                    pickedAssets(assetIds),
                    locationName(locationId),
                ),
            )

            removeAssetsFromGrid(assetIds)
            unpickTaken(assetIds)
            reloadLocationCounts({ assetIds })
        } catch (error) {
            showErrorSnackBar(
                `Error removing assets from a Location: ${getHttpErrorMessage(error)}`,
            )
        }
    }

    return {
        refreshCounts,
        removeAssetsFromGrid,
        assetsLeftView,
        recordDestination,
        assetsMoved,
        moveAssets,
        recycleAssets,
        sortAssets,
        addAssetsToAlbum,
        assetsAddedToAlbum,
        removeAssetsFromAlbum,
        addAssetsToLocation,
        assetsAddedToLocation,
        removeAssetsFromLocation,
    }
}
