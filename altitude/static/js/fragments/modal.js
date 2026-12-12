/**
 * Modal dialog fragments: opened in the popover or the general modal host, by where the fragment was
 * swapped in, and registered with the dialog operation lifecycle. A validation response that replaces
 * the form in place is re-hydrated, which re-opens the same host. `data-app-dialog-kind` names a
 * dialog that needs wiring beyond its form.
 */
import {
    closeModal,
    isModalOpenActive,
    ModalHost,
    openModal,
} from "../common/modal.js"
import { hydrateAddToAlbumFragment } from "./add-to-album.js"
import { hydrateAddToLocationFragment } from "./add-to-location.js"
import { registerDialogKind } from "./dialog-operations.js"
import { parseFragmentDetail } from "./helpers.js"
import { fillSelectionField } from "./selection-field.js"

// The open each fragment was displayed by
const openIds = new WeakMap()

// An operation issued from a modal dialog belongs to the open that displayed it: none is sent once that
// one has closed or given way to another, and only it may be closed or have its form replaced by the
// response.
registerDialogKind("modal", {
    createHandle: (fragmentEl) => {
        const openId = openIds.get(fragmentEl)

        return {
            isActive: () => isModalOpenActive(openId),
            close: () => closeModal(),
        }
    },
})

export function hydrateModalFragment({ fragmentEl }) {
    const openId = openModal({
        host: fragmentEl.closest("#popoverContent")
            ? ModalHost.popover
            : ModalHost.general,
        title: fragmentEl.dataset.appModalTitle,
        focusSelector: fragmentEl.dataset.appDialogAutofocusSelector,
        selectOnFocus: fragmentEl.dataset.appDialogSelectOnFocus === "true",
        returnFocusSelector: fragmentEl.dataset.appDialogReturnFocus,
    })
    openIds.set(fragmentEl, openId)

    if (fragmentEl.dataset.appDialogKind === "add-to-location") {
        hydrateAddToLocationFragment({ fragmentEl })
    } else if (fragmentEl.dataset.appDialogKind === "add-to-album") {
        hydrateAddToAlbumFragment({ fragmentEl })
    } else if (fragmentEl.dataset.appDialogKind === "batch-confirm") {
        // The server wrote what the op is and where it goes; the page adds what it is of
        fragmentEl.dataset.appSuccessDetail = JSON.stringify({
            ...parseFragmentDetail(fragmentEl.dataset.appSuccessDetail),
            ...fillSelectionField(fragmentEl),
        })
    }
}
