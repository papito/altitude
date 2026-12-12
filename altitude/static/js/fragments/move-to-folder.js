import { dialogSubject } from "./dialog-subject.js"
import {
    bindFoldersOnShow,
    EXPAND_CTRL,
    FOLDER,
    folderOf,
    pathTo,
    wordsOf,
} from "./folders-on-show.js"
import {
    isNameField,
    nameTyped,
    newNameOf,
    placeRow,
    showRow,
    submitNameIfChosen,
} from "./new-folder-row.js"
import { listRecentDestinations } from "./recent-destinations-list.js"

const CHOICE = 'input[type="radio"]'

/**
 * The Move to folder dialog, for picked assets or over a whole search, which has no tree where it matches nothing to move. The
 * tree's branches and the filter box over it say which folders are on show (`folders-on-show.js`). What is chosen, still chosen
 * once a branch is closed over it, is written into the Destination and enables Move: a folder of the tree, a Recent destination
 * listed above the box (`recent-destinations-list.js`), or the row of a new folder (`new-folder-row.js`), which needs a name
 * besides.
 *
 * The keys between the choices are the browser's, but of them all Tab stops at the chosen one alone, or with none chosen at the
 * first it comes to, forwards or backwards, and at that one alone once it has had the focus. It passes the Recent destinations by
 * while the choice is in the tree, and every name of the tree while the choice is above it, as it can while a closed branch hides
 * the choice. So up and down on a branch's button lead to a choice, and in the filter box down to the first match and up to the
 * latest Recent destination: they focus it and do not choose it. Enter then does, as Space does, since the browser would press
 * Move for the folder chosen, which over a whole search confirms the move, while the focus is on another. On the choice itself
 * Enter is the browser's and presses Move. A key still held does neither: each takes a new press. In a text field Enter does
 * nothing.
 *
 * The success detail says what is moved (`dialogSubject`) and where: the IDs of the folders from the root folder's down to the
 * chosen one's (`folderPath`), off the dialog's own tree, since the explorer's is not rendered under another explorer tab. For a
 * new folder, which has no ID yet, they end at its parent's, and the event's listener adds the one the server answers
 * (`listeners/assets.js`). Whether the cells leave the grid is the page's to decide by that path once the move is done
 * (`assetsMoved`, `assets/asset-actions.js`): the dialog can be closed and other results land before then. What the folder is
 * called is the server's to add to the detail: the root folder has no name to say.
 */
