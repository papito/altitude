import { dialogSubject } from "./dialog-subject.js"

export function hydrateSetLocationFragment({ fragmentEl }) {
    const subject = dialogSubject(fragmentEl)

    const selectEl = fragmentEl.querySelector("select")
    if (!selectEl) {
        return
    }

    const writeDetail = () => {
        fragmentEl.dataset.appSuccessDetail = JSON.stringify({
            locationId: selectEl.value,
            name: selectEl.selectedOptions[0]?.dataset.name ?? null,
            ...subject,
        })
    }

    writeDetail()
    selectEl.addEventListener("change", writeDetail)
}
