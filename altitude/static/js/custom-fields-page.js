import { Alpine } from "./lib/alpine.esm.min.js"
import { customFieldForm } from "./alpine/components/custom-field-form.js"
import { customFieldsPage } from "./alpine/components/custom-fields-page.js"
import { registerCustomFieldsListeners } from "./listeners/custom-fields.js"
import { startNavPage } from "./nav-page.js"

/** The Custom fields page: its components registered before `startNavPage()`. */
Alpine.data("customFieldsPage", customFieldsPage)
Alpine.data("customFieldForm", customFieldForm)

startNavPage()
registerCustomFieldsListeners()
