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

const opens = new WeakMap()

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

function searchAgainOnceClosed(openId) {
    const onShow = () => Alpine.store(Const.state.searchParams).shown
    const results = onShow()

    onModalClosed(openId, () => {
        if (onShow() === results && !isSearchOut()) {
            searchAgain()
        }
    })
}
