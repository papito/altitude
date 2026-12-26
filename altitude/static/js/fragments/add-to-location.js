import { dialogSubject } from "./dialog-subject.js"

export function hydrateAddToLocationFragment({ fragmentEl }) {
    const added = dialogSubject(fragmentEl)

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
