import { createFolderFilter } from "../common/folder-filter.js"
import { getActiveTrapContainer } from "../common/modal.js"
import { announcePolitely } from "../common/snackbar.js"
import { Const } from "../constants.js"

export const FOLDER = `[${Const.attributes.folderId}]`
export const EXPAND_CTRL = "button[aria-expanded]"

const ANNOUNCE_DELAY_MS = 1000

const NO_MATCH = "No folders match"

export function bindFoldersOnShow({ treeEl, filterEl }) {
    const folders = [...treeEl.querySelectorAll(FOLDER)].map((folderEl) => {
        const nameEl = folderEl.querySelector(".name")
        return {
            id: idOf(folderEl),
            name: nameEl.textContent,
            parentId: folderEl.parentElement.closest(FOLDER)?.dataset.folderId,
            folderEl,
            nameEl,
            ctrlEl: ownExpandCtrl(folderEl),
        }
    })
    const filter = createFolderFilter(folders)
    const ids = new Set(folders.map(({ id }) => id))
    const unfiltered = {
        matches: new Map(),
        shown: ids,
        opened: new Set(),
        whole: ids,
    }
    const emptyEl = document.createElement("div")
    emptyEl.className = "empty"
    emptyEl.textContent = NO_MATCH

    const keptIds = new Set()
    let drawn = unfiltered
    let announceTimer = null

    const find = () => {
        treeEl
            .querySelectorAll(":checked, .pending")
            .forEach((el) => keptIds.add(idOf(el.closest(FOLDER))))

        return filter(filterEl.value, keptIds) ?? unfiltered
    }

    const open = (ctrlEl) => {
        const { shown, whole } = find()
        const isWhole = whole.has(idOf(ctrlEl.closest(FOLDER)))

        for (const folderEl of childrenOf(ctrlEl).children) {
            folderEl.hidden = !isWhole && !shown.has(idOf(folderEl))
        }
        setOpen(ctrlEl, true)
    }

    const openDownTo = (el) => {
        const path = pathTo(el)
        const folderEl = path.at(-1)
        keptIds.add(idOf(folderEl))

        for (const leftOutEl of path.filter(({ hidden }) => hidden)) {
            leftOutEl.hidden = false
            leftOutEl.classList.toggle("above", leftOutEl !== folderEl)
        }
        path.map(ownExpandCtrl)
            .filter((ctrlEl) => ctrlEl && !isBranchOpen(ctrlEl))
            .forEach(open)
    }

    const toggle = (ctrlEl) => {
        if (isBranchOpen(ctrlEl)) {
            close(ctrlEl)
        } else {
            open(ctrlEl)
        }
    }

    const draw = ({ matches, shown, opened }) => {
        for (const { id, name, folderEl, nameEl, ctrlEl } of folders) {
            folderEl.hidden = !shown.has(id)
            folderEl.classList.toggle(
                "above",
                opened.has(id) && !matches.has(id),
            )
            writeName(nameEl, name, matches.get(id))
            if (ctrlEl) {
                setOpen(ctrlEl, opened.has(id))
            }
        }
    }

    filterEl.addEventListener("input", () => {
        clearTimeout(announceTimer)
        keptIds.clear()
        const found = find()
        if (found === unfiltered && drawn === unfiltered) {
            return
        }

        draw(found)
        drawn = found
        emptyEl.remove()
        if (found === unfiltered) {
            treeEl.querySelectorAll(".pending").forEach(openDownTo)
        } else {
            if (found.matches.size === 0) {
                treeEl.append(emptyEl)
            }
            announceTimer = setTimeout(
                () => announceIn(treeEl, countOf(found.matches)),
                ANNOUNCE_DELAY_MS,
            )
        }
        scrollToFirstMatch(treeEl)
    })

    return { toggle, openDownTo }
}

export function pathTo(el) {
    const path = []
    let folderEl = el.closest(FOLDER)
    while (folderEl) {
        path.unshift(folderEl)
        folderEl = folderEl.parentElement.closest(FOLDER)
    }

    return path
}

export function folderOf(treeEl, id) {
    return treeEl.querySelector(
        `[${Const.attributes.folderId}="${CSS.escape(id)}"]`,
    )
}

export function wordsOf(path, newName) {
    const [, ...names] = path.map(
        (folderEl) => folderEl.querySelector(".name").textContent,
    )
    const name = newName ?? names.pop() ?? "The root folder"

    return {
        above: names.map((above) => above + Const.pathSeparator).join(""),
        name,
    }
}

function idOf(folderEl) {
    return folderEl.dataset.folderId
}

function writeName(nameEl, name, part) {
    const isMarked = nameEl.childElementCount > 0
    if (!part) {
        if (isMarked) {
            nameEl.textContent = name
        }
        return
    }

    if (!isMarked) {
        const newMarkEl = document.createElement("mark")
        newMarkEl.append("")
        nameEl.replaceChildren("", newMarkEl, "")
    }
    // New nodes would make the browser restyle thousands of names per letter
    const [before, markEl, after] = nameEl.childNodes
    before.data = name.slice(0, part.start)
    markEl.firstChild.data = name.slice(part.start, part.end)
    after.data = name.slice(part.end)
}

function scrollToFirstMatch(treeEl) {
    treeEl.scrollTo(0, 0)
    const rowEl = treeEl.querySelector("mark")?.closest(".controls")
    if (rowEl) {
        // `scrollIntoView` would also scroll sideways and move the dialog
        const bottom =
            treeEl.getBoundingClientRect().top +
            treeEl.clientTop +
            treeEl.clientHeight
        treeEl.scrollTop = rowEl.getBoundingClientRect().bottom - bottom
    }
}

function countOf(matches) {
    if (matches.size === 0) {
        return NO_MATCH
    }

    return matches.size === 1
        ? "1 folder matches"
        : `${matches.size} folders match`
}

function announceIn(treeEl, message) {
    if (getActiveTrapContainer()?.contains(treeEl)) {
        announcePolitely(message)
    }
}

function close(ctrlEl) {
    const childrenEl = childrenOf(ctrlEl)
    // Not every browser focuses a button on click, so the focus can still be in
    // the branch that is hidden here
    if (childrenEl.contains(document.activeElement)) {
        ctrlEl.focus()
    }
    childrenEl.querySelectorAll(EXPAND_CTRL).forEach((el) => setOpen(el, false))
    setOpen(ctrlEl, false)
}

function ownExpandCtrl(folderEl) {
    return folderEl.querySelector(`:scope > .controls > ${EXPAND_CTRL}`)
}

function childrenOf(ctrlEl) {
    return document.getElementById(ctrlEl.getAttribute("aria-controls"))
}

function isBranchOpen(ctrlEl) {
    return ctrlEl.getAttribute("aria-expanded") === "true"
}

function setOpen(ctrlEl, isOpen) {
    const iconEl = ctrlEl.querySelector(".folder-icon")

    ctrlEl.setAttribute("aria-expanded", String(isOpen))
    childrenOf(ctrlEl).hidden = !isOpen
    iconEl.classList.toggle("fa-folder-minus", isOpen)
    iconEl.classList.toggle("fa-folder-plus", !isOpen)
}
