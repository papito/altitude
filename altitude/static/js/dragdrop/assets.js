import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { suppressNextClick } from "../search-results/click-suppression.js"
import {
    dragged,
    dragMoveListener,
    dropzoneListeners,
    setFixedPositionWhileDragging,
} from "./helpers.js"

const GHOST_IMAGE_WIDTH_PX = 45

const ghostImageInlineSizes = new WeakMap()

export function bindAssetDragDrop({ dispatch, toTrash }) {
    const assetDraggable = interact("#assets .drag-drop")

    assetDraggable.actionChecker((pointer, event, action) =>
        pointer.shiftKey ||
        pointer.ctrlKey ||
        pointer.metaKey ||
        Alpine.store(Const.state.currentView).isTrashBinView()
            ? null
            : action,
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

    ghostImageInlineSizes.set(imgElement, {
        width: imgElement.style.width,
        height: imgElement.style.height,
    })
    imgElement.style.width = `${GHOST_IMAGE_WIDTH_PX}px`
    imgElement.style.height = "auto"

    target.classList.add("dragging")
    target.style.top = `${event.clientY}px`
    target.style.left = `${event.clientX - target.offsetWidth / 2}px`

    if (!selectedAssetsStore.isEmpty && selectedAssetsStore.contains(assetId)) {
        const countBadge = document.createElement("div")
        target.appendChild(countBadge)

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

    Alpine.store(Const.state.selectedAssets).setDragging(false)

    target.classList.remove("dragging")

    suppressNextClick()

    dragged(event)
}
