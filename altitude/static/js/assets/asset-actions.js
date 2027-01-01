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

function countedAssets(count) {
    if (count === 0) {
        return "No assets"
    }
    return count === 1 ? "Asset" : `${count} assets`
}

function withoutLeft(assetIds, leftIds) {
    const left = new Set(leftIds)
    return assetIds.filter((assetId) => !left.has(assetId))
}

const moved = (assets, name) =>
    `${assets} moved to ${name ? `folder "${name}"` : "the root folder"}`
const recycled = (assets) => `${assets} moved to Trash`
const purged = (assets) => `${assets} permanently deleted`
const removedFromAlbum = (assets, name) =>
    `${assets} removed from album "${name}"`
const removedFromLocation = (assets, name) =>
    `${assets} removed from Location "${name}"`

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

function reportDone(count, message, action) {
    if (count > 0) {
        showSuccessSnackBar(message, action)
    } else {
        showWarningSnackBar(message, action)
    }
}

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

const leftInTrash = (count) =>
    count > 0 && `${count} skipped because identical assets already exist`

const leftExternal = (op, count) => {
    if (!(count > 0)) {
        return false
    }
    const verb = op === batchOps.recycle ? "moved to Trash" : "moved"
    return count === 1
        ? `one asset is in an External folder and cannot be ${verb}`
        : `${count} assets are in External folders and cannot be ${verb}`
}

