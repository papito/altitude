import { Const } from "../constants.js"
import { showSuccessSnackBar } from "../common/snackbar.js"

export function registerCustomFieldsListeners() {
    document.body.addEventListener(
        Const.events.customFieldsChanged,
        (event) => {
            showSuccessSnackBar(event.detail.message)
            const { appCustomFieldsUrl } = document.querySelector(
                "[data-app-custom-fields-url]",
            ).dataset
            htmx.ajax("GET", appCustomFieldsUrl, {
                target: "#customFields",
                swap: "outerHTML",
            })
        },
    )
}
