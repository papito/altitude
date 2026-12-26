import { Const } from "../constants.js"
import { isInMapPanel } from "../map/map-panel.js"

export function registerMapListeners() {
    document.addEventListener("htmx:before:history:update", (event) => {
        const { history, sourceElement } = event.detail

        if (!isInMapPanel(sourceElement)) {
            return
        }

        const url = new URL(history.path, window.location.href)
        url.searchParams.set("layout", Const.search.layout.map)
        history.path = url.pathname + url.search + url.hash
    })
}
