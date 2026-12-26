;(() => {
    "use strict"

    const SIDES = ["left", "right", "top", "bottom"]
    const WIDTH_SHARE = 25
    const HEIGHT_SHARE = 35

    let remembered = {}
    try {
        const key = document.currentScript?.dataset.key ?? "explorerDock"
        const parsed = JSON.parse(localStorage.getItem(key) ?? "null")
        if (typeof parsed === "object" && parsed !== null) {
            remembered = parsed
        }
    } catch {
        // Storage can be blocked or hold bad JSON: the defaults apply
    }

    const side = SIDES.includes(remembered.side)
        ? remembered.side
        : window.matchMedia("(orientation: portrait)").matches
          ? "bottom"
          : "left"

    const vertical = side === "top" || side === "bottom"
    const rememberedShare = vertical
        ? remembered.heightShare
        : remembered.widthShare
    const share = Number.isFinite(rememberedShare)
        ? rememberedShare
        : vertical
          ? HEIGHT_SHARE
          : WIDTH_SHARE

    document.documentElement.dataset.dockSide = side
    document.documentElement.style.setProperty("--explorer-share", `${share}%`)
})()