export function hydrateMoveToFolderFragment({ fragmentEl }) {
    const moved = dialogSubject(fragmentEl)

    const treeEl = fragmentEl.querySelector('[role="radiogroup"]')
    if (!treeEl) {
        return
    }

    const destinationEl = fragmentEl.querySelector("output")
    const moveEl = fragmentEl.querySelector('[type="submit"]')
    const filterEl = fragmentEl.querySelector('[type="search"]')
    const foldersOnShow = bindFoldersOnShow({ treeEl, filterEl })
    const chosen = () => fragmentEl.querySelector(":checked")
    // By the ID it submits: a Recent destination is outside the tree, and the row of a new folder submits its parent's
    const pathOf = (inputEl) => pathTo(folderOf(treeEl, inputEl.value))

    const allowMove = () => {
        // While a submit is out the buttons are htmx's, which has disabled every one
        if (!fragmentEl.hasAttribute("aria-busy")) {
            moveEl.disabled = !chosen() || newNameOf(chosen()) === ""
        }
    }

    const choiceChanged = () => {
        const path = pathOf(chosen())

        submitNameIfChosen(treeEl)
        writeDestination(destinationEl, path, newNameOf(chosen()))
        fragmentEl.dataset.appSuccessDetail = JSON.stringify({
            ...moved,
            folderPath: path.map((folderEl) => folderEl.dataset.folderId),
        })
        // The error the server writes there, that the folder a new one was to go in is gone, is not of this choice
        destinationEl.nextElementSibling?.remove()
        allowMove()
    }

    const startNewFolder = () => {
        const path = pathOf(chosen() ?? treeEl.querySelector(CHOICE))
        foldersOnShow.openDownTo(path.at(-1))

        const nameEl = placeRow({
            treeEl,
            templateEl: fragmentEl.querySelector("template"),
            parentEl: path.at(-1),
            depth: path.length,
        })
        choiceChanged()
        nameEl.focus()
        showRow(treeEl)
    }

    // The focus goes to the parent's name, which is on show wherever the row is, and the choice too where the row was it
    const takeNewFolderAway = (rowEl) => {
        const parentEl = rowEl.closest(FOLDER).querySelector(CHOICE)
        const wasChosen = rowEl.contains(chosen())

        rowEl.remove()
        if (wasChosen) {
            parentEl.checked = true
            choiceChanged()
        }
        parentEl.focus()
    }

    // A radio chosen, in the tree or above it, or a name typed. What is typed in the filter box chooses nothing
    fragmentEl.addEventListener("input", ({ target }) => {
        if (target === filterEl) {
            return
        }
        if (isNameField(target)) {
            nameTyped(target)
        }
        choiceChanged()
    })
    fragmentEl.addEventListener("keydown", (event) => {
        const isDown = event.key === "ArrowDown"
        const ctrlEl = event.target.closest(EXPAND_CTRL)
        if (ctrlEl && (isDown || event.key === "ArrowUp")) {
            // The keys scroll the tree otherwise
            event.preventDefault()
            choiceBeside(ctrlEl, { treeEl, isDown }).focus()
        } else if (event.key === "Enter" && isNameField(event.target)) {
            event.preventDefault()
        } else if (
            event.key === "Enter" &&
            event.target.matches(CHOICE) &&
            (event.repeat || !event.target.checked)
        ) {
            // The browser would press Move. A held key does not choose either: what it was pressed on can have given the focus to
            // this name, as the × of a new folder's row does
            event.preventDefault()
            if (!event.repeat) {
                event.target.click()
            }
        }
    })
    filterEl.addEventListener("keydown", (event) => {
        const isDown = event.key === "ArrowDown"
        if (event.key === "Enter") {
            event.preventDefault()
        } else if ((isDown || event.key === "ArrowUp") && !event.isComposing) {
            const choiceEl = isDown
                ? firstChoice(treeEl)
                : fragmentEl.querySelector(`.recents ${CHOICE}`)
            if (choiceEl) {
                // They move the caret to an end of the text otherwise
                event.preventDefault()
                choiceEl.focus()
            }
        }
    })
    fragmentEl.addEventListener("click", ({ target }) => {
        const ctrlEl = target.closest(EXPAND_CTRL)
        if (ctrlEl) {
            foldersOnShow.toggle(ctrlEl)
        } else if (target.closest(".new-folder")) {
            startNewFolder()
        } else if (target.closest(".remove")) {
            takeNewFolderAway(target.closest(".pending"))
        }
    })
    // Once a submit is over htmx enables every button, right after it tells of it here
    fragmentEl.addEventListener("htmx:finally:request", () =>
        queueMicrotask(allowMove),
    )

    listRecentDestinations({ treeEl, filterEl })
    if (chosen()) {
        choiceChanged()
        showRow(treeEl)
    }
}

/**
 * In the markup the template writes, built as text, since a name can hold markup. `newName` is that of a new folder in the last
 * of the path
 */
function writeDestination(destinationEl, path, newName) {
    if (newName === "") {
        destinationEl.replaceChildren("Name the new folder")
        return
    }

    const { above, name } = wordsOf(path, newName)
    const strongEl = document.createElement("strong")
    strongEl.textContent = name

    destinationEl.replaceChildren(above, strongEl)
}

/** The radio of the first match on show, and with none that of the tree's first name */
function firstChoice(treeEl) {
    const markEl = [...treeEl.querySelectorAll("mark")].find((el) =>
        el.checkVisibility(),
    )
    return (markEl?.closest(FOLDER) ?? treeEl).querySelector(CHOICE)
}

/**
 * The radio of the choice on show next to a branch's button in the tree's order: down is the button's own, which follows it, and
 * up the one above, which there always is, the root folder being the first and having no button
 */
function choiceBeside(ctrlEl, { treeEl, isDown }) {
    const ownEl = ctrlEl.closest(FOLDER).querySelector(CHOICE)
    if (isDown) {
        return ownEl
    }

    const onShow = [...treeEl.querySelectorAll(CHOICE)].filter((inputEl) =>
        inputEl.checkVisibility(),
    )
    return onShow[onShow.indexOf(ownEl) - 1]
}
