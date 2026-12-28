import { Const } from "./constants.js"
import {
    getRequestBody,
    getRequestSource,
    setJsonValue,
} from "./common/htmx-events.js"
import { registerSettingsListeners } from "./listeners/settings.js"
import { startNavPage } from "./nav-page.js"

startNavPage()
registerSettingsListeners()

const settingRow = `[${Const.attributes.settingDefault}]`

function valueOf(field) {
    return field.type === "checkbox" ? String(field.checked) : field.value
}

function isEdited(row) {
    return valueOf(row.querySelector("input")) !== row.dataset.settingSaved
}

function showRevert(row) {
    const button = row.querySelector("[data-app-reset-setting]")
    if (!button || row.dataset.settingSaved === undefined) {
        return
    }

    const overridden = row.hasAttribute(Const.attributes.settingOverridden)
    button.hidden = !overridden && !isEdited(row)
}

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
    setting.toggleAttribute(Const.attributes.settingReverted, true)

    showRevert(setting)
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
