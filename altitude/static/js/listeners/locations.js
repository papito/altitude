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
                const kept = event.detail.categoryId
                    ? "It kept its pin and Category."
                    : "It kept its pin and stays at the top level."
                showSuccessSnackBar(
                    `Triaged Location "${event.detail.name}" already existed and is now in Browse. ${kept}`,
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
                    `Triaged Category "${event.detail.name}" already existed and is now in Browse`,
                )
            }
        },
    )

    document.body.addEventListener(Const.events.locationRenamed, async () => {
        await reloadLocationList(repoId())
    })

    document.body.addEventListener(Const.events.locationMoved, async () => {
        await reloadLocationList(repoId())
    })

    document.body.addEventListener(
        Const.events.locationDeleted,
        async (event) => {
            // Capture the name before the list is rebuilt
            const id = event.detail.id
            const name = locationName(id)

            // Its assets may now be in no Location, one of the Triage summary's counts and a TODO
            // row's badge; which assets were in it is not known here, so every loaded cell's row is
            // read again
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

            if (selectedAssets().contains(assetId)) {
                app.dispatch(Const.events.batchAssetsAddedToLocation, {
                    locationId,
                })
                return
            }

            app.assetActions.addAssetsToLocation({
                locationId,
                assetIds: [assetId],
            })
        },
    )

    document.body.addEventListener(
        Const.events.batchAssetsAddedToLocation,
        (event) => {
            const { locationId } = event.detail

            startBatchOp({
                op: Const.batchOps.addToLocation,
                targetId: locationId,
                onPicked: (assetIds) =>
                    app.assetActions.addAssetsToLocation({
                        locationId,
                        assetIds,
                    }),
            })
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
    // Over a whole search it names none, so every loaded cell's TODO row is read again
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
