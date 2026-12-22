import { Const } from "./constants.js"
import {
    getRequestBody,
    getRequestSource,
    setJsonValue,
} from "./common/htmx-events.js"
import { registerSettingsListeners } from "./listeners/settings.js"
import { startNavPage } from "./nav-page.js"

/**
 * The settings pages Defaults and Library overrides. Their one form submits through htmx, so its outcome follows the
 * shared request rules (`listeners/htmx-requests.js`), and swaps itself, so every listener here is delegated from the
 * body. On Library overrides a row carries the value it was saved with (`data-setting-saved`): it is edited while its
 * field holds another.
 */
startNavPage()
registerSettingsListeners()

const settingRow = `[${Const.attributes.settingDefault}]`

function valueOf(field) {
    return field.type === "checkbox" ? String(field.checked) : field.value
}

function isEdited(row) {
    return valueOf(row.querySelector("input")) !== row.dataset.settingSaved
}

// On Library overrides the reset button shows only on a row overridden or edited
function showRevert(row) {
    if (row.dataset.settingSaved === undefined) {
        return
    }

    const overridden = row.hasAttribute(Const.attributes.settingOverridden)
    row.querySelector("[data-app-reset-setting]").hidden =
        !overridden && !isEdited(row)
}

// The reset button fills a field with its default and clears its error mark; the error text stays until Save answers
document.body.addEventListener("click", (event) => {
    const button = event.target.closest("[data-app-reset-setting]")
    if (!button) {
        return
    }

    const setting = button.closest(settingRow)
    const field = setting.querySelector("input")
    const fallback = setting.dataset.settingDefault

    if (field.type === "checkbox") {
        field.checked = fallback === "true"
    } else {
        field.value = fallback
        field.classList.remove("error")
    }
    // Sent even where the field held the Default already: an override may equal the Default by now
    setting.toggleAttribute(Const.attributes.settingReverted, true)

    showRevert(setting)
    // A button that hides drops the focus to the body
    if (button.hidden) {
        field.focus()
    }
})

document.body.addEventListener("input", (event) => {
    const row = event.target.closest(settingRow)
    if (row) {
        row.removeAttribute(Const.attributes.settingReverted)
        showRevert(row)
    }
})

// Library overrides sends only the fields edited, so one left alone keeps following the Default, even a Default
// changed since the page was rendered. One reverted, or edited back to the Default it shows, goes as null, which
// follows the Default as it is at the save.
document.body.addEventListener("htmx:config:request", (event) => {
    const source = getRequestSource(event)
    const body = getRequestBody(event)
    const savedRow = `[${Const.attributes.settingSaved}]`

    for (const row of source?.querySelectorAll(savedRow) ?? []) {
        const field = row.querySelector("input")
        body.delete(field.name)
        if (
            !isEdited(row) &&
            !row.hasAttribute(Const.attributes.settingReverted)
        ) {
            continue
        }

        if (valueOf(field) === row.dataset.settingDefault) {
            setJsonValue(event, field.name, null)
        } else {
            body.set(field.name, valueOf(field))
        }
    }
})
