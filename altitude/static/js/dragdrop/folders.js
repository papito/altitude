import { Const } from "../constants.js"
import { suppressClickAfterRelease } from "../search-results/click-suppression.js"
import { dragged, dragMoveListener, dropzoneListeners } from "./helpers.js"

export function bindFolderDragDrop({ dispatch }) {
    interact("#rootFolderList .drag-drop").draggable({
        ignoreFrom: ".menu-ctrl, .expand-ctrl",
        inertia: true,
        autoScroll: {
            container: document.querySelector("#explorerPanelContent"),
        },

        listeners: {
            move: dragMoveListener,
            // Not at `end`: with inertia, interact.js fires it after the
            // browser's click, which would then act on the row.
            start: suppressClickAfterRelease,
            end: dragged,
        },
    })

    interact("#rootFolderList .dropzone").dropzone({
        accept: "#rootFolderList .drag-drop, #assets .drag-drop",
        overlap: "pointer",

        ...dropzoneListeners((event) => {
            const draggableElement = event.relatedTarget
            const dropzoneElement = event.target
            const movedFolderId = draggableElement.getAttribute(
                Const.attributes.folderId,
            )
            const movedAssetId = draggableElement.getAttribute(
                Const.attributes.assetId,
            )
            const newParentId = dropzoneElement.getAttribute(
                Const.attributes.folderId,
            )

            if (movedFolderId) {
                console.debug(`Moved folder ${movedFolderId} to ${newParentId}`)
                dispatch(Const.events.folderMoved, {
                    movedFolderId,
                    newParentId,
                })
            }

            if (movedAssetId) {
                console.debug(`Moved asset ${movedAssetId} to ${newParentId}`)
                dispatch(Const.events.assetMoved, {
                    assetId: movedAssetId,
                    folderId: newParentId,
                })
            }
        }),
    })
}
