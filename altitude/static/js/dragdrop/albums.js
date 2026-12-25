import { Const } from "../constants.js"
import { dropzoneListeners } from "./helpers.js"

/**
 * Album rows accept a thumbnail; one among the selected carries the whole selection (`startBatchOp`
 * decides, called by the listener of the drop's event). A drop adds the assets to the album without moving
 * them, so the grid stays as it is. Albums are not draggable: a flat list has nowhere to move.
 */
export function bindAlbumDragDrop({ dispatch }) {
    interact("#albumList .dropzone").dropzone({
        accept: "#assets .drag-drop",
        overlap: "pointer",

        ...dropzoneListeners((event) => {
            const albumId = event.target.getAttribute(Const.attributes.albumId)
            const assetId = event.relatedTarget.getAttribute(
                Const.attributes.assetId,
            )

            console.debug(`Adding asset ${assetId} to album ${albumId}`)
            dispatch(Const.events.assetAddedToAlbum, { albumId, assetId })
        }),
    })
}
