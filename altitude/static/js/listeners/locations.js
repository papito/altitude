import { Alpine } from "../lib/alpine.esm.min.js"
import { unselectAdded } from "../assets/asset-actions.js"
import { requestPickedAssetsDialog, startBatchOp } from "../assets/batch-op.js"
import { Const } from "../constants.js"
import {
    expandLocationCategory,
    focusAddLocationControlIfFocusLost,
    reloadLocationList,
} from "../common/location-list.js"
import { showSuccessSnackBar } from "../common/snackbar.js"
import { reloadLocationRows } from "../search-results/location-rows.js"
import { runSearch } from "../search-results/search.js"

/**
 * A single-asset drop escalates to a batch when that asset is in the Selection. A list reload
 * restores the expanded categories; an add also reveals the new Location's category, while a move
 * leaves a collapsed category collapsed.
 */
export function registerLocationListeners(app) {
    const selectedAssets = () => Alpine.store(Const.state.selectedAssets)
    const repoId = () => app.context.getRepoId()

    document.body.addEventListener(
        Const.events.locationAdded,
        async (event) => {
            await reloadLocationList(repoId())
            // The server names the category in the success detail (null at the top level)
            expandLocationCategory(event.detail?.categoryId)
            // The first Location hides the empty-state button that opened the dialog
            focusAddLocationControlIfFocusLost()

            // In Browse, a name a Triaged Location holds adds nothing: that Location enters Browse
            // instead, where it was, so the pin and the Category the form asked for are dropped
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

            // As a Location's add: a triaged Category of the name enters Browse instead
            if (event.detail?.adopted) {
                showSuccessSnackBar(
                    `“${event.detail.name}” is now available in Browse.`,
                )
            }
        },
    )

    // Which cells name the Location or Category is not known here, so every loaded cell's Location
    // row is read again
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
            // Capture the name before the list is rebuilt
            const id = event.detail.id
            const name = locationName(id)

            // Its assets lose it, and may now be in no Location, one of the Triage summary's counts and
            // a TODO row's badge; which assets were in it is not known here, so every loaded cell's
            // rows are read again
            reloadLocationRows()
            app.reloadTriage()

            await reloadLocationList(repoId())
            // Deleting the last row hides the top button the dialog returned focus to
            focusAddLocationControlIfFocusLost()
            showSuccessSnackBar(`"${name}" deleted`)

            // The search goes on without the deleted Location, keeping its other filters
            const searchParams = Alpine.store(Const.state.searchParams)
            if (searchParams.names("locationId", id)) {
                searchParams.replaceId("locationId", id, null)
                runSearch()
            }
        },
    )

    document.body.addEventListener(
        Const.events.assetAddedToLocation,
        (event) => {
            const { locationId, assetId } = event.detail
            const add = (assetIds) =>
                app.assetActions.addAssetsToLocation({ locationId, assetIds })

            if (selectedAssets().contains(assetId)) {
                startBatchOp({
                    op: Const.batchOps.addToLocation,
                    targetId: locationId,
                    onPicked: add,
                })
                return
            }

            add([assetId])
        },
    )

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

    // The dialog of picked assets has its selection field filled when it is hydrated
    // (fragments/add-to-location.js). It offers the Triaged Locations where triaged assets are in scope
    document.body.addEventListener(
        Const.events.batchAddToLocationRequested,
        () => {
            startBatchOp({
                op: Const.batchOps.addToLocation,
                onPicked: () =>
                    requestPickedAssetsDialog(
                        `/htmx/location/r/${repoId()}/dialogs/add-to-location`,
                        app.context.triagedVals(),
                    ),
            })
        },
    )

    // What the dialog added: `added` is the server's count, and `assetIds` the picked assets it was of.
    // Over a whole search it names none, so every loaded cell's rows are read again
    document.body.addEventListener(
        Const.events.assetsAddedToLocation,
        (event) => {
            app.assetActions.reportAddedToLocation(event.detail)
            unselectAdded(event.detail)
            app.reloadLocationCounts({ assetIds: event.detail.assetIds })
        },
    )
}

/** Falls back to the ID when the Locations tab is not shown */
function locationName(id) {
    return document.getElementById(`locationName-${id}`)?.textContent ?? id
}
