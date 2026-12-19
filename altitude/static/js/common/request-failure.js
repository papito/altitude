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
 * rows). A plain-text 403, 409 or 503 is worded by the server for the user and is shown as its text:
 * a 403 or 409 is a refusal (`BaseController.answering`), a conflict shown as a warning, and a 503 a
 * read past the time limit (`BaseController.timedOut`, "The search took too long"). Any other
 * failure, a 503 with no text among them (a stopping server's), names the request's path and its
 * status, or that no answer came (no `status`: the server stopped, the connection was lost). A
 * 401 is not reported: the window is already on its way to the login.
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
