import { Alpine } from "../lib/alpine.esm.min.js"
import { LOCATIONS } from "../assets/after-change.js"
import { requestPickedAssetsDialog, startBatchOp } from "../assets/batch-op.js"
import { Const } from "../constants.js"
import {
    expandLocationCategory,
    reloadLocationList,
} from "../common/location-list.js"
import { showSuccessSnackBar } from "../common/snackbar.js"
import { reloadLocationRows } from "../search-results/location-rows.js"
import { runSearch } from "../search-results/search.js"

export function registerLocationListeners(app) {
    const repoId = () => app.context.getRepoId()

    document.body.addEventListener(
        Const.events.locationAdded,
        async (event) => {
            await reloadLocationList(repoId())
            expandLocationCategory(event.detail?.categoryId)

            if (event.detail?.adopted) {
                const name = `“${event.detail.name}”`
                showSuccessSnackBar(
                    event.detail.categoryId
                        ? `${name} is now in Browse with the same pin and Category.`
                        : `${name} is now in Browse at the top level, with the same pin.`,
                )
            }
        },
    )

    document.body.addEventListener(
        Const.events.categoryAdded,
        async (event) => {
            await reloadLocationList(repoId())

            if (event.detail?.adopted) {
                showSuccessSnackBar(
                    `“${event.detail.name}” is now available in Browse.`,
                )
            }
        },
    )

    document.body.addEventListener(Const.events.locationRenamed, async () => {
        reloadLocationRows()
        await reloadLocationList(repoId())
    })

    document.body.addEventListener(Const.events.locationMoved, async () => {
        reloadLocationRows()
        await reloadLocationList(repoId())
    })

    document.body.addEventListener(
        Const.events.locationDeleted,
        async (event) => {
            const id = event.detail.id
            const name = locationName(id)

            app.afterChange({ only: LOCATIONS })

            await reloadLocationList(repoId())
            showSuccessSnackBar(
                `"${name}" deleted`,
                app.undoAction(event.detail.undo),
            )

            const searchParams = Alpine.store(Const.state.searchParams)
            if (searchParams.names("locationId", id)) {
                searchParams.replaceId("locationId", id, null)
                runSearch()
            }
        },
    )

    document.body.addEventListener(Const.events.assetSetToLocation, (event) => {
        const { locationId, assetId } = event.detail

        startBatchOp({
            op: Const.batchOps.setLocation,
            targetId: locationId,
            droppedId: assetId,
            onPicked: (assetIds) =>
                app.assetActions.setAssetsLocation({
                    locationId,
                    assetIds,
                }),
        })
    })

    document.body.addEventListener(
        Const.events.batchAssetsRemovedFromLocation,
        () => {
            startBatchOp({
                op: Const.batchOps.removeFromLocation,
                onPicked: (assetIds) =>
                    app.assetActions.removeAssetsFromLocation({
                        locationId: Alpine.store(
                            Const.state.searchParams,
                        ).shownLocationId(),
                        assetIds,
                    }),
            })
        },
    )

    document.body.addEventListener(
        Const.events.batchSetLocationRequested,
        () => {
            startBatchOp({
                op: Const.batchOps.setLocation,
                onPicked: () =>
                    requestPickedAssetsDialog(
                        `/htmx/location/r/${repoId()}/dialogs/set-location`,
                        {
                            ...app.context.viewVals(),
                            ...app.context.triagedVals(),
                        },
                    ),
            })
        },
    )

    document.body.addEventListener(
        Const.events.assetsSetToLocation,
        async (event) => {
            const { categoryId, created, adopted } = event.detail
            app.assetActions.assetsSetToLocation(event.detail)

            if (created || adopted) {
                await reloadLocationList(repoId())
                expandLocationCategory(categoryId)
            }
        },
    )
}

function locationName(id) {
    return document.getElementById(`locationName-${id}`)?.textContent ?? id
}
