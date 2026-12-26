import { dialogSubject } from "./dialog-subject.js"

export function hydrateAddToAlbumFragment({ fragmentEl }) {
    const added = dialogSubject(fragmentEl)

    const selectEl = fragmentEl.querySelector("select")
    const newAlbumEl = fragmentEl.querySelector("#newAlbum")
    if (!selectEl || !newAlbumEl) {
        return
    }

    const nameEl = newAlbumEl.querySelector("input")

    const writeDetail = () => {
        fragmentEl.dataset.appSuccessDetail = JSON.stringify({
            albumId: selectEl.value || null,
            name: selectEl.selectedOptions[0]?.dataset.name ?? null,
            ...added,
        })
    }

    writeDetail()
    selectEl.addEventListener("change", () => {
        const creating = selectEl.value === ""
        newAlbumEl.hidden = !creating
        writeDetail()

        if (creating) {
            nameEl?.focus()
        }
    })
}
