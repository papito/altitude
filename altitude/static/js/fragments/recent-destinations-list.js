/**
 * The Recent destinations in the Move to folder dialog (`move-to-folder.js`), in a list above its filter box: of the folders last
 * moved into from this browser (`assets/recent-destinations.js`), most recent first, those the dialog's tree has.
 *
 * Each is one more radio of the tree's group and submits the same ID, so of the two lists together one folder is chosen. The tree
 * does not go to a folder chosen here: this list highlights it, and is on show whatever the tree has open or the filter leaves.
 */
import { readRecentDestinations } from "../assets/recent-destinations.js"
import { Const } from "../constants.js"
import { context } from "../context.js"
import { folderOf, pathTo, wordsOf } from "./folders-on-show.js"

/** Puts the list above the filter box `filterEl`, and nothing where the tree has none of them */
export function listRecentDestinations({ treeEl, filterEl }) {
    const chipEls = readRecentDestinations(context.getRepoId())
        .map((folderId) => folderOf(treeEl, folderId))
        .filter(Boolean)
        .map(chipOf)
    if (chipEls.length === 0) {
        return
    }

    const labelEl = document.createElement("label")
    labelEl.textContent = "Recent"

    const listEl = document.createElement("div")
    listEl.className = "recents"
    listEl.setAttribute("role", "group")
    listEl.setAttribute("aria-label", "Recent destinations")
    listEl.append(...chipEls)

    const partEl = document.createElement("div")
    partEl.append(labelEl, listEl)
    filterEl.closest(".filter-row").before(partEl)
}

/**
 * A chip of the folder: its label in the tree, copied with the radio in it and the words that say a Triaged folder is one, and
 * worded as the Destination words the folder. Those above it have an element of their own, to be dimmed and cut first where there
 * is no room for all, and the title has the path whole. A Triaged folder has an icon too, whose color marks it in the tree.
 */
function chipOf(folderEl) {
    const { above, name } = wordsOf(pathTo(folderEl))
    const chipEl = folderEl.querySelector("label").cloneNode(true)
    const nameEl = chipEl.querySelector(".name")

    chipEl.title = above + name
    nameEl.textContent = name
    nameEl.dataset.name = name
    if (above) {
        const aboveEl = document.createElement("span")
        aboveEl.className = "folders-above"
        aboveEl.textContent = above
        nameEl.before(aboveEl)
    }
    if (folderEl.hasAttribute(Const.attributes.isTriaged)) {
        const iconEl = document.createElement("i")
        iconEl.className = "fas fa-folder"
        iconEl.setAttribute("aria-hidden", "true")
        chipEl.setAttribute(Const.attributes.isTriaged, "true")
        chipEl.prepend(iconEl)
    }

    return chipEl
}
