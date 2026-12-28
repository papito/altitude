import { Alpine } from "../lib/alpine.esm.min.js"
import { offeredBy } from "../common/field-list.js"
import { Const } from "../constants.js"
import { suppressClickAfterRelease } from "../search-results/click-suppression.js"
import {
    dragged,
    dragMoveListener,
    dropzoneListeners,
    setFixedPositionWhileDragging,
} from "./helpers.js"

const VALUES = "#fieldList .drag-drop"
const THUMBNAILS = "#assets .drag-drop"

export function bindFieldDragDrop({ dispatch }) {
    const give = (offered, thumbnailEl) =>
        dispatch(Const.events.fieldValueDropped, {
            ...offered,
            assetId: thumbnailEl.getAttribute(Const.attributes.assetId),
        })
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

                // Not at `end`: with inertia, interact.js fires it after the
                // browser's click, which would then act on the value.
                suppressClickAfterRelease()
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

function markSelection(isMarked) {
    document.getElementById("assets")?.classList.toggle("takes-value", isMarked)
}
