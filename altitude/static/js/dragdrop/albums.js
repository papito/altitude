import { Const } from "../constants.js"
import { dropzoneListeners } from "./helpers.js"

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
