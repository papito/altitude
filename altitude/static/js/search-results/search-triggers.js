import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { literalsOf } from "../fragments/helpers.js"
import { leaveSelection } from "./leave-selection.js"
import { runSearch } from "./search.js"

const PREFIX = "appSearch"
const EVENT_KEY = "appSearch"
const BOUND_KEY = "appSearchBound"

const Route = {
    search: "search",
    nothing: "nothing",
}

const RESERVED_KEYS = new Set([
    EVENT_KEY,
    BOUND_KEY,
    // Infinite scroll's page cursor, not a search parameter named `after`
    "appSearchAfter",
])

export function bindSearchTriggers(root) {
    triggerElements(root).forEach((triggerEl) => {
        if (triggerEl.dataset[BOUND_KEY] === "true") {
            return
        }

        triggerEl.dataset[BOUND_KEY] = "true"

        triggerEl.addEventListener(triggerEl.dataset[EVENT_KEY], (event) => {
            event.preventDefault()

            const params = searchParamsOf(triggerEl)

            if (routeOf(params) === Route.search) {
                leaveSelection(() => runSearch({ params }))
                return
            }

            event.stopPropagation()
        })
    })
}

function triggerElements(root) {
    if (!(root instanceof Element || root instanceof Document)) {
        return []
    }

    const selector = "[data-app-search]"
    const elements = []

    if (root instanceof Element && root.matches(selector)) {
        elements.push(root)
    }

    elements.push(...root.querySelectorAll(selector))

    return elements
}

function searchParamsOf(triggerEl) {
    return literalsOf(triggerEl, PREFIX, RESERVED_KEYS)
}

function routeOf(params) {
    const currentView = Alpine.store(Const.state.currentView)

    if (currentView.isTrashBinView()) {
        return "folderId" in params ? Route.nothing : Route.search
    }

    if (
        currentView.isTriageView() &&
        params.folderId &&
        isRootFolder(params.folderId)
    ) {
        return Route.nothing
    }

    return Route.search
}

function isRootFolder(folderId) {
    return (
        document.getElementById(`folder-${folderId}`)?.dataset.isRoot === "true"
    )
}
