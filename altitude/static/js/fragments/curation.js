import { ModalHost, openModal } from "../common/modal.js"

export function hydrateCurationFragment() {
    openModal({
        host: ModalHost.curation,
        title: "Curation",
        focusSelector: "#curation",
    })
}
