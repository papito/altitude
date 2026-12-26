import { Const } from "../constants.js"
import { createDock, isVerticalAxis } from "./dock.js"

export { isVerticalAxis }

export const DEFAULT_WIDTH_SHARE = 25
export const DEFAULT_HEIGHT_SHARE = 35

const html = document.documentElement
const portraitQuery = window.matchMedia("(orientation: portrait)")

const dock = createDock({
    storage: { key: Const.localStore.explorerDock },
    pickAttribute: Const.attributes.dockSide,
    layout: {
        sideAttribute: "data-dock-side",
        shareProperty: "--explorer-share",
    },
    container: () => html,
    sizeEl: () => document.querySelector("main"),
    divider: () => document.getElementById("explorerDivider"),
    defaults: {
        side: () =>
            portraitQuery.matches
                ? Const.dockSides.bottom
                : Const.dockSides.left,
        widthShare: DEFAULT_WIDTH_SHARE,
        heightShare: DEFAULT_HEIGHT_SHARE,
    },
    minimums: explorerMinimums,
    redockOnOrientationChange: true,
    onSideChange: (side) =>
        document.body.dispatchEvent(
            new CustomEvent(Const.events.dockSideChanged, { detail: { side } }),
        ),
})

export function initExplorerDock(view) {
    if (view === Const.views.trashbin || !document.getElementById("explorer")) {
        return
    }

    dock.start()
    dock.layOut()
    dock.bindDivider(document.getElementById("explorerDivider"))
}

export function setDockSide(side) {
    dock.setSide(side)
}

export function effectiveSide() {
    return dock.side()
}

export function hasExplorerDock() {
    return dock.isActive()
}

export function explorerShare() {
    return dock.share()
}

export function setExplorerShare(percent) {
    dock.setShare(percent)
}

function explorerMinimums(vertical) {
    const styles = getComputedStyle(html)
    const token = (name) => parseFloat(styles.getPropertyValue(name))

    return {
        panel: vertical
            ? token("--explorer-min-height")
            : Math.max(token("--explorer-min-width"), headerMinContentWidth()),
        content: token(
            vertical ? "--content-min-height" : "--content-min-width",
        ),
    }
}

function headerMinContentWidth() {
    const headerEl = document.getElementById("explorerHeader")
    if (!headerEl) {
        return 0
    }

    const previous = headerEl.style.width
    headerEl.style.width = "min-content"
    const width = headerEl.getBoundingClientRect().width
    headerEl.style.width = previous
    return width
}
