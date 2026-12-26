import { expectHeldOpen } from "../common/modal.js"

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
