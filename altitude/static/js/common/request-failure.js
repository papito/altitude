import {
    getRequestPath,
    getResponseHeader,
    getResponseStatus,
    getResponseText,
} from "./htmx-events.js"
import { isUnauthorized } from "./session.js"
import { showErrorSnackBar, showWarningSnackBar } from "./snackbar.js"

export function reportRequestFailure(event) {
    reportFailure({
        status: getResponseStatus(event),
        contentType: getResponseHeader(event, "Content-Type"),
        text: getResponseText(event),
        path: getRequestPath(event),
    })
}

/**
 * Plain-text refusals and timeouts carry a message written for the user. The clients handle login
 * redirects on 401, so a snackbar is unnecessary.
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
    } else if (plainText && reason && (status === 403 || status === 503)) {
        showErrorSnackBar(reason)
    } else {
        const why =
            status === undefined
                ? "No answer from the server"
                : `HTTP ${status}`
        showErrorSnackBar(`Error for request to ${path}. ${why}`)
    }
}
