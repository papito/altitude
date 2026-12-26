import { Const } from "../constants.js"
import { suppressClickAfterRelease } from "../search-results/click-suppression.js"
import {
    dragged,
    dragMoveListener,
    dropzoneListeners,
    setFixedPositionWhileDragging,
} from "./helpers.js"

export function bindPeopleDragDrop({ dispatch }) {
    interact("#people .drag-drop, #person .drag-drop").draggable({
        inertia: true,
        autoScroll: {
            container: document.querySelector("#explorerPanelContent"),
        },

        listeners: {
            move: dragMoveListener,
            start: (event) => {
                event.interactable.draggable({
                    autoScroll: {
                        container:
                            event.target.closest(".pane .list") ??
                            document.querySelector("#explorerPanelContent"),
                    },
                })
                setFixedPositionWhileDragging(event)

                // Not at `end`: with inertia, interact.js fires it after the
                // browser's click, which would then act on the tile.
                suppressClickAfterRelease()
            },
            end: dragged,
        },
    })

    interact("#people .dropzone, #person.dropzone").dropzone({
        accept: "#person .drag-drop, #people .drag-drop",
        overlap: 0.75,

        ...dropzoneListeners((event) => {
            const mergeSourceId = event.relatedTarget.getAttribute(
                Const.attributes.personId,
            )
            const mergeDestId = event.target.getAttribute(
                Const.attributes.personId,
            )

            console.debug(`Merging ${mergeSourceId} into ${mergeDestId}`)
            dispatch(Const.events.confirmPersonMerge, {
                mergeSourceId,
                mergeDestId,
            })
        }),
    })
}
