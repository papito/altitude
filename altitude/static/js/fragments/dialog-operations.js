/**
 * Lifecycle of the operations dialogs submit. An operation is captured at `htmx:before:request`,
 * while its dialog is still in the DOM, and settled at `htmx:after:request` even when the dialog has
 * since closed or been replaced: the success event always fires, its declared detail merged with the
 * server's `App-Success-Detail` header, but only the still active initiating dialog is closed or has
 * its form replaced by the response, which a refusal does and a success that has more to say. A refused
 * submit is reported, unless the fragment's `data-app-failure-event` names an event to dispatch with
 * `{ failure, close }`, whose `close` acts only while the dialog is still active; one with no answer always
 * is. A success that redirects does so from the active dialog alone. Once that has closed, a snackbar says
 * the fragment's `data-app-closed-message` and offers to go there. While an operation is out its fragment
 * is `aria-busy`, which shows the spinner of the general modal or the popover dialog after a second
 * (`core.css`).
 */
import { Const } from "../constants.js"
import {
    getResponseHeader,
    getResponseRedirect,
    getResponseRetarget,
    getResponseText,
    isRequestSuccessful,
} from "../common/htmx-events.js"
import {
    NO_RESPONSE_MESSAGE,
    reportRequestFailure,
    requestFailureOf,
} from "../common/request-failure.js"
import { isStrayPress } from "../common/stray-press.js"
import {
    showErrorSnackBar,
    showSuccessSnackBar,
    showWarningSnackBar,
} from "../common/snackbar.js"
import { parseFragmentDetail, readSuccessEvent } from "./helpers.js"

// fragment kind -> `createHandle(fragmentEl)` returning that dialog's `{ isActive, shownAt, close }`
const dialogKinds = new Map()

// htmx request context -> operation captured when the request was issued
const pendingOperations = new Map()

export function registerDialogKind(fragmentName, { createHandle }) {
    dialogKinds.set(fragmentName, createHandle)
}

/**
 * `htmx:before:request` hook: captures an operation issued from a dialog fragment, or drops the
 * request when that fragment already has one pending, or is of a dialog that has closed: the browser
 * draws it a moment longer, and a press that lands then would confirm what the close took back. Nor is
 * one sent by a press that was not made for the dialog (`common/stray-press.js`), so that no dialog
 * deletes anything on the double click that opened it. Returns whether it came from a dialog.
 *
 * A second request from the same element gets here only once the first has settled, since htmx queues it
 * behind that one (its default `hx-sync`). It is dropped if the first closed the dialog, and after a
 * refusal it runs as an operation of its own. An element whose operation must not be sent again by a press
 * made while it is out declares `hx-sync="drop"`.
 */
export function trackDialogOperationRequest(event) {
    const ctx = event.detail.ctx
    const fragmentEl = findDialogFragment(ctx.sourceElement)

    if (!fragmentEl) {
        return false
    }

    if (hasPendingOperation(fragmentEl)) {
        console.debug("Dropping repeated submission while one is pending")
        event.preventDefault()
        return true
    }

    const dialog = dialogKinds.get(fragmentEl.dataset.appFragment)(fragmentEl)

    if (!dialog.isActive()) {
        console.debug("Dropping a submission of a dialog that has closed")
        event.preventDefault()
        return true
    }

    if (isStrayPress(ctx.sourceEvent, dialog.shownAt)) {
        console.debug("Dropping a submission by a press not made for it")
        event.preventDefault()
        return true
    }

    pendingOperations.set(ctx, {
        dialog,
        fragmentEl,
        successEvent: readSuccessEvent(fragmentEl, ctx.sourceElement),
        failureEvent: fragmentEl.dataset.appFailureEvent,
        closedMessage: fragmentEl.dataset.appClosedMessage,
    })
    fragmentEl.setAttribute("aria-busy", "true")

    return true
}

/** Clear unfinished operations even when a network failure skipped `htmx:after:request`. */
export function finalizeDialogOperationRequest(event) {
    if (takeOperation(event.detail.ctx)) {
        showErrorSnackBar(NO_RESPONSE_MESSAGE)
    }
}

/** The operation `ctx` was pending as, no longer pending; undefined for any other request */
function takeOperation(ctx) {
    const operation = pendingOperations.get(ctx)

    pendingOperations.delete(ctx)
    operation?.fragmentEl.removeAttribute("aria-busy")

    return operation
}

export function isDialogOperationRequest(event) {
    return pendingOperations.has(event.detail.ctx)
}

/**
 * `htmx:after:request` hook: completes a tracked operation; returns whether the event belonged to
 * one. Runs before htmx swaps, so cancelling the event keeps a stale response from a newer dialog.
 */
export function settleDialogOperation(event, { dispatch }) {
    const operation = takeOperation(event.detail.ctx)

    if (!operation) {
        return false
    }

    const stillActive = operation.dialog.isActive()

    if (!isRequestSuccessful(event)) {
        // Error bodies are never swapped (htmx `noSwap` config), so feedback comes from here
        if (operation.failureEvent) {
            dispatch(operation.failureEvent, {
                failure: requestFailureOf(event),
                close: () => {
                    if (operation.dialog.isActive()) {
                        operation.dialog.close()
                    }
                },
            })
        } else {
            reportRequestFailure(event)
        }
        return true
    }

    const successDetail = getResponseHeader(
        event,
        Const.http.successDetailHeader,
    )
    const isRetargeted = Boolean(getResponseRetarget(event))

    // A response retargeted at the submitting form with no success detail is a validation failure,
    // not a completed operation: it swaps into the active dialog, or is reported and dropped.
    if (isRetargeted && !successDetail) {
        if (!stillActive) {
            event.preventDefault()
            showWarningSnackBar(
                extractValidationMessages(getResponseText(event)) ||
                    "Action couldn’t be completed.",
            )
        }
        return true
    }

    if (operation.successEvent) {
        dispatch(operation.successEvent.name, {
            ...operation.successEvent.detail,
            ...parseFragmentDetail(successDetail),
        })
    }

    // With the detail it is one that was carried out and has more to say (`dialogOutcomeResponse`): it
    // takes the form's place in the dialog, which stays open
    if (isRetargeted) {
        if (!stillActive) {
            event.preventDefault()
        }
        return true
    }

    const redirectUrl = getResponseRedirect(event)
    if (stillActive) {
        operation.dialog.close()
    } else if (redirectUrl) {
        // The user has gone on to something else, such as an upload, which leaving the page would end
        event.preventDefault()
        showSuccessSnackBar(operation.closedMessage, {
            label: "Open",
            run: () => window.location.assign(redirectUrl),
        })
    }

    return true
}

function findDialogFragment(sourceEl) {
    const selector = [...dialogKinds.keys()]
        .map((fragmentName) => `[data-app-fragment="${fragmentName}"]`)
        .join(", ")

    return (selector && sourceEl?.closest?.(selector)) || null
}

function hasPendingOperation(fragmentEl) {
    return [...pendingOperations.values()].some(
        (operation) => operation.fragmentEl === fragmentEl,
    )
}

/** Why a form was refused, as its answer says it: under its fields, or in a notice that a refusal alone has */
function extractValidationMessages(responseText) {
    const doc = new DOMParser().parseFromString(responseText, "text/html")

    return [...doc.querySelectorAll("div.error, [data-app-refusal]")]
        .map((el) => el.textContent.trim())
        .filter(Boolean)
        .join(" ")
}
