import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { suppressNextClick } from "../search-results/click-suppression.js"
import {
    dragged,
    dragMoveListener,
    dropzoneListeners,
    setFixedPositionWhileDragging,
} from "./helpers.js"

/**
 * Thumbnails drag into folders, albums, Locations, Custom fields and the trash; one among the selected drags the
 * whole selection (`startBatchOp` decides, called by the listener of the drop's event). `#trash` takes
 * drops only with `toTrash`: the account may recycle what the view shows.
 */

// The width of the dragged thumbnail's image, shrunk under the pointer
const GHOST_IMAGE_WIDTH_PX = 45

// The inline size each dragged image had before its drag, restored when the drag ends
const ghostImageInlineSizes = new WeakMap()

export function bindAssetDragDrop({ dispatch, toTrash }) {
    const assetDraggable = interact("#assets .drag-drop")

    // A Shift-drag is a box selection, whatever is held with it (box-selection.js), so no asset drag starts with Shift
    assetDraggable.actionChecker((pointer, event, action) =>
        pointer.shiftKey ? null : action,
    )

    assetDraggable.draggable({
        inertia: true,
        autoScroll: {
            container: document.querySelector("#explorerPanelContent"),
        },

        listeners: {
            move: dragMoveListener,
            start: onDragStart,
            end: onDragEnd,
        },
    })

    if (!toTrash) {
        return
    }

    interact("#trash").dropzone({
        accept: "#assets .drag-drop",
        overlap: "pointer",

        ...dropzoneListeners((event) => {
            const assetId = event.relatedTarget.getAttribute(
                Const.attributes.assetId,
            )

            console.debug(`Trashed asset ${assetId}`)
            dispatch(Const.events.assetTrashed, { assetId })
        }),
    })
}

function onDragStart(event) {
    const assetId = event.target.getAttribute(Const.attributes.assetId)

    const selectedAssetsStore = Alpine.store(Const.state.selectedAssets)

    setFixedPositionWhileDragging(event)

    let target = event.target
    let position = target.getBoundingClientRect()
    const imgElement = target.querySelector("img")

    const clone = target.cloneNode(true)
    clone.id = "dragCloneStandIn"
    // The stand-in lives on <body>, outside `#assets`, where the cell badges lose their pill styling
    // and would render as stray text
    clone
        .querySelectorAll(
            ".triage-marker, .no-date-marker, .external-badge, .stack-badge",
        )
        .forEach((markerEl) => markerEl.remove())
    clone.style.position = "fixed"
    clone.style.pointerEvents = "none"
    clone.style.left = `${position.left}px`
    clone.style.top = `${position.top}px`
    clone.style.width = `${position.width}px`
    clone.style.height = `${position.height}px`
    clone.style.opacity = "30%"
    document.body.appendChild(clone)

    // Both dimensions are set: lazy-images.js may have fixed the rendered size inline, and with only
    // the width set the ghost would be a sliver as tall as the thumbnail. The inline size is restored
    // on drag end.
    ghostImageInlineSizes.set(imgElement, {
        width: imgElement.style.width,
        height: imgElement.style.height,
    })
    imgElement.style.width = `${GHOST_IMAGE_WIDTH_PX}px`
    imgElement.style.height = "auto"

    // The ghost hangs centered below the pointer. `dragging` pads it, so its width is read after
    target.classList.add("dragging")
    target.style.top = `${event.clientY}px`
    target.style.left = `${event.clientX - target.offsetWidth / 2}px`

    if (!selectedAssetsStore.isEmpty && selectedAssetsStore.contains(assetId)) {
        const countBadge = document.createElement("div")
        target.appendChild(countBadge)

        // The badge covers the image
        const imgRect = imgElement.getBoundingClientRect()
        const targetRect = target.getBoundingClientRect()
        const offsetLeft = imgRect.left - targetRect.left
        const offsetTop = imgRect.top - targetRect.top

        countBadge.style.top = `${offsetTop}px`
        countBadge.style.left = `${offsetLeft}px`
        countBadge.style.width = `${imgRect.width}px`
        countBadge.style.height = `${imgRect.height}px`
        countBadge.className = "drag-count-badge"
        countBadge.textContent = selectedAssetsStore.shortLabel

        selectedAssetsStore.setDragging(true)

        target.style.opacity = "1"
        imgElement.style.opacity = "40%"
    }
}

function onDragEnd(event) {
    const target = event.target

    const imgElement = target.querySelector("img")

    imgElement.style.opacity = "1"

    const countBadge = target.querySelector(".drag-count-badge")
    if (countBadge) {
        countBadge.remove()
    }

    const clone = document.getElementById("dragCloneStandIn")
    if (clone) {
        clone.parentNode.removeChild(clone)
    }

    const inlineSize = ghostImageInlineSizes.get(imgElement)
    imgElement.style.width = inlineSize?.width ?? ""
    imgElement.style.height = inlineSize?.height ?? ""
    ghostImageInlineSizes.delete(imgElement)

    // Whatever the Selection is by now: an earlier action can have unpicked the dragged asset meanwhile
    Alpine.store(Const.state.selectedAssets).setDragging(false)

    target.classList.remove("dragging")

    // The browser fires a click after pointerup; it must not reach the thumbnail
    suppressNextClick()

    dragged(event)
}
