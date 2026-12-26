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

const dialogKinds = new Map()

const pendingOperations = new Map()

export function registerDialogKind(fragmentName, { createHandle }) {
    dialogKinds.set(fragmentName, createHandle)
}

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

export function finalizeDialogOperationRequest(event) {
    // htmx skips `htmx:after:request` when the network fails, which would leave
    // the dialog busy and refusing every further submit
    if (takeOperation(event.detail.ctx)) {
        showErrorSnackBar(NO_RESPONSE_MESSAGE)
    }
}

function takeOperation(ctx) {
    const operation = pendingOperations.get(ctx)

    pendingOperations.delete(ctx)
    operation?.fragmentEl.removeAttribute("aria-busy")

    return operation
}

export function isDialogOperationRequest(event) {
    return pendingOperations.has(event.detail.ctx)
}

export function settleDialogOperation(event, { dispatch }) {
    const operation = takeOperation(event.detail.ctx)

    if (!operation) {
        return false
    }

    const stillActive = operation.dialog.isActive()

    if (!isRequestSuccessful(event)) {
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

function extractValidationMessages(responseText) {
    const doc = new DOMParser().parseFromString(responseText, "text/html")

    return [...doc.querySelectorAll("div.error, [data-app-refusal]")]
        .map((el) => el.textContent.trim())
        .filter(Boolean)
        .join(" ")
}
