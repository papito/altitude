import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"

export function selectTab(tabEl) {
    tabEl
        .closest('[role="tablist"]')
        ?.querySelectorAll('[role="tab"]')
        .forEach((tab) => tab.setAttribute("aria-selected", "false"))

    tabEl.setAttribute("aria-selected", "true")
}

/** Reads the nav again. `current` marks the shown view's entry; the quick search form survives (`hx-preserve`) */
export function reloadNav(repoId) {
    const view = Alpine.store(Const.state.searchParams).view
    htmx.ajax("GET", `/htmx/nav/r/${repoId}?current=${view}`, {
        swap: "innerHTML",
        target: "nav",
    })
}
