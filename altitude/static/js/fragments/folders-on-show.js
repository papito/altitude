/**
 * Which folders the tree of the Move to folder dialog (`move-to-folder.js`) has on show: its branches, which open and close, and
 * the filter box over it, whose text narrows it to what `createFolderFilter` answers (`common/folder-filter.js`).
 *
 * A branch opens one level and closes with every branch below it, as the explorer's does (`models/folder.js`). Under a filter it
 * opens to the folders that `whole` and `shown` name.
 *
 * Each change of the text draws the tree anew, from its top. A branch the user opened or closed does not stay so: closed, it
 * could hide what is typed for, and open, it would push the matches apart. With nothing typed the tree is as the dialog opens
 * with it, every branch closed but those down to the row of a new folder.
 *
 * Kept on show whatever is typed are the folder chosen in the tree and the one a new folder is to go in. Not the folder of a Recent
 * destination chosen above the box: that is highlighted in its own list, which the filter leaves as it is
 * (`recent-destinations-list.js`), and its row in the tree would say nothing of the choice. A choice draws nothing, and the
 * folders kept are only added to until the text changes, so no row leaves from under the pointer, and a branch closed over one
 * has it again as it opens.
 */
import { createFolderFilter } from "../common/folder-filter.js"
import { getActiveTrapContainer } from "../common/modal.js"
import { announcePolitely } from "../common/snackbar.js"
import { Const } from "../constants.js"

export const FOLDER = `[${Const.attributes.folderId}]`
export const EXPAND_CTRL = "button[aria-expanded]"

/** How long typing pauses before a screen reader is told how many folders match */
const ANNOUNCE_DELAY_MS = 1000

const NO_MATCH = "No folders match"

/**
 * Binds the filter box `filterEl`, and answers what opens and closes the branches: `toggle`, the branch of the button it is given,
 * and `openDownTo`, every branch from the top down to that of the folder an element is in, which is on show then under any filter
 */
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

        // The filter can have left out one that is not chosen in the tree, with folders above it, and a branch open already shows
        // what it was opened with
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
        // Blanks alone are nothing typed, and leave the branches the user opened as they are
        if (found === unfiltered && drawn === unfiltered) {
            return
        }

        // The dialog is centered in the window, so a tree as tall as each list would move the box under what is typed. It keeps
        // the height it has until the text is cleared
        treeEl.style.setProperty(
            "--held-height",
            found === unfiltered ? "" : getComputedStyle(treeEl).height,
        )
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

/** The tree's nodes from the root folder's down to that of the folder `el` is in, or is */
export function pathTo(el) {
    const path = []
    let folderEl = el.closest(FOLDER)
    while (folderEl) {
        path.unshift(folderEl)
        folderEl = folderEl.parentElement.closest(FOLDER)
    }

    return path
}

/** The tree's node of the folder whose ID is `id`, null where the tree does not have it */
export function folderOf(treeEl, id) {
    return treeEl.querySelector(
        `[${Const.attributes.folderId}="${CSS.escape(id)}"]`,
    )
}

/**
 * What the last folder of a `path` from the root folder's is called, or the new one `newName` in it, and the names of those
 * `above` it, each followed by a " / ". The root folder is "/" in the tree alone, and above another it goes without saying.
 */
export function wordsOf(path, newName) {
    const [, ...names] = path.map(
        (folderEl) => folderEl.querySelector(".name").textContent,
    )
    const name = newName ?? names.pop() ?? "The root folder"

    return { above: names.map((above) => `${above} / `).join(""), name }
}

function idOf(folderEl) {
    return folderEl.dataset.folderId
}

/**
 * Writes the name with the `part` that matches what is typed marked, where one does, as text, since a name can hold markup. A name
 * marked already has the text of its nodes changed and gets no new ones: those of thousands of names would be styled anew with
 * each letter.
 */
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
    const [before, markEl, after] = nameEl.childNodes
    before.data = name.slice(0, part.start)
    markEl.firstChild.data = name.slice(part.start, part.end)
    after.data = name.slice(part.end)
}

/** The tree's top, or as far down as its first match takes: not `scrollIntoView`, which goes sideways to it and moves the dialog */
function scrollToFirstMatch(treeEl) {
    treeEl.scrollTo(0, 0)
    const rowEl = treeEl.querySelector("mark")?.closest(".controls")
    if (rowEl) {
        // Where the rows end on screen, above the scrollbar of a tree that scrolls sideways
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

/** Not once the dialog of the tree has closed or given way to another, when the count says nothing of the page */
function announceIn(treeEl, message) {
    if (getActiveTrapContainer()?.contains(treeEl)) {
        announcePolitely(message)
    }
}

function close(ctrlEl) {
    const childrenEl = childrenOf(ctrlEl)
    // A click on a button does not focus it in every browser, and focus must not be left in what it hides
    if (childrenEl.contains(document.activeElement)) {
        ctrlEl.focus()
    }
    childrenEl.querySelectorAll(EXPAND_CTRL).forEach((el) => setOpen(el, false))
    setOpen(ctrlEl, false)
}

/** A folder's own branch button, none of a folder with nothing in it or of the root folder */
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
