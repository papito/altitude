import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { literalsOf } from "../fragments/helpers.js"
import { runSearch } from "./search.js"

/**
 * Declarative search triggers. An element with `data-app-search="<DOM event>"` runs a search when that
 * event fires, contributing its `data-app-search-<param>` literals (an empty one clears the
 * parameter); the `searchParams` store supplies the rest, so markup never spells out a whole search.
 *
 * `routeOf` is the one rule on whether a trigger's event searches in the current view:
 * - In the Trash, which has no explorer, a trigger carrying a folder does nothing.
 * - In Triage, the root folder does nothing: it is the whole repository, not a place in triage.
 *   Any other folder, a Person or a Location searches Triage scoped to it, and results that find
 *   nothing say so on the grid.
 * - Everything else searches.
 */
const PREFIX = "appSearch"
const EVENT_KEY = "appSearch"
const BOUND_KEY = "appSearchBound"

// Where a trigger's event goes (`routeOf`)
const Route = {
    search: "search",
    nothing: "nothing",
}

// Attributes that configure the trigger rather than naming a search parameter
const RESERVED_KEYS = new Set([
    EVENT_KEY,
    BOUND_KEY,
    // The last cell's continuation cursor, read by infinite scroll
    "appSearchAfter",
])

/** Binds every search trigger in `root` and `root` itself; idempotent, so re-hydration is safe */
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
                runSearch({ params })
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

/** `Route.search` or `Route.nothing` */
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

/** The Results title has no crumb for the root folder, so the tree's root row is the one trigger naming it */
function isRootFolder(folderId) {
    return (
        document.getElementById(`folder-${folderId}`)?.dataset.isRoot === "true"
    )
}
