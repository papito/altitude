const ROW = ".pending"
const RADIO = '[type="radio"]'
const NAME_FIELD = '[type="text"]'

const NAME_PARAM = "name"

export function newNameOf(inputEl) {
    const rowEl = inputEl.closest(ROW)
    return rowEl ? rowEl.querySelector(NAME_FIELD).value.trim() : null
}

export function isNameField(el) {
    return el.matches(`${ROW} ${NAME_FIELD}`)
}

export function placeRow({ treeEl, templateEl, parentEl }) {
    const rowEl =
        treeEl.querySelector(ROW) ??
        templateEl.content.querySelector(ROW).cloneNode(true)
    const radioEl = rowEl.querySelector(RADIO)
    const parentId = parentEl.dataset.folderId

    if (radioEl.value !== parentId) {
        clearError(rowEl)
        radioEl.value = parentId
        parentEl.querySelector(".controls").after(rowEl)
    }
    radioEl.checked = true

    return rowEl.querySelector(NAME_FIELD)
}

export function showRow(treeEl) {
    const rowEl = treeEl.querySelector(ROW)
    const shownEl = rowEl?.querySelector("div.error") ?? rowEl

    shownEl?.scrollIntoView({ block: "nearest", inline: "nearest" })
}

export function nameTyped(nameEl) {
    const rowEl = nameEl.closest(ROW)
    rowEl.querySelector(RADIO).checked = true
    clearError(rowEl)
}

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
