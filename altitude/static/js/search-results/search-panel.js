import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { focusBack, isLastPressByPointer } from "../common/focus.js"
import { showErrorSnackBar } from "../common/snackbar.js"
import { http } from "../http/client.js"
import { context } from "../context.js"
import {
    applySearchFilters,
    countSearchFilters,
    rememberedTriaged,
    seedSearchParams,
    serializeSearchParams,
} from "../stores/search-params.js"

const { repository, triage } = Const.views
import { runSearch } from "./search.js"

const PANEL_ID = "searchPanel"

const DESCRIBE_ID = "searchPanelDescribe"

let loadToken = 0

let openingFilters = null

export function bindSearchPanel() {
    const panelEl = document.getElementById(PANEL_ID)

    if (!panelEl) {
        return
    }

    let opening = null

    // Browsers merge the `toggle` events of a fast close and reopen into one,
    // which would miss the opening
    panelEl.addEventListener("beforetoggle", (event) => {
        if (event.newState === "open") {
            opening = {
                el: document.activeElement,
                byPointer: isLastPressByPointer(),
            }
            loadForm(panelEl)
        } else if (panelEl.contains(document.activeElement)) {
            // The browser would return the focus by itself, but with a focus
            // ring after any key press, even if a pointer opened the panel
            focusBack(opening?.el, opening?.byPointer)
        }
    })

    panelEl.addEventListener("toggle", () => {
        if (!panelEl.matches(":popover-open")) {
            emptyPanel(panelEl)
            showFilterCount(filterCountInForce())
        }
    })

    const searchParams = Alpine.store(Const.state.searchParams)
    if (searchParams) {
        Alpine.effect(() => showFilterCount(searchParams.filterCount()))
    }
}

function filterCountInForce() {
    return Alpine.store(Const.state.searchParams)?.filterCount() ?? 0
}

export function searchOfForm(formEl) {
    return Object.fromEntries(new FormData(formEl))
}

export function showFormFilterCount(formEl) {
    if (!formEl.closest(`#${PANEL_ID}`)) {
        return
    }

    const filled = Object.fromEntries(
        Object.entries(searchOfForm(formEl)).map(([name, value]) => [
            name,
            value.trim() === "" ? null : value,
        ]),
    )
    showFilterCount(countSearchFilters(filled))
}

export function openSearchPanel(filters = {}) {
    const panelEl = document.getElementById(PANEL_ID)
    openingFilters = filters

    if (panelEl.matches(":popover-open")) {
        loadForm(panelEl)
        return
    }

    const buttonEl = filterButtonEl()
    // A closing popover gives the focus back to what had it on opening, and an
    // entry of another popover's menu is gone by then
    if (document.activeElement?.closest(":popover-open")) {
        buttonEl.focus()
    }
    panelEl.showPopover({ source: buttonEl })
}

export function closeOpenSearchPanel() {
    const panelEl = document.getElementById(PANEL_ID)

    if (!panelEl?.matches(":popover-open")) {
        return false
    }

    panelEl.hidePopover()
    return true
}

export function searchByFilters(filters) {
    const searchParams = Alpine.store(Const.state.searchParams)
    const params = applySearchFilters(
        searchParams
            ? searchParams.snapshot()
            : seedSearchParams("", { seesTriaged: context.seesTriaged() }),
        filters,
    )

    if (params.view === pageView()) {
        searchParams.replaceFilters(filters)
        quickSearchFormEl().elements.q.value = searchParams.q ?? ""
        closeOpenSearchPanel()
        runSearch()
        return
    }

    window.location.assign(
        `${quickSearchFormEl().getAttribute("action")}?${serializeSearchParams(params)}`,
    )
}

function pageView() {
    return Alpine.store(Const.state.currentView)?.view ?? null
}

function pickOfPanelSearch() {
    const view = pageView()

    if (view === triage) {
        return { view: triage, triaged: null }
    }

    const inForce =
        view === repository
            ? Alpine.store(Const.state.searchParams).triaged
            : null

    return {
        view: repository,
        triaged:
            inForce ?? (context.seesTriaged() ? rememberedTriaged() : null),
    }
}

function quickSearchFormEl() {
    return document.getElementById("searchForm")
}

function filterButtonEl() {
    return document.querySelector(`[popovertarget="${PANEL_ID}"]`)
}

async function loadForm(panelEl) {
    const token = ++loadToken
    const searchParams = Alpine.store(Const.state.searchParams)
    const filters = {
        ...searchParams?.filters(),
        q: quickSearchFormEl().elements.q.value.trim(),
        ...openingFilters,
    }
    Object.assign(filters, pickOfPanelSearch())
    openingFilters = null
    panelEl.replaceChildren()

    try {
        const response = await http.get(
            panelEl.getAttribute(Const.attributes.panelUrl),
            { params: withoutEmpty(filters) },
        )
        if (token !== loadToken) {
            return
        }

        panelEl.innerHTML = response.data
        focusAtEnd(document.getElementById(DESCRIBE_ID))
    } catch (error) {
        if (token !== loadToken) {
            return
        }

        console.error("Error loading the search panel", error)
        showErrorSnackBar("Could not load the search panel")
        closeOpenSearchPanel()
    }
}

function focusAtEnd(fieldEl) {
    if (!fieldEl) {
        return
    }

    fieldEl.focus()
    fieldEl.setSelectionRange(fieldEl.value.length, fieldEl.value.length)
}

function emptyPanel(panelEl) {
    loadToken++
    panelEl.replaceChildren()
}

function withoutEmpty(filters) {
    return Object.fromEntries(
        Object.entries(filters).filter(
            ([, value]) => value !== null && value !== "",
        ),
    )
}

function showFilterCount(count) {
    const buttonEl = filterButtonEl()
    const name = buttonEl.title

    buttonEl.querySelector(`[${Const.attributes.filterCount}]`).textContent =
        count > 0 ? count : ""
    buttonEl.setAttribute(
        "aria-label",
        count > 0
            ? `${name}: ${count} ${count === 1 ? "filter" : "filters"}`
            : name,
    )
}
