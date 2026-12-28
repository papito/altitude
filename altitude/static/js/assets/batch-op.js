import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { externalFolderIds } from "../common/folder-tree.js"
import { context } from "../context.js"
import { isExternalAsset } from "../search-results/cells.js"
import { isSearchOut } from "../search-results/search.js"
import { reportOnlyExternal } from "./asset-actions.js"
import { postForBatchOpDialog } from "./batch-op-dialog.js"

const selectedAssets = () => Alpine.store(Const.state.selectedAssets)
const searchParams = () => Alpine.store(Const.state.searchParams)

export function startBatchOp({ op, targetId, values, onPicked, droppedId }) {
    if (droppedId && !selectedAssets().contains(droppedId)) {
        onPicked([droppedId])
        return
    }

    if (selectedAssets().mayIncludeUnseen) {
        requestPickedBatchOpDialog(op, {
            values: { targetId, ...BESIDE_PICKED[op]?.(), ...values },
        })
        return
    }

    const externalAlone = LEAVES_EXTERNAL.includes(op) && onlyExternal()

    if (externalAlone) {
        reportOnlyExternal(op, externalAlone)
    } else if (selectedAssets().isAll) {
        requestBatchOpDialog({ op, targetId, values })
    } else {
        onPicked(selectedAssets().toArray())
    }
}

const LEAVES_EXTERNAL = [Const.batchOps.move, Const.batchOps.recycle]

const viewAndTriagedVals = () => ({
    ...context.viewVals(),
    ...context.triagedVals(),
})

const BESIDE_PICKED = {
    [Const.batchOps.move]: viewAndTriagedVals,
    [Const.batchOps.setLocation]: viewAndTriagedVals,
    [Const.batchOps.removeFromLocation]: () => ({
        targetId: searchParams().shownLocationId(),
    }),
}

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

export function requestBatchOpDialog({ op, targetId, values = {} }) {
    return openWhileOnShow((options) =>
        postForBatchOpDialog(
            op,
            {
                ...searchParams().shownParams(),
                targetId,
                ...values,
                exceptIds: selectedAssets().excludedIds().join(","),
            },
            options,
        ),
    )
}

export function requestPickedBatchOpDialog(op, { assetIds, values = {} } = {}) {
    return openWhileOnShow((options) =>
        postForBatchOpDialog(
            op,
            {
                ...values,
                assetIds: (assetIds ?? selectedAssets().toArray()).join(","),
            },
            options,
        ),
    )
}

export function requestPickedAssetsDialog(url, values = {}) {
    return openWhileOnShow((options) =>
        htmx.ajax("GET", url, { ...options, values }),
    )
}

async function openWhileOnShow(request) {
    const asked = onShow()
    const search = searchParams().shownParams()
    const dropListing = () => (selectedAssets().listing = null)
    let cameTooLate = false

    dropListing()
    await request({
        swap: "innerHTML",
        target: "#modalContent",
        isStale: () => {
            const now = onShow()
            return (
                Object.keys(asked).some((key) => now[key] !== asked[key]) ||
                isSearchOut()
            )
        },
        onStale: () => (cameTooLate = true),
        onOpen: dropListing,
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

function onShow() {
    const { isAll, isEmpty, mayIncludeUnseen } = selectedAssets()
    const assetIds = isAll
        ? selectedAssets().excludedIds()
        : selectedAssets().toArray()
    const pickedForm = mayIncludeUnseen ? "listed" : "picked"

    return {
        results: searchParams().shown,
        form: isAll ? "all" : isEmpty ? "none" : pickedForm,
        assetIds: assetIds.sort().join(","),
    }
}
