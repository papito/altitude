import { Const } from "../constants.js"
import { dropzoneListeners } from "./helpers.js"

/**
 * Location rows accept a thumbnail; one among the selected carries the whole selection (`startBatchOp`
 * decides, called by the listener of the drop's event). A drop adds the assets to the Location without
 * moving them, so the grid stays as it is. Category rows hold no assets and take no drops; no row is
 * draggable.
 */
export function bindLocationDragDrop({ dispatch }) {
    interact("#locationList .dropzone").dropzone({
        accept: "#assets .drag-drop",
        overlap: "pointer",

        ...dropzoneListeners((event) => {
            const locationId = event.target.getAttribute(
                Const.attributes.locationId,
            )
            const assetId = event.relatedTarget.getAttribute(
                Const.attributes.assetId,
            )

            console.debug(`Adding asset ${assetId} to location ${locationId}`)
            dispatch(Const.events.assetAddedToLocation, {
                locationId,
                assetId,
            })
        }),
    })
}
