import { Const } from "../constants.js"
import { dialogSubject } from "./dialog-subject.js"

const FOLDER = `[${Const.attributes.folderId}]`
const EXPAND_CTRL = "button[aria-expanded]"
const NAME = 'input[type="radio"]'

/**
 * The Move to folder dialog, for picked assets or over a whole search, which has no tree where it matches nothing to move. A
 * branch of the tree opens one level by its button and closes with every branch below it, as the explorer's does
 * (`models/folder.js`). The chosen folder, still chosen once a branch is closed over it, is written into the Destination and
 * enables Move.
 *
 * The keys between the names are the browser's, but of them all Tab stops at the chosen one alone, and can pass every name by
 * while a closed branch hides that one. So up and down on a branch's button lead to a name, which they focus and do not choose.
 *
 * The success detail says what is moved (`dialogSubject`) and where: the IDs of the folders from the root folder's down to the
 * chosen one's (`folderPath`), off the dialog's own tree, since the explorer's is not rendered under another explorer tab.
 * Whether the cells leave the grid is the page's to decide by that path once the move is done (`assetsMoved`,
 * `assets/asset-actions.js`): the dialog can be closed and other results land before then. What the folder is called is the
 * server's to add to the detail: the root folder has no name to say.
 */
export function hydrateMoveToFolderFragment({ fragmentEl }) {
    const moved = dialogSubject(fragmentEl)

    const treeEl = fragmentEl.querySelector('[role="radiogroup"]')
    if (!treeEl) {
        return
    }

    const destinationEl = fragmentEl.querySelector("output")
    const moveEl = fragmentEl.querySelector('[type="submit"]')

    const choose = (inputEl) => {
        const path = pathTo(inputEl)

        writeDestination(destinationEl, path)
        fragmentEl.dataset.appSuccessDetail = JSON.stringify({
            ...moved,
            folderPath: path.map((folderEl) => folderEl.dataset.folderId),
        })

        // While a submit is out the buttons are htmx's, which disables them and then enables every one
        if (!fragmentEl.hasAttribute("aria-busy")) {
            moveEl.disabled = false
        }
    }

    treeEl.addEventListener("change", (event) => choose(event.target))
    treeEl.addEventListener("keydown", (event) => {
        const isDown = event.key === "ArrowDown"
        const ctrlEl = event.target.closest(EXPAND_CTRL)
        if (ctrlEl && (isDown || event.key === "ArrowUp")) {
            // The keys scroll the tree otherwise
            event.preventDefault()
            nameBeside(ctrlEl, { treeEl, isDown }).focus()
        }
    })
    treeEl.addEventListener("click", (event) => {
        const ctrlEl = event.target.closest(EXPAND_CTRL)
        if (ctrlEl) {
            toggleBranch(ctrlEl)
        }
    })

    const chosenEl = treeEl.querySelector(":checked")
    if (chosenEl) {
        choose(chosenEl)
    }
}

/** The tree's nodes from the root folder's down to that of the folder `inputEl` chooses */
function pathTo(inputEl) {
    const path = []
    let folderEl = inputEl.closest(FOLDER)
    while (folderEl) {
        path.unshift(folderEl)
        folderEl = folderEl.parentElement.closest(FOLDER)
    }

    return path
}

/** In the markup the template writes, built as text, since a name can hold markup. The root folder is "/" in the tree alone */
function writeDestination(destinationEl, path) {
    const [, ...names] = path.map(
        (folderEl) => folderEl.querySelector(".name").textContent,
    )
    const strongEl = document.createElement("strong")
    strongEl.textContent = names.pop() ?? "The root folder"

    destinationEl.replaceChildren(
        names.map((name) => `${name} / `).join(""),
        strongEl,
    )
}

/**
 * The radio of the name on show next to a branch's button in the tree's order: down is the button's own, which follows it, and
 * up the one above, which there always is, the root folder being the first and having no button
 */
function nameBeside(ctrlEl, { treeEl, isDown }) {
    const ownEl = ctrlEl.closest(FOLDER).querySelector(NAME)
    if (isDown) {
        return ownEl
    }

    const onShow = [...treeEl.querySelectorAll(NAME)].filter((inputEl) =>
        inputEl.checkVisibility(),
    )
    return onShow[onShow.indexOf(ownEl) - 1]
}

function toggleBranch(ctrlEl) {
    const isOpen = ctrlEl.getAttribute("aria-expanded") === "true"

    if (isOpen) {
        const childrenEl = childrenOf(ctrlEl)
        // A click on a button does not focus it in every browser, and focus must not be left in what it hides
        if (childrenEl.contains(document.activeElement)) {
            ctrlEl.focus()
        }
        childrenEl
            .querySelectorAll(EXPAND_CTRL)
            .forEach((el) => setOpen(el, false))
    }

    setOpen(ctrlEl, !isOpen)
}

function childrenOf(ctrlEl) {
    return document.getElementById(ctrlEl.getAttribute("aria-controls"))
}

function setOpen(ctrlEl, isOpen) {
    const iconEl = ctrlEl.querySelector(".folder-icon")

    ctrlEl.setAttribute("aria-expanded", String(isOpen))
    childrenOf(ctrlEl).hidden = !isOpen
    iconEl.classList.toggle("fa-folder-minus", isOpen)
    iconEl.classList.toggle("fa-folder-plus", !isOpen)
}
