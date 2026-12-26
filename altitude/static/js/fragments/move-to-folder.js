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
    const pathOf = (inputEl) => pathTo(folderOf(treeEl, inputEl.value))

    const allowMove = () => {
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
        })
        choiceChanged()
        nameEl.focus()
        showRow(treeEl)
    }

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
            event.preventDefault()
            choiceBeside(ctrlEl, { treeEl, isDown }).focus()
        } else if (event.key === "Enter" && isNameField(event.target)) {
            event.preventDefault()
        } else if (
            event.key === "Enter" &&
            event.target.matches(CHOICE) &&
            (event.repeat || !event.target.checked)
        ) {
            // The browser submits a form on Enter in a radio, which would move
            // to the folder chosen, not to the focused one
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
    // htmx enables every button right after this event, even a Move with no
    // folder chosen
    fragmentEl.addEventListener("htmx:finally:request", () =>
        queueMicrotask(allowMove),
    )

    listRecentDestinations({ treeEl, filterEl })
    if (chosen()) {
        choiceChanged()
        showRow(treeEl)
    }
}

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

function firstChoice(treeEl) {
    const markEl = [...treeEl.querySelectorAll("mark")].find((el) =>
        el.checkVisibility(),
    )
    return (markEl?.closest(FOLDER) ?? treeEl).querySelector(CHOICE)
}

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
