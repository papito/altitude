import { Const } from "../constants.js"

export const LAYER_ID = "faceHighlights"

export const FRAME_TIME_TOLERANCE_MS = 100

export function createFaceHighlights() {
    function layerEl() {
        return document.getElementById(LAYER_ID)
    }

    function show({ faces, selectedFaceId }) {
        layerEl()?.replaceChildren(
            ...faces.flatMap((face, index) =>
                highlightOf({ face, index, selectedFaceId }),
            ),
        )
    }

    function clear() {
        layerEl()?.replaceChildren()
    }

    return { show, clear }
}

function highlightOf({ face, index, selectedFaceId }) {
    const anchorName = `--face-highlight-${index}`
    const selected = face.faceId === selectedFaceId
    const name = face.hidden ? `${face.name}, hidden` : face.name

    const boxEl = document.createElement("button")
    boxEl.type = "button"
    boxEl.className = "face-highlight"
    boxEl.setAttribute(Const.attributes.faceId, face.faceId)
    boxEl.setAttribute("aria-pressed", String(selected))
    boxEl.setAttribute("aria-label", name)
    boxEl.style.setProperty("--face-x", face.box.x)
    boxEl.style.setProperty("--face-y", face.box.y)
    boxEl.style.setProperty("--face-width", face.box.width)
    boxEl.style.setProperty("--face-height", face.box.height)
    boxEl.style.setProperty("anchor-name", anchorName)

    const badgeEl = document.createElement("span")
    badgeEl.className = "face-highlight-badge"
    badgeEl.style.setProperty("position-anchor", anchorName)
    badgeEl.append(face.name)
    if (face.hidden) {
        const markEl = document.createElement("span")
        markEl.className = "hidden-mark"
        markEl.textContent = "Hidden"
        badgeEl.append(" ", markEl)
    }

    return [boxEl, badgeEl]
}
