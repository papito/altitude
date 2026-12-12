import { fillSelectionField } from "./selection-field.js"

/**
 * The Add to location dialog, for picked assets or over a whole search (the select is found by its
 * tag, as in the Add to album dialog). The success detail names the chosen Location by its bare name (not
 * the option's `Category › Name` label) so the snackbar can name it after the dialog is gone, and what is
 * added (`fillSelectionField`): picked assets, whose TODO rows can change, or a whole search, which names
 * none. The detail is read when the request is issued, so it follows the select rather than being written
 * on submit.
 */
export function hydrateAddToLocationFragment({ fragmentEl }) {
    const added = fillSelectionField(fragmentEl)

    const selectEl = fragmentEl.querySelector("select")
    if (!selectEl) {
        return
    }

    const writeDetail = () => {
        fragmentEl.dataset.appSuccessDetail = JSON.stringify({
            locationId: selectEl.value,
            name: selectEl.selectedOptions[0]?.dataset.name ?? null,
            ...added,
        })
    }

    writeDetail()
    selectEl.addEventListener("change", writeDetail)
}
