import { Alpine } from "../../lib/alpine.esm.min.js"
import { addFolderDialog } from "./add-folder-dialog.js"
import { contextMenu } from "./context-menu.js"
import { curation } from "./curation.js"
import { dateRange } from "./date-range.js"
import { editPanel } from "./edit-panel.js"
import { externalFolderForm } from "./external-folder-form.js"
import { externalHistory } from "./external-history.js"
import { faceCombobox } from "./face-combobox.js"
import { filterCombobox } from "./filter-combobox.js"
import { initDateGroupSelectable } from "./date-group-selectable.js"
import { localTime } from "./local-time.js"
import { mergeSuggestions } from "./merge-suggestions.js"
import { peopleTab } from "./people-tab.js"
import { searchPanel } from "./search-panel.js"
import { sortOutOfTriage } from "./sort-out-of-triage.js"
import { viewSettings } from "./view-settings.js"

// Referenced by name from Twirl templates
window.initDateGroupSelectable = initDateGroupSelectable

Alpine.data("contextMenu", contextMenu)

Alpine.data("localTime", localTime)

Alpine.data("viewSettings", viewSettings)

Alpine.data("peopleTab", peopleTab)

Alpine.data("mergeSuggestions", mergeSuggestions)

Alpine.data("curation", curation)

Alpine.data("faceCombobox", faceCombobox)

Alpine.data("editPanel", editPanel)

Alpine.data("sortOutOfTriage", sortOutOfTriage)

Alpine.data("addFolderDialog", addFolderDialog)

Alpine.data("externalFolderForm", externalFolderForm)

Alpine.data("externalHistory", externalHistory)

// The advanced search panel's, which the nav loads on every page; nav-page.js registers them
// for the pages outside the app
Alpine.data("searchPanel", searchPanel)
Alpine.data("filterCombobox", filterCombobox)
Alpine.data("dateRange", dateRange)
