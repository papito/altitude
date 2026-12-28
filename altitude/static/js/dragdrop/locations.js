import { Const } from "../constants.js"
import { dropzoneListeners } from "./helpers.js"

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

            console.debug(`Setting asset ${assetId} to location ${locationId}`)
            dispatch(Const.events.assetSetToLocation, {
                locationId,
                assetId,
            })
        }),
    })
}
