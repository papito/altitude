import { Const } from "../constants.js"

export function markTriagedRow(nodeEl, controlsEl, term) {
    nodeEl.setAttribute(Const.attributes.isTriaged, "true")

    const textEl = document.createElement("span")
    textEl.className = "visually-hidden"
    textEl.textContent = `, ${term}`
    controlsEl.appendChild(textEl)
}
