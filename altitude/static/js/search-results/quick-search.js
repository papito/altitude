import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { countSearchFilters } from "../stores/search-params.js"
import { modeOf, searchFor, SearchMode, wordsOf } from "./search-mode.js"

let picked = SearchMode.keyword

let countInPanel = null

export function quickSearchFieldEl() {
    return document.getElementById("quickSearch")
}

export function searchModeBtnEl() {
    return document.getElementById("searchModeBtn")
}

function paramsInForce() {
    return Alpine.store(Const.state.searchParams)?.snapshot() ?? null
}

export function quickSearchMode() {
    const params = paramsInForce()
    return params ? modeOf(params, picked) : picked
}

export function isSearchInForce() {
    const params = paramsInForce()
    return params !== null && modeOf(params, null) !== null
}

export function pickSearchMode(mode) {
    picked = mode
    showSearchMode()
}

export function wordsInForce() {
    const params = paramsInForce()
    return params ? wordsOf(params, quickSearchMode()) : ""
}

export function typedFilters() {
    const mode = quickSearchMode()

    return mode === SearchMode.all
        ? {}
        : {
              q: null,
              describe: null,
              ...searchFor(mode, quickSearchFieldEl().value),
          }
}

export function showWordsInForce() {
    quickSearchFieldEl().value = wordsInForce()
}

export function showCountInPanel(count) {
    countInPanel = count
    showSearchMode()
}

export function showSearchMode() {
    const mode = quickSearchMode()
    const fieldEl = quickSearchFieldEl()

    fieldEl.readOnly = mode === SearchMode.all
    fieldEl.placeholder = optionEl(mode).dataset.appSearchPlaceholder
    if (mode === SearchMode.describe) {
        fieldEl.name = SearchMode.describe
        fieldEl.maxLength = Const.search.maxDescriptionLength
    } else {
        fieldEl.name = SearchMode.keyword
        fieldEl.removeAttribute("maxlength")
    }

    showOnButton(countInPanel === null ? mode : SearchMode.all)
}

function optionEl(mode) {
    return document.querySelector(`[${Const.attributes.searchMode}="${mode}"]`)
}

function showOnButton(mode) {
    const buttonEl = searchModeBtnEl()
    const checkedEl = optionEl(mode)
    const count =
        mode === SearchMode.all
            ? (countInPanel ?? countSearchFilters(paramsInForce()))
            : 0
    const filters = `${count} ${count === 1 ? "filter" : "filters"}`
    const label = `${buttonEl.closest("[data-choice-menu]").dataset.choiceMenu}: ${checkedEl.title}`
    const nameEl = document.createElement("span")
    const countEl = document.createElement("span")

    nameEl.className = "name"
    nameEl.textContent = checkedEl.title
    countEl.className = "count"
    countEl.textContent = count || ""

    document
        .querySelectorAll(`[${Const.attributes.searchMode}]`)
        .forEach((el) => el.setAttribute("aria-checked", el === checkedEl))
    buttonEl
        .querySelector(".choice")
        .replaceChildren(
            checkedEl.querySelector(".glyph").cloneNode(),
            nameEl,
            countEl,
        )
    buttonEl.title = count > 0 ? `${label}, ${filters}` : label
    buttonEl.setAttribute("aria-label", buttonEl.title)
}
