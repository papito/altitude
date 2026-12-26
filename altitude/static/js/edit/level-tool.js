import { levelStraighten } from "./adjust.js"

const LINE_ID = "levelLine"
const LAYER_ID = "cropLayer"

export function drawLevelLine(from, to) {
    const svgEl = document.getElementById(LINE_ID)
    const layerEl = document.getElementById(LAYER_ID)
    if (!svgEl || !layerEl) {
        return
    }
    const box = layerEl.getBoundingClientRect()
    svgEl.setAttribute("viewBox", `0 0 ${box.width} ${box.height}`)
    const lineEl = svgEl.querySelector("line")
    lineEl.setAttribute("x1", from.x - box.left)
    lineEl.setAttribute("y1", from.y - box.top)
    lineEl.setAttribute("x2", to.x - box.left)
    lineEl.setAttribute("y2", to.y - box.top)
    // An SVG element has no `hidden` property: setting it would do nothing
    svgEl.removeAttribute("hidden")
}

export function hideLevelLine() {
    document.getElementById(LINE_ID)?.setAttribute("hidden", "")
}

export function straightenFromLine(straighten, from, to) {
    return levelStraighten(straighten, to.x - from.x, to.y - from.y)
}
