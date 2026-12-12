/**
 * The row a new folder is named in, in the tree of the Move to folder dialog (`move-to-folder.js`). The move creates the folder,
 * in the one whose row it follows, and creates one at most, so there is never a second row. It is one more choice of the tree:
 * its radio submits the parent's ID, and it stays in place, with its name, while another folder is chosen.
 *
 * The server renders it in a form it answers again, where the new folder is refused, with the reason at its name. Any other is
 * a copy of the one the form's template element holds.
 */
const ROW = ".pending"
const RADIO = '[type="radio"]'
const NAME_FIELD = '[type="text"]'

/** `Api.Field.Folder.NAME`, the field by which the server knows that a move asks for a new folder */
const NAME_PARAM = "name"

/** What the new folder is to be called where the radio `inputEl` is its row's, and null where it is a folder's */
export function newNameOf(inputEl) {
    const rowEl = inputEl.closest(ROW)
    return rowEl ? rowEl.querySelector(NAME_FIELD).value.trim() : null
}

export function isNameField(el) {
    return el.matches(`${ROW} ${NAME_FIELD}`)
}

/**
 * Puts the row first in the folder of the tree's node `parentEl`, at the level `depth`, as the choice, and answers its name field.
 * A row the tree has already is moved there with the name typed so far, but not with the reason that name was refused: it was
 * taken in another folder.
 */
export function placeRow({ treeEl, templateEl, parentEl, depth }) {
    const rowEl =
        treeEl.querySelector(ROW) ??
        templateEl.content.querySelector(ROW).cloneNode(true)
    const radioEl = rowEl.querySelector(RADIO)
    const parentId = parentEl.dataset.folderId

    if (radioEl.value !== parentId) {
        clearError(rowEl)
        radioEl.value = parentId
        rowEl.style.setProperty("--depth", depth)
        parentEl.querySelector(".controls").after(rowEl)
    }
    radioEl.checked = true

    return rowEl.querySelector(NAME_FIELD)
}

/**
 * Brings the row into view in the tree with the reason its name was refused, once the field has the focus, which brings that
 * alone. The reason is right under the field and starts where it does, so in a tree that scrolls sideways too the field stays in
 * view.
 */
export function showRow(treeEl) {
    const rowEl = treeEl.querySelector(ROW)
    const shownEl = rowEl?.querySelector("div.error") ?? rowEl

    shownEl?.scrollIntoView({ block: "nearest", inline: "nearest" })
}

/** A name being typed is the choice, whatever was chosen, and no longer the one that was refused */
export function nameTyped(nameEl) {
    const rowEl = nameEl.closest(ROW)
    rowEl.querySelector(RADIO).checked = true
    clearError(rowEl)
}

/** The name is a field of the form only while its row is the choice: sent with another folder it would ask for a new one there */
export function submitNameIfChosen(treeEl) {
    const rowEl = treeEl.querySelector(ROW)

    if (rowEl?.querySelector(RADIO).checked) {
        rowEl.querySelector(NAME_FIELD).setAttribute("name", NAME_PARAM)
    } else {
        rowEl?.querySelector(NAME_FIELD).removeAttribute("name")
    }
}

function clearError(rowEl) {
    rowEl.querySelector(NAME_FIELD).classList.remove("error")
    rowEl.querySelector("div.error")?.remove()
}
