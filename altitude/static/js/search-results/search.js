import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"

export function runSearch({
    params = {},
    transient = {},
    target = "#content",
    swap = "innerHTML settle:0",
    source = undefined,
} = {}) {
    Alpine.store(Const.state.searchParams).merge(params)

    return htmx.ajax("get", currentSearchUrl(transient), {
        target,
        swap,
        ...(source ? { source } : {}),
    })
}

export function isSearchOut() {
    return Boolean(
        document.getElementById("content")?.classList.contains("htmx-request"),
    )
}

export function searchAgain() {
    if (!isSearchOut()) {
        Alpine.store(Const.state.searchParams).returnToShown()
    }

    return runSearch()
}

function currentSearchUrl(overrides = {}) {
    const query = Alpine.store(Const.state.searchParams).toQueryString(
        overrides,
    )

    return `/htmx/search/r/${window.ctx.getRepoId()}?${query}`
}
