import { expectHeldOpen } from "../common/modal.js"

/**
 * Buttons that open a dialog the page already holds, with no request: `data-app-open-dialog` names
 * a `<template>` of a modal dialog. A click copies it into a dialog host and hydrates it as a
 * fetched dialog would be, so it behaves the same. It takes the place of a dialog still on its way,
 * as the latest one asked for does. The host is the general modal, or the popover dialog where the
 * button names its anchor (`data-app-dialog-anchor`), as a request's control does.
 */
export function bindDialogOpeners({ root, hydrate }) {
    openerElements(root).forEach((openerEl) => {
        if (openerEl.dataset.appOpenDialogBound === "true") {
            return
        }

        openerEl.dataset.appOpenDialogBound = "true"

        openerEl.addEventListener("click", () => {
            const anchorId = openerEl.dataset.appDialogAnchor
            const templateEl = document.querySelector(
                openerEl.dataset.appOpenDialog,
            )
            const hostEl = document.getElementById(
                anchorId ? "popoverContent" : "modalContent",
            )

            if (!(templateEl instanceof HTMLTemplateElement) || !hostEl) {
                console.warn("Dialog template or dialog host not found")
                return
            }

            expectHeldOpen({ anchorId })
            hostEl.replaceChildren(templateEl.content.cloneNode(true))
            htmx.process(hostEl)
            hydrate(hostEl)
        })
    })
}

function openerElements(root) {
    if (!(root instanceof Element || root instanceof Document)) {
        return []
    }

    const selector = "[data-app-open-dialog]"
    const elements = []

    if (root instanceof Element && root.matches(selector)) {
        elements.push(root)
    }

    elements.push(...root.querySelectorAll(selector))

    return elements
}
