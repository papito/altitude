import { Alpine } from "../lib/alpine.esm.min.js"
import { offeredBy } from "../common/field-list.js"
import { Const } from "../constants.js"
import {
    dragged,
    dragMoveListener,
    dropzoneListeners,
    setFixedPositionWhileDragging,
} from "./helpers.js"

const VALUES = "#fieldList .drag-drop"
const THUMBNAILS = "#assets .drag-drop"

/**
 * A thumbnail dropped on a value of the Fields tab gets it, and so does one that the value is dropped on. Both are one event, for
 * the whole Selection where the asset is in it (`startBatchOp` decides). A field whose values are typed takes a thumbnail too,
 * and its dialog asks for the value.
 */
export function bindFieldDragDrop({ dispatch }) {
    const give = (offered, thumbnailEl) =>
        dispatch(Const.events.fieldValueDropped, {
            ...offered,
            assetId: thumbnailEl.getAttribute(Const.attributes.assetId),
        })
    // What the value being dragged was at the start: its row can go meanwhile, and then the server refuses it
    let lifted = null

    interact("#fieldList .dropzone").dropzone({
        accept: THUMBNAILS,
        overlap: "pointer",
        ...dropzoneListeners((event) =>
            give(offeredBy(event.target), event.relatedTarget),
        ),
    })

    interact(VALUES).draggable({
        inertia: true,
        autoScroll: {
            container: document.querySelector("#explorerPanelContent"),
        },
        listeners: {
            start: (event) => {
                lifted = offeredBy(event.target)
                setFixedPositionWhileDragging(event)
                event.target.classList.add("lifted")
            },
            move: dragMoveListener,
            end: (event) => {
                event.target.classList.remove("lifted")
                dragged(event)
            },
        },
    })

    const listeners = dropzoneListeners((event) => {
        markSelection(false)
        give(lifted, event.target)
    })

    // The thumbnails are draggable too (assets.js), and `interact` answers the same object for the same selector
    interact(THUMBNAILS).dropzone({
        accept: VALUES,
        overlap: "pointer",
        ...listeners,
        ondragenter: (event) => {
            listeners.ondragenter(event)
            markSelection(
                Alpine.store(Const.state.selectedAssets).contains(
                    event.target.getAttribute(Const.attributes.assetId),
                ),
            )
        },
        ondragleave: (event) => {
            listeners.ondragleave(event)
            markSelection(false)
        },
    })
}

/** Shows that a value over one selected thumbnail is for all of them */
function markSelection(isMarked) {
    document.getElementById("assets")?.classList.toggle("takes-value", isMarked)
}
