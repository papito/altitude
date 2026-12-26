/**
 * Modal dialog fragments: opened in the popover or the general modal host, by where the fragment was
 * swapped in, and registered with the dialog operation lifecycle. A validation response that replaces
 * the form in place is re-hydrated, which re-opens the same host. `data-app-dialog-kind` names a
 * dialog that needs wiring beyond its form.
 */
import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import {
    closeModal,
    isModalOpenActive,
    ModalHost,
    onModalClosed,
    openModal,
} from "../common/modal.js"
import { isSearchOut, searchAgain } from "../search-results/search.js"
import { hydrateAddToAlbumFragment } from "./add-to-album.js"
import { hydrateAddToLocationFragment } from "./add-to-location.js"
import { registerDialogKind } from "./dialog-operations.js"
import { hydrateEditFieldsFragment } from "./edit-fields.js"
import { hydrateExportFragment } from "./export.js"
import { parseFragmentDetail } from "./helpers.js"
import { dialogSubject } from "./dialog-subject.js"
import { hydrateMoveToFolderFragment } from "./move-to-folder.js"
import { hydrateShiftDateFragment } from "./shift-date.js"

// The open each fragment was displayed by, and when
const opens = new WeakMap()

// An operation issued from a modal dialog belongs to the open that displayed it: none is sent once that
// one has closed or given way to another, and only it may be closed or have its form replaced by the
// response.
registerDialogKind("modal", {
    createHandle: (fragmentEl) => {
        const { openId, shownAt } = opens.get(fragmentEl) ?? {}

        return {
            isActive: () => isModalOpenActive(openId),
            shownAt,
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
    opens.set(fragmentEl, { openId, shownAt: performance.now() })

    if (fragmentEl.dataset.appDialogKind === "add-to-location") {
        hydrateAddToLocationFragment({ fragmentEl })
    } else if (fragmentEl.dataset.appDialogKind === "add-to-album") {
        hydrateAddToAlbumFragment({ fragmentEl })
    } else if (fragmentEl.dataset.appDialogKind === "move-to-folder") {
        hydrateMoveToFolderFragment({ fragmentEl })
    } else if (fragmentEl.dataset.appDialogKind === "shift-date") {
        hydrateShiftDateFragment({ fragmentEl })
    } else if (fragmentEl.dataset.appDialogKind === "edit-fields") {
        hydrateEditFieldsFragment({ fragmentEl })
    } else if (fragmentEl.dataset.appDialogKind === "export") {
        hydrateExportFragment({ fragmentEl, openId })
    } else if (fragmentEl.dataset.appDialogKind === "batch-confirm") {
        // The server wrote what the op is and where it goes; the page adds what it is of
        fragmentEl.dataset.appSuccessDetail = JSON.stringify({
            ...parseFragmentDetail(fragmentEl.dataset.appSuccessDetail),
            ...dialogSubject(fragmentEl),
        })
    }

    if (
        fragmentEl.dataset.appDialogSearchAgain === "true" &&
        !Alpine.store(Const.state.selectedAssets).isAllExcluded
    ) {
        searchAgainOnceClosed(openId)
    }
}

/**
 * For a dialog that found nothing to act on where the results on show still hold assets: once it closes
 * their search runs again, which shows what is there now. Without it the Selection would stand, and every
 * further op on it would find nothing too. Where the Exclusions are all the results hold it is not asked
 * for: nothing is left to take of results that are as they were. Nor does the server ask for it where a move or
 * a recycle found External assets alone, which it leaves: the results hold them still. Not while the dialog is
 * open, since results landing under a dialog on the Selection close it (`assets/batch-op.js`), and not where
 * others have landed meanwhile or are on their way.
 */
function searchAgainOnceClosed(openId) {
    const onShow = () => Alpine.store(Const.state.searchParams).shown
    const results = onShow()

    onModalClosed(openId, () => {
        if (onShow() === results && !isSearchOut()) {
            searchAgain()
        }
    })
}
