import { Alpine } from "./lib/alpine.esm.min.js"
import { contextMenu } from "./alpine/components/context-menu.js"
import { dateRange } from "./alpine/components/date-range.js"
import { filterCombobox } from "./alpine/components/filter-combobox.js"
import { localTime } from "./alpine/components/local-time.js"
import { searchPanel } from "./alpine/components/search-panel.js"
import { ensureChoiceMenus } from "./common/choice-menus.js"
import { findFragmentRoots } from "./fragments/helpers.js"
import { hydrateModalFragment } from "./fragments/modal.js"
import { registerAccountListeners } from "./listeners/account.js"
import { registerDialogListeners } from "./listeners/dialogs.js"
import { registerHtmxRequestListeners } from "./listeners/htmx-requests.js"
import { bindSearchInput } from "./search-results/search-input.js"
import { bindSearchPanel } from "./search-results/search-panel.js"
import { registerHtmlCommonBindings } from "./stores/html-common.js"

export function startNavPage() {
    registerHtmlCommonBindings()
    Alpine.data("contextMenu", contextMenu)
    Alpine.data("localTime", localTime)
    Alpine.data("searchPanel", searchPanel)
    Alpine.data("filterCombobox", filterCombobox)
    Alpine.data("dateRange", dateRange)

    const app = {
        dispatch(eventName, detail = {}) {
            document.body.dispatchEvent(new CustomEvent(eventName, { detail }))
        },
        hydrateFragments(root) {
            findFragmentRoots(root, "modal").forEach((fragmentEl) => {
                hydrateModalFragment({ fragmentEl })
            })
            ensureChoiceMenus(root)
        },
    }

    registerHtmxRequestListeners(app)
    registerDialogListeners(app)
    registerAccountListeners()

    ensureChoiceMenus(document)
    Alpine.start()
    bindSearchInput()
    bindSearchPanel()

    return app
}
