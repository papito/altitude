import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { Folder } from "../models/folder.js"
import { numberOfAssets } from "../common/asset-count.js"
import {
    showErrorSnackBar,
    showSuccessSnackBar,
    showWarningSnackBar,
} from "../common/snackbar.js"
import { getHttpErrorMessage, http } from "../http/client.js"
import { cellsOf } from "../search-results/cells.js"
import { setFolderOf } from "../search-results/folder-paths.js"
import { setStackSize } from "../search-results/stack-badges.js"
import { ALBUMS, FIELDS, LOCATIONS } from "./after-change.js"
import { recordRecentDestination } from "./recent-destinations.js"

const { batchOps } = Const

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

/** What a drop of a value did. In a field of one value it can have replaced another. */
function fieldValueGiven({ field, value, changed, replaced }) {
    if (changed === 0) {
        return field.isMultiple
            ? `No assets changed. They already have ${value.label}.`
            : `No assets changed. ${field.name} is already ${value.label}.`
    }
    if (field.isMultiple) {
        return `Added ${value.label} to ${numberOfAssets(changed)}`
    }
    const given = `Set ${field.name} to ${value.label} on ${numberOfAssets(changed)}`
    return replaced > 0 ? `${given}. ${replaced} had another value.` : given
}

/**
 * Nothing done is no success: the assets can have gone between the asking and the server's reading them. A move or an add that
 * took no asset can still have an Undo (`action`), for the folder or the album it made
 */
