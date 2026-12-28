import { dialogSubject } from "./dialog-subject.js"

export function hydrateDialogTarget({ fragmentEl, idKey, newTargetSelector }) {
    const subject = dialogSubject(fragmentEl)

    const selectEl = fragmentEl.querySelector("select")
    const newTargetEl = fragmentEl.querySelector(newTargetSelector)
    if (!selectEl || !newTargetEl) {
        return
    }

    const writeDetail = () => {
        fragmentEl.dataset.appSuccessDetail = JSON.stringify({
            [idKey]: selectEl.value || null,
            name: selectEl.selectedOptions[0]?.dataset.name ?? null,
            ...subject,
        })
    }

    writeDetail()
    selectEl.addEventListener("change", () => {
        const creating = selectEl.value === ""
        newTargetEl.hidden = !creating
        writeDetail()

        if (creating) {
            newTargetEl.querySelector("input").focus()
        }
    })
}
