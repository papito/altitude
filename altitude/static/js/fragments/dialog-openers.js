import { expectHeldOpen } from "../common/modal.js"

export function openTemplateDialog({ templateEl, anchorId, hydrate }) {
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
}

export function bindDialogOpeners({ root, hydrate }) {
    openerElements(root).forEach((openerEl) => {
        if (openerEl.dataset.appOpenDialogBound === "true") {
            return
        }

        openerEl.dataset.appOpenDialogBound = "true"

        openerEl.addEventListener("click", () => {
            openTemplateDialog({
                templateEl: document.querySelector(
                    openerEl.dataset.appOpenDialog,
                ),
                anchorId: openerEl.dataset.appDialogAnchor,
                hydrate,
            })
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
