import { buildChoiceMenuCtrl } from "./context-menu-markup.js"

export function ensureChoiceMenus(root) {
    if (!(root instanceof Element || root instanceof Document)) {
        return
    }

    root.querySelectorAll("[data-choice-menu]").forEach((hostEl) => {
        if (hostEl.querySelector(".choice-menu-ctrl")) {
            return
        }

        buildChoiceMenuCtrl(hostEl)
    })
}
