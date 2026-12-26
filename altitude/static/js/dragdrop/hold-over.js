import { openField } from "../common/field-list.js"

const HOLD_MS = 500

/**
 * Opens what a dragged thumbnail is held over, so that the drop can go to a row that was not on show: an explorer tab of
 * `tabIds`, or a closed field of the Fields tab. `interact` looks the dropzones up on every move, so the new rows take the drop.
 */
export function bindHoldOver({ tabIds }) {
    bindHold(tabIds.map((id) => `#${id}`).join(", "), (tabEl) => {
        if (tabEl.getAttribute("aria-selected") !== "true") {
            markNewRows()
            tabEl.click()
        }
    })
    bindHold(
        "#fieldList .field:has(.expand-ctrl):not([data-expanded]) > .controls",
        (controlsEl) => openField(controlsEl.parentElement),
    )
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

/**
 * Marks the rows that come while the drag is on as its targets, as `dropzoneListeners` does with those there at its start:
 * `interact` fires `dropactivate` for these alone. It fires `dropdeactivate` for all, which takes the mark away.
 */
function markNewRows() {
    const panelEl = document.getElementById("explorerPanelContent")
    const observer = new MutationObserver(() =>
        panelEl
            .querySelectorAll(".dropzone")
            .forEach((rowEl) => rowEl.classList.add("drop-active")),
    )
    observer.observe(panelEl, { childList: true, subtree: true })

    // Not `pointerup` alone: the system can take the pointer away
    for (const type of ["pointerup", "pointercancel"]) {
        window.addEventListener(type, () => observer.disconnect(), {
            once: true,
            capture: true,
        })
    }
}
