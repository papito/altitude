import { Alpine } from "../lib/alpine.esm.min.js"
import { dropRepeat } from "../common/held-key.js"
import {
    bindPopoverHost,
    closeModal,
    isInDialog,
    isOpenStale,
    settleModalOpenRequest,
    trackModalOpenRequest,
} from "../common/modal.js"
import {
    reportRequestFailure,
    requestFailureOf,
} from "../common/request-failure.js"
import { showWarningSnackBar } from "../common/snackbar.js"
import {
    finalizeDialogOperationRequest,
    settleDialogOperation,
    trackDialogOperationRequest,
} from "../fragments/dialog-operations.js"

export function registerDialogListeners(app) {
    bindPopoverHost()

    Alpine.watch(isOpenStale, (isStale) => {
        if (isStale && closeModal()) {
            showWarningSnackBar("The results changed, so the dialog closed")
        }
    })

    document.addEventListener("keydown", (event) => {
        if (event.key === "Enter" && isInDialog(event.target)) {
            dropRepeat(event)
        }
    })

    // Not on the body: htmx dispatches on `document` once the element that sent
    // the request has left the page, as when its dialog closes meanwhile
    document.addEventListener(
        "htmx:finally:request",
        finalizeDialogOperationRequest,
    )

    document.addEventListener("htmx:before:request", (event) => {
        if (trackModalOpenRequest(event)) {
            return
        }

        trackDialogOperationRequest(event)
    })

    document.addEventListener("htmx:after:request", (event) => {
        const handledAsOpen = settleModalOpenRequest(event, {
            onFailure: (ctx) => {
                if (ctx.onFailure) {
                    ctx.onFailure(requestFailureOf(event))
                    return
                }
                reportRequestFailure(event)
                app.detailUrl?.openFailed()
            },
        })

        if (handledAsOpen) {
            return
        }

        settleDialogOperation(event, { dispatch: app.dispatch.bind(app) })
    })
}
