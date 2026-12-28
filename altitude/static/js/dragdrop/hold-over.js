import { openField } from "../common/field-list.js"

const HOLD_MS = 500

export function bindHoldOver({ tabIds, opensFields }) {
    bindHold(tabIds.map((id) => `#${id}`).join(", "), (tabEl) => {
        if (tabEl.getAttribute("aria-selected") !== "true") {
            markNewRows()
            tabEl.click()
        }
    })
    if (opensFields) {
        bindHold(
            "#fieldList .field:has(.expand-ctrl):not([data-expanded]) > .controls",
            (controlsEl) => openField(controlsEl.parentElement),
        )
    }
}

function bindHold(selector, open) {
    let timer = null

    const leave = (event) => {
        clearTimeout(timer)
        event.target.classList.remove("held-over")
    }

    interact(selector).dropzone({
        accept: "#assets .drag-drop",
        overlap: "pointer",
        ondragenter: ({ target }) => {
            target.classList.add("held-over")
            timer = setTimeout(() => open(target), HOLD_MS)
        },
        ondragleave: leave,
        ondrop: leave,
        ondropdeactivate: leave,
    })
}

// interact.js fires `dropactivate` only for the dropzones present as the drag
// starts, so rows that come later would not show as targets.
function markNewRows() {
    const panelEl = document.getElementById("explorerPanelContent")
    const observer = new MutationObserver(() =>
        panelEl
            .querySelectorAll(".dropzone")
            .forEach((rowEl) => rowEl.classList.add("drop-active")),
    )
    observer.observe(panelEl, { childList: true, subtree: true })

    for (const type of ["pointerup", "pointercancel"]) {
        window.addEventListener(type, () => observer.disconnect(), {
            once: true,
            capture: true,
        })
    }
}
