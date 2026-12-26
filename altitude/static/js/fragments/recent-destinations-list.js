import { readRecentDestinations } from "../assets/recent-destinations.js"
import { Const } from "../constants.js"
import { context } from "../context.js"
import { folderOf, pathTo, wordsOf } from "./folders-on-show.js"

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
        chipEl.setAttribute(Const.attributes.isTriaged, "true")
    }

    return chipEl
}
