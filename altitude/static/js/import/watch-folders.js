import { Const } from "../constants.js"
import { showInfoSnackBar, showSuccessSnackBar } from "../common/snackbar.js"
import { readAgain } from "../import-status.js"

const LIST_ID = "watchFolderList"

const RETRY_MS = 1000

let isWaiting = false

export function registerWatchFolders() {
    if (!document.getElementById(LIST_ID)) {
        return
    }

    document.body.addEventListener(
        Const.events.watchFoldersChanged,
        ({ detail }) => {
            if (detail?.message) {
                const show = detail.pending
                    ? showInfoSnackBar
                    : showSuccessSnackBar
                show(detail.message)
            }
            readCards()
        },
    )
}

function readCards() {
    const list = document.getElementById(LIST_ID)
    if (!list) {
        return
    }

    const isInUse =
        list.querySelector(".context-menu:popover-open") ||
        document.querySelector("#popoverDialog:popover-open")
    if (!isInUse) {
        isWaiting = false
        readAgain(list)
    } else if (!isWaiting) {
        isWaiting = true
        setTimeout(() => {
            isWaiting = false
            readCards()
        }, RETRY_MS)
    }
}
