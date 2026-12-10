import {
    getRequestPath,
    getResponseHeader,
    getResponseStatus,
    getResponseText,
} from "./htmx-events.js"
import { isUnauthorized } from "./session.js"
import { showErrorSnackBar, showWarningSnackBar } from "./snackbar.js"

/** A failed htmx request, reported as `reportFailure` says */
export function reportRequestFailure(event) {
    reportFailure({
        status: getResponseStatus(event),
        contentType: getResponseHeader(event, "Content-Type"),
        text: getResponseText(event),
        path: getRequestPath(event),
    })
}

/**
 * The one rule for a failed answer, whichever client sent the request (htmx, or axios for the TODO
 * rows): a plain-text 409 or 403 is a refusal the server words for the user
 * (`BaseController.answering`) and is shown as its text, a conflict as a warning; any other failure
 * names the request's path and its status. A 401 is not reported: the window is already on its way
 * to the login.
 */
export function reportFailure({ status, contentType, text, path }) {
    if (isUnauthorized(status)) {
        return
    }
    const reason = typeof text === "string" ? text.trim() : ""
    const plainText = String(contentType ?? "")
        .toLowerCase()
        .startsWith("text/plain")

    if (plainText && reason && status === 409) {
        showWarningSnackBar(reason)
    } else if (plainText && reason && status === 403) {
        showErrorSnackBar(reason)
    } else {
        showErrorSnackBar(`Error for request to ${path}. HTTP ${status}`)
    }
}