function reportDone(count, message, action) {
    if (count > 0) {
        showSuccessSnackBar(message, action)
    } else {
        showWarningSnackBar(message, action)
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
function reportWithLeft({ doneMessage, doneCount, left, action }) {
    const stay = left.filter(Boolean)

    if (stay.length === 0) {
        reportDone(doneCount, doneMessage, action)
    } else {
        showWarningSnackBar(
            [...(doneCount > 0 ? [doneMessage] : []), ...stay].join("; "),
            action,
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
function reportMoved({ name, taken, duplicates, external }, action) {
    if (taken + duplicates === 0 && external > 0) {
        reportOnlyExternal(batchOps.move, external)
        return
    }

    reportWithLeft({
        doneMessage: moved(countedAssets(taken), name),
        doneCount: taken,
        left: [leftInTrash(duplicates), leftExternal(batchOps.move, external)],
        action,
    })
}

/** As `reportMoved` */
function reportRecycled({ taken, external }, action) {
    if (taken === 0 && external > 0) {
        reportOnlyExternal(batchOps.recycle, external)
        return
    }

    reportWithLeft({
        doneMessage: recycled(countedAssets(taken)),
        doneCount: taken,
        left: [leftExternal(batchOps.recycle, external)],
        action,
    })
}

/**
 * The server's count of the assets it took out of Triage: those it still found there, among a
 * selection's or among everything a search matched as it was confirmed
 */
function reportSorted(count, action) {
    reportDone(
        count,
        count > 0
            ? `Moved ${numberOfAssets(count)} out of Triage`
            : "No assets moved out of Triage",
        action,
    )
}

const batchOpReports = {
    [batchOps.move]: reportMoved,
    [batchOps.recycle]: reportRecycled,
    [batchOps.restore]: ({ taken, duplicates }) =>
        reportRestored(taken, duplicates),
    [batchOps.purge]: ({ taken }) =>
        reportDone(taken, purged(countedAssets(taken))),
    [batchOps.removeFromAlbum]: ({ name, taken }, action) =>
        reportDone(taken, removedFromAlbum(countedAssets(taken), name), action),
    [batchOps.removeFromLocation]: ({ name, taken }, action) =>
        reportDone(
            taken,
            removedFromLocation(countedAssets(taken), name),
            action,
        ),
    [batchOps.sort]: ({ taken }, action) => reportSorted(taken, action),
    [batchOps.shiftDate]: ({ shift, taken }, action) =>
        reportDone(
            taken,
            `${countedAssets(taken)} shifted by ${shift}`,
            action,
        ),
    [batchOps.editFields]: ({ fieldNames, taken }, action) =>
        reportDone(
            taken,
            taken > 0
                ? `Changed ${fieldNames.length === 1 ? fieldNames[0] : `${fieldNames.length} fields`} on ${numberOfAssets(taken)}`
                : "No assets changed. They already match.",
            action,
        ),
}

export function createAssetActions({ context, afterChange, undoAction }) {
    /**
     * What an op its dialog confirmed did, off the dialog's success detail: the numbers are the server's, and
     * `name` is what its folder, album or Location is called, which the explorer may not show
     */
    function reportBatchOp(detail) {
        batchOpReports[detail.op](detail, undoAction(detail.undo))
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

    /** Keeps the folder a move took `taken` assets to as the Library's latest Recent destination, where it took any */
    function recordDestination(folderId, taken) {
        if (taken > 0) {
            recordRecentDestination(context.getRepoId(), folderId)
        }
    }

    /**
     * What follows a move of `assetIds` into a folder, by a drop or by the Move to folder dialog: the
     * message, the folder kept as a Recent destination and put on the assets' cells, and `afterChange`,
     * told whether the assets left the grid (`moveLeavesView`). The caller leaves out those
     * it knows the server left where they were. `folderPath` holds the IDs of the folders from the root folder's
     * down to the destination's, fixed as the folder was chosen, but for the ID of one added with the move, which
     * its answer gives, and the destination's alone where the explorer does not list it. What the grid shows is
     * read here alone: a move has no time limit, so other results can have landed since.
     *
     * The message says the number the server answers that it moved, `taken`. One recycled since it was picked
     * stays in the Trash and is not counted. The answer to the dialog does not name it, so it is unpicked with
     * the others, and its cell leaves where theirs do. `duplicates` counts those left in the Trash beside them,
     * and `external` those left in their External folders. `undo` is the ID of the move's Undo, if it changed anything.
     */
    function assetsMoved({
        assetIds,
        folderPath,
        name,
        taken,
        duplicates,
        external,
        undo,
    }) {
        reportMoved({ name, taken, duplicates, external }, undoAction(undo))
        recordDestination(folderPath.at(-1), taken)

        // Before the counts reload: the folder tree read for them gives each cell the path of its folder
        if (taken > 0) {
            setFolderOf(assetIds, folderPath.at(-1))
        }

        afterChange({ assetIds, left: moveLeavesView(folderPath) })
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
            const { moved: taken, duplicates, external, undo } = response.data

            assetsMoved({
                assetIds: withoutLeft(assetIds, [...duplicates, ...external]),
                folderPath,
                name: destFolderName,
                taken,
                duplicates: duplicates.length,
                external: external.length,
                undo,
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
            const { recycled: taken, external, undo } = response.data

            reportRecycled(
                { taken, external: external.length },
                undoAction(undo),
            )
            afterChange({
                assetIds: withoutLeft(assetIds, external),
                left: true,
            })
        } catch (error) {
            showErrorSnackBar(
                `Error moving assets to Trash: ${getHttpErrorMessage(error)}`,
            )
        }
    }

    /**
     * Takes assets out of Triage. The server leaves out an asset that is no longer a live triaged one
     * (recycled or sorted meanwhile) and answers how many it sorted, which the message reports; none of
     * the asked ones is in Triage after it, so every cell leaves the grid.
     */
    async function sortAssets({ assetIds }) {
        const payload = { assetIds }

        try {
            const response = await http.put(
                `/api/asset/r/${context.getRepoId()}/sort`,
                payload,
            )
            const { sorted, undo } = response.data

            reportSorted(sorted, undoAction(undo))

            afterChange({ assetIds, left: true })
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
    function reportAddedToAlbum({ albumId, added, name, created, undo }) {
        const label = name ?? albumName(albumId)

        if (added === 0 && !created) {
            showWarningSnackBar(`Already in album "${label}"`)
            return
        }

        reportDone(
            added,
            `${countedAssets(added)} added to album "${label}"`,
            undoAction(undo),
        )
    }

    /**
     * What follows an add to an album, by a drop or by the Add to album dialog, whose `detail` says what was added
     * by `assetIds` or by `search`: the message, then what follows a change of album memberships alone
     */
    function assetsAddedToAlbum(detail) {
        reportAddedToAlbum(detail)
        afterChange({
            assetIds: detail.assetIds,
            search: detail.search,
            only: ALBUMS,
        })
    }

    async function addAssetsToAlbum({ albumId, assetIds }) {
        const payload = { albumId, assetIds }

        try {
            const response = await http.put(
                `/api/album/r/${context.getRepoId()}/assets`,
                payload,
            )
            const { added, undo } = response.data

            assetsAddedToAlbum({ albumId, assetIds, added, undo })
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
            const response = await http.delete(
                `/api/album/r/${context.getRepoId()}/assets`,
                { data: payload },
            )
            const { removed, undo } = response.data

            reportDone(
                removed,
                removedFromAlbum(countedAssets(removed), albumName(albumId)),
                undoAction(undo),
            )

            afterChange({ assetIds, left: true, only: ALBUMS })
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
    function reportAddedToLocation({ locationId, added, name, undo }) {
        const label = name ?? locationName(locationId)

        if (added === 0) {
            showWarningSnackBar(`Already in Location "${label}"`)
            return
        }

        showSuccessSnackBar(
            `${countedAssets(added)} added to Location "${label}"`,
            undoAction(undo),
        )
    }

    /** As `assetsAddedToAlbum`, for a Location */
    function assetsAddedToLocation(detail) {
        reportAddedToLocation(detail)
        afterChange({
            assetIds: detail.assetIds,
            search: detail.search,
            only: LOCATIONS,
        })
    }

    async function addAssetsToLocation({ locationId, assetIds }) {
        const payload = { locationId, assetIds }

        try {
            const response = await http.put(
                `/api/location/r/${context.getRepoId()}/assets`,
                payload,
            )
            const { added, undo } = response.data

            assetsAddedToLocation({ locationId, assetIds, added, undo })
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
            const response = await http.delete(
                `/api/location/r/${context.getRepoId()}/assets`,
                { data: payload },
            )
            const { removed, undo } = response.data

            reportDone(
                removed,
                removedFromLocation(
                    countedAssets(removed),
                    locationName(locationId),
                ),
                undoAction(undo),
            )

            afterChange({ assetIds, left: true, only: LOCATIONS })
        } catch (error) {
            showErrorSnackBar(
                `Error removing assets from a Location: ${getHttpErrorMessage(error)}`,
            )
        }
    }

    /** Gives a value of the Fields tab, `field` and `value` as its list has them, by a drop either way round */
    async function giveFieldValue({ field, value, assetIds }) {
        try {
            const response = await http.put(
                `/api/custom-field/r/${context.getRepoId()}/values`,
                { fieldId: field.id, value: value.value, assetIds },
            )
            const { changed, replaced, undo } = response.data

            reportDone(
                changed,
                fieldValueGiven({ field, value, changed, replaced }),
                undoAction(undo),
            )
            afterChange({ assetIds, only: FIELDS })
        } catch (error) {
            showErrorSnackBar(
                `Error changing ${field.name}: ${getHttpErrorMessage(error)}`,
            )
        }
    }

    /**
     * The first of `assetIds` is the primary, unless one of them is a Stack's primary already: the server answers the
     * Stack. The primary was picked, so its cell is on show and stays, for every asset it hides from now on
     */
    async function stackAssets({ assetIds }) {
        try {
            const response = await http.post(
                `/api/stack/r/${context.getRepoId()}`,
                { assetIds },
            )
            const { primaryId, ids } = response.data.stack

            showSuccessSnackBar(`${countedAssets(ids.length)} in the stack`)
            setStackSize(primaryId, ids.length)
            afterChange({ assetIds: ids, left: true, keptIds: [primaryId] })
        } catch (error) {
            showErrorSnackBar(
                `Error stacking assets: ${getHttpErrorMessage(error)}`,
            )
        }
    }

    /** Ends the Stacks of these assets. What they hid has no cell in the grid, so the search runs again */
    async function unstackAssets({ assetIds }) {
        try {
            const response = await http.delete(
                `/api/stack/r/${context.getRepoId()}`,
                { data: { assetIds } },
            )
            const { shown } = response.data

            reportDone(
                shown,
                shown > 0
                    ? `${numberOfAssets(shown)} no longer hidden in a stack`
                    : "No assets are in a stack",
            )
            afterChange({ left: true })
        } catch (error) {
            showErrorSnackBar(
                `Error unstacking assets: ${getHttpErrorMessage(error)}`,
            )
        }
    }

    return {
        reportBatchOp,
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
        giveFieldValue,
        stackAssets,
        unstackAssets,
    }
}
