import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { totalLabel } from "../common/total-label.js"
import { leaveSelection } from "../search-results/leave-selection.js"
import { runSearch } from "../search-results/search.js"

export function openMapPanel({ bbox }) {
    const panelEl = document.getElementById("mapPanel")
    if (!panelEl) {
        return
    }

    leaveSelection(() => {
        panelEl.hidden = false
        bindPanelControls(panelEl)

        runSearch({
            params: { bbox },
            transient: {
                layout: Const.search.layout.grid,
                groupBy: null,
                groupDirection: null,
            },
            target: "#mapPanelContent",
            source: panelEl,
        })
    })
}

export function closeMapPanel() {
    if (!isMapPanelOpen()) {
        return false
    }

    leaveSelection(() => runSearch({ params: { bbox: null } }))

    return true
}

export function isMapPanelOpen() {
    const panelEl = document.getElementById("mapPanel")

    return Boolean(panelEl && !panelEl.hidden)
}

export function isInMapPanel(el) {
    return Boolean(el?.closest?.("#mapPanel"))
}

export function setMapPanelCount(total, isCapped) {
    const countEl = document.getElementById("mapPanelCount")
    if (countEl) {
        const noun = total === 1 && !isCapped ? "item" : "items"
        countEl.textContent = `${totalLabel(total, isCapped)} ${noun} here`
    }
}

function bindPanelControls(panelEl) {
    if (panelEl.dataset.appMapPanelBound === "true") {
        return
    }

    panelEl.dataset.appMapPanelBound = "true"

    panelEl
        .querySelector("#mapPanelClose")
        .addEventListener("click", () => closeMapPanel())

    panelEl
        .querySelector("#mapPanelShowInGrid")
        .addEventListener("click", () => {
            leaveSelection(() =>
                runSearch({ params: { layout: Const.search.layout.grid } }),
            )
        })
}

export function currentBbox() {
    return Alpine.store(Const.state.searchParams).bbox
}
