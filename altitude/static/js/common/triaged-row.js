/**
 * The marker of a Triaged folder's or a Triaged Location's row in the explorer lists. The node
 * carries `Const.attributes.isTriaged`, by which `htmx/folders.css` and `htmx/locations.css` color
 * the row's icon with Triage's accent, and the row ends with the glossary's term as visually hidden
 * text, since the color alone says nothing to a screen reader. The text is a sibling of the name,
 * never inside it: dialogs and snackbars read the name element's text.
 */
import { Const } from "../constants.js"

/** `term` is the glossary's: "Triaged folder", "Triaged Location" or "Triaged Category" */
export function markTriagedRow(nodeEl, controlsEl, term) {
    nodeEl.setAttribute(Const.attributes.isTriaged, "true")

    const textEl = document.createElement("span")
    textEl.className = "visually-hidden"
    textEl.textContent = `, ${term}`
    controlsEl.appendChild(textEl)
}
