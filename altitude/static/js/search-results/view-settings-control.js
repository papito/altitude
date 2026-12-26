import { buildDialogTriggerCtrl } from "../common/context-menu-markup.js"

export function ensureViewSettingsControl(fragmentEl) {
    const hostEl = fragmentEl.querySelector("#viewSettingsActions")

    if (!hostEl || hostEl.childElementCount > 0) {
        return
    }

    hostEl.appendChild(
        buildDialogTriggerCtrl({
            triggerId: "viewSettingsBtn",
            panelId: "viewSettingsMenu",
            dialogId: "viewSettingsDialog",
            label: "View",
            iconClass: "fas fa-cog",
            url: `/htmx/view-settings/r/${fragmentEl.dataset.resultsRepoId}/dialogs/view-settings`,
            buttonClass: "action-button small",
        }),
    )

    htmx.process(hostEl)
}
