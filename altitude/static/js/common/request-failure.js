import {
    getRequestPath,
    getResponseHeader,
    getResponseStatus,
    getResponseText,
} from "./htmx-events.js"
import { isUnauthorized } from "./session.js"
import { showErrorSnackBar, showWarningSnackBar } from "./snackbar.js"

export const NO_RESPONSE_MESSAGE =
    "The server did not respond. Please try again."
export const FAILED_MESSAGE =
    "The server could not complete the request. Please try again."

export function reportRequestFailure(event) {
    reportFailure(requestFailureOf(event))
}

export function requestFailureOf(event) {
    return {
        status: getResponseStatus(event),
        contentType: getResponseHeader(event, "Content-Type"),
        text: getResponseText(event),
        path: getRequestPath(event),
    }
}

export function reportHttpFailure(error) {
    const { status, headers, data } = error?.response ?? {}
    reportFailure({
        status,
        contentType: headers?.["content-type"],
        text: data,
        path: error?.config?.url,
    })
}

export function reportUnaskedReadFailure(error) {
    if (error?.response) {
        reportHttpFailure(error)
    } else {
        console.error("Reading %s got no answer", error?.config?.url, error)
    }
}

export function reportFailure({ status, contentType, text, path }, fallback) {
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
    } else if (status === undefined) {
        console.error(`No response from the server for ${path}`)
        showErrorSnackBar(fallback || NO_RESPONSE_MESSAGE)
    } else {
        console.error(`Request to ${path} failed (HTTP ${status})`)
        showErrorSnackBar(fallback || FAILED_MESSAGE)
    }
}
