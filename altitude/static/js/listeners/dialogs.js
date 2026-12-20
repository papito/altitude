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

/**
 * htmx lifecycle wiring for requests that open a modal and for operations submitted from a dialog.
 * Registered on `document`, not `document.body`: htmx dispatches on the document once the issuing
 * element has left the DOM, as a dialog closed or replaced mid-operation has.
 */
export function registerDialogListeners(app) {
    bindPopoverHost()

    // What a dialog was asked for can change under it with nobody pressing anything: results that a listener
    // searched for land, or an action settles that takes an asset away. It closes in the turn of the change,
    // so no later press confirms it (`trackDialogOperationRequest`); what it had submitted goes on
    Alpine.watch(isOpenStale, (isStale) => {
        if (isStale && closeModal()) {
            showWarningSnackBar("The results changed, so the dialog closed")
        }
    })

    // Enter held since the press that opened a dialog, or that one of its buttons took, presses nothing in it
    document.addEventListener("keydown", (event) => {
        if (event.key === "Enter" && isInDialog(event.target)) {
            dropRepeat(event)
        }
    })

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
            // An `onFailure` option of `htmx.ajax` replaces the shared report, which shows a refusal the server
            // words (a 403 for a Permission not held)
            onFailure: (ctx) => {
                if (ctx.onFailure) {
                    ctx.onFailure(requestFailureOf(event))
                    return
                }
                reportRequestFailure(event)
                // Asset detail's URL exists on the main page alone
                app.detailUrl?.openFailed()
            },
        })

        if (handledAsOpen) {
            return
        }

        settleDialogOperation(event, { dispatch: app.dispatch.bind(app) })
    })
}