export function reportOnlyExternal(op, count) {
    const verb = op === batchOps.recycle ? "moved to Trash" : "moved"
    showWarningSnackBar(
        String(count) === "1"
            ? `This asset cannot be ${verb} because it belongs to an External folder.`
            : `These ${count} assets cannot be ${verb} because they belong to External folders.`,
    )
}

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
    [batchOps.setDate]: ({ taken }, action) =>
        reportDone(
            taken,
            taken > 0
                ? `Date Taken set on ${numberOfAssets(taken)}`
                : "No assets changed. They already have this Date Taken.",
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
    function reportBatchOp(detail) {
        batchOpReports[detail.op](detail, undoAction(detail.undo))
    }

    function setMovePending(assetIds, isPending) {
        for (const assetId of assetIds) {
            for (const cellEl of cellsOf(assetId)) {
                cellEl.classList.toggle("move-pending", isPending)
            }
        }
    }

    function moveLeavesView(folderPath) {
        if (Alpine.store(Const.state.currentView).isTrashBinView()) {
            return true
        }

        const { folderId } = Alpine.store(
            Const.state.searchParams,
        ).shownParams()

        return Boolean(folderId) && !folderPath.includes(folderId)
    }

    function recordDestination(folderId, taken) {
        if (taken > 0) {
            recordRecentDestination(context.getRepoId(), folderId)
        }
    }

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

        if (taken > 0) {
            setFolderOf(assetIds, folderPath.at(-1))
        }

        afterChange({ assetIds, left: moveLeavesView(folderPath) })
    }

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
            setMovePending(assetIds, false)
        }
    }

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

    function reportAddedToAlbum(
        { albumId, added, name, created, undo },
        afterUndo,
    ) {
        const label = name ?? albumName(albumId)

        if (added === 0 && !created) {
            showWarningSnackBar(`Already in album "${label}"`)
            return
        }

        reportDone(
            added,
            `${countedAssets(added)} added to album "${label}"`,
            undoAction(undo, afterUndo),
        )
    }

    function assetsAddedToAlbum(detail) {
        reportAddedToAlbum(detail)
        afterChange({
            assetIds: detail.assetIds,
            search: detail.search,
            only: ALBUMS,
        })
    }

    async function putAssetsInAlbum(payload) {
        try {
            const response = await http.put(
                `/api/album/r/${context.getRepoId()}/assets`,
                payload,
            )
            return response.data
        } catch (error) {
            showErrorSnackBar(
                `Error adding assets to album: ${getHttpErrorMessage(error)}`,
            )
            return null
        }
    }

    async function addAssetsToAlbum({ albumId, assetIds }) {
        const answer = await putAssetsInAlbum({ albumId, assetIds })
        if (answer) {
            assetsAddedToAlbum({ albumId, assetIds, ...answer })
        }
    }

    function reportRemovedFromAlbum({ name, removed, undo }, afterUndo) {
        reportDone(
            removed,
            removedFromAlbum(countedAssets(removed), name),
            undoAction(undo, afterUndo),
        )
    }

    async function deleteAssetsFromAlbum(payload) {
        try {
            const response = await http.delete(
                `/api/album/r/${context.getRepoId()}/assets`,
                { data: payload },
            )
            return response.data
        } catch (error) {
            showErrorSnackBar(
                `Error removing assets from album: ${getHttpErrorMessage(error)}`,
            )
            return null
        }
    }

    async function removeAssetsFromAlbum({ albumId, assetIds }) {
        const answer = await deleteAssetsFromAlbum({ albumId, assetIds })
        if (answer) {
            reportRemovedFromAlbum({ ...answer, name: albumName(albumId) })
            afterChange({ assetIds, left: true, only: ALBUMS })
        }
    }

    function locationName(locationId) {
        return (
            document.getElementById(`locationName-${locationId}`)
                ?.textContent ?? "location"
        )
    }

    function reportSetLocation(
        { locationId, set, replaced, name, categoryId, created, adopted, undo },
        afterUndo,
    ) {
        const label = name ?? locationName(locationId)

        if (set === 0 && !created && !adopted) {
            showWarningSnackBar(`Already in Location "${label}"`)
            return
        }

        const more = []
        if (replaced > 0) {
            more.push(`${set === 1 ? "It" : replaced} had another Location.`)
        }
        if (adopted) {
            const kept = categoryId ? "pin and Category" : "pin"
            more.push(`“${label}” keeps its own ${kept}.`)
        }

        const message = `${countedAssets(set)} set to Location "${label}"`
        reportDone(
            set,
            more.length > 0 ? `${message}. ${more.join(" ")}` : message,
            undoAction(undo, afterUndo),
        )
    }

    function reportClearedLocation({ cleared, undo }) {
        reportDone(
            cleared,
            cleared > 0
                ? `Location cleared on ${numberOfAssets(cleared)}`
                : "No assets changed. None of them has a Location.",
            undoAction(undo),
        )
    }

    function assetsSetToLocation(detail) {
        const searchParams = Alpine.store(Const.state.searchParams)

        if ("cleared" in detail) {
            reportClearedLocation(detail)
        } else {
            reportSetLocation(detail)
        }
        afterChange({
            assetIds: detail.assetIds,
            search: detail.search,
            left: searchParams.leavesShownLocations(detail.locationId),
            regrouped: searchParams.isGroupedByLocation(),
            only: LOCATIONS,
        })
    }

    async function putAssetsLocation({ locationId, assetIds, alone }) {
        try {
            const response = await http.put(
                `/api/location/r/${context.getRepoId()}/assets`,
                { locationId, assetIds, alone },
            )
            return response.data
        } catch (error) {
            showErrorSnackBar(
                `Error setting the Location of assets: ${getHttpErrorMessage(error)}`,
            )
            return null
        }
    }

    async function setAssetsLocation({ locationId, assetIds }) {
        const answer = await putAssetsLocation({ locationId, assetIds })
        if (answer) {
            assetsSetToLocation({ locationId, assetIds, ...answer })
        }
    }

    function reportRemovedFromLocation({ name, removed, undo }, afterUndo) {
        reportDone(
            removed,
            removedFromLocation(countedAssets(removed), name),
            undoAction(undo, afterUndo),
        )
    }

    async function deleteAssetsFromLocation(payload) {
        try {
            const response = await http.delete(
                `/api/location/r/${context.getRepoId()}/assets`,
                { data: payload },
            )
            return response.data
        } catch (error) {
            showErrorSnackBar(
                `Error removing assets from a Location: ${getHttpErrorMessage(error)}`,
            )
            return null
        }
    }

    async function removeAssetsFromLocation({ locationId, assetIds }) {
        const answer = await deleteAssetsFromLocation({ locationId, assetIds })
        if (answer) {
            reportRemovedFromLocation({
                ...answer,
                name: locationName(locationId),
            })
            afterChange({ assetIds, left: true, only: LOCATIONS })
        }
    }

    function reportDateTaken({ changed, undo }, afterUndo) {
        reportDone(
            changed,
            changed > 0
                ? "Date Taken set"
                : "No assets changed. The Date Taken is already set to this.",
            undoAction(undo, afterUndo),
        )
    }

    async function putDateTaken({ assetId, ...taken }) {
        try {
            const response = await http.put(
                `/api/asset/r/${context.getRepoId()}/date-taken/${assetId}`,
                taken,
                { timeout: Const.http.requestTimeoutMs },
            )
            return response.data
        } catch (error) {
            showErrorSnackBar(
                `Error setting the Date Taken: ${getHttpErrorMessage(error)}`,
            )
            return null
        }
    }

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
        putAssetsInAlbum,
        addAssetsToAlbum,
        reportAddedToAlbum,
        assetsAddedToAlbum,
        deleteAssetsFromAlbum,
        reportRemovedFromAlbum,
        removeAssetsFromAlbum,
        putAssetsLocation,
        setAssetsLocation,
        reportSetLocation,
        assetsSetToLocation,
        deleteAssetsFromLocation,
        reportRemovedFromLocation,
        removeAssetsFromLocation,
        reportDateTaken,
        putDateTaken,
        giveFieldValue,
        stackAssets,
        unstackAssets,
    }
}
