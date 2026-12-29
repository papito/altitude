import { Alpine } from "../lib/alpine.esm.min.js"
import { ensureChoiceMenus } from "../common/choice-menus.js"
import { Const } from "../constants.js"
import { leaveSelection } from "./leave-selection.js"
import {
    isSearchInForce,
    pickSearchMode,
    quickSearchFieldEl,
    quickSearchMode,
    searchModeBtnEl,
    showSearchMode,
    showWordsInForce,
    wordsInForce,
} from "./quick-search.js"
import { searchFor, SearchMode } from "./search-mode.js"
import { openSearchPanel } from "./search-panel.js"
import { runSearch } from "./search.js"

export function bindSearchInput() {
    const formEl = document.getElementById("searchForm")

    if (!formEl) {
        return
    }

    ensureChoiceMenus(formEl)
    bindModeMenu(formEl)

    if (Alpine.store(Const.state.searchParams)) {
        bindSearches(formEl)
    } else {
        showSearchMode()
    }
}

function bindModeMenu(formEl) {
    const inputEl = quickSearchFieldEl()

    // On the form, as the menu's own listener on its panel first gives the
    // focus back to the button
    formEl.addEventListener("click", (event) => {
        const mode = event.target
            .closest(`[${Const.attributes.searchMode}]`)
            ?.getAttribute(Const.attributes.searchMode)

        if (mode === SearchMode.all) {
            openSearchPanel()
        } else if (mode) {
            switchTo(mode)
            inputEl.focus()
        }
    })

    inputEl.addEventListener("keydown", (event) => {
        if (event.key === "ArrowDown" && !event.isComposing) {
            event.preventDefault()
            const buttonEl = searchModeBtnEl()
            buttonEl.popoverTargetElement.showPopover({ source: buttonEl })
        }
    })
}

function switchTo(mode) {
    const current = quickSearchMode()

    if (mode === current) {
        return
    }

    if (!Alpine.store(Const.state.searchParams)) {
        pickSearchMode(mode)
        return
    }

    const { q, describe } = Alpine.store(Const.state.searchParams)
    searchBy(
        mode,
        current === SearchMode.all
            ? (q ?? describe ?? "")
            : quickSearchFieldEl().value,
    )
}

function bindSearches(formEl) {
    const inputEl = quickSearchFieldEl()

    formEl.addEventListener("submit", (event) => {
        event.preventDefault()
        const mode = quickSearchMode()

        if (mode === SearchMode.all) {
            openSearchPanel()
        } else {
            searchBy(mode, inputEl.value)
        }
    })

    inputEl.addEventListener("click", () => {
        if (quickSearchMode() === SearchMode.all) {
            openSearchPanel()
        }
    })

    const clearEl = formEl.querySelector(".clear")
    clearEl.addEventListener("click", clear)
    // Safari gives a pressed button no focus, so the form would shrink and
    // move the button away before the release
    clearEl.addEventListener("mousedown", (event) => event.preventDefault())

    // Clearing the field with Escape fires this non-standard event and no
    // `submit`; Enter fires both, so text is left to `submit`
    inputEl.addEventListener("search", () => {
        if (inputEl.value === "" && !inputEl.readOnly) {
            clear()
        }
    })

    let shown = null
    Alpine.effect(() => {
        showSearchMode()
        const now = JSON.stringify([quickSearchMode(), wordsInForce()])
        if (now !== shown) {
            shown = now
            showWordsInForce()
        }
    })
}

function clear() {
    const mode = quickSearchMode()

    quickSearchFieldEl().value = ""
    searchBy(mode === SearchMode.all ? SearchMode.keyword : mode, "")
}

function searchBy(mode, words) {
    const params = searchFor(mode, words)
    const isEmpty = params[mode] === ""

    if (isEmpty && !isSearchInForce()) {
        pickSearchMode(mode)
        return
    }

    leaveSelection(
        () => {
            pickSearchMode(mode)
            search(params)
        },
        () => {
            if (isEmpty) {
                showWordsInForce()
            }
        },
    )
}

function search(params) {
    if (!Alpine.store(Const.state.currentView).isTrashBinView()) {
        runSearch({ params })
        return
    }

    const searchParams = Alpine.store(Const.state.searchParams)
    searchParams.merge(params)

    window.location.assign(
        `/r/${window.ctx.getRepoId()}?${searchParams.toQueryString()}`,
    )
}
