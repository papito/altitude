import { startSetupBackground } from "./setup-background/setup-background.js"
import {
    getRequestSource,
    getResponseHeader,
    getResponseStatus,
    getResponseText,
} from "./common/htmx-events.js"

const SETUP_FAILED = "Setup failed. The server log says why."
const NO_ANSWER = "The server did not respond. Please try again."

/**
 * The setup page. Its form submits through htmx and json-enc.js, loaded as plain scripts. The page has no snackbar, so a
 * submission that fails is told in its message row.
 */
startSetupBackground(document.getElementById("setupBackground"))

const serverErrorEl = document.getElementById("serverError")

document.body.addEventListener("htmx:before:request", (event) => {
    serverErrorEl.hidden = true
    getRequestSource(event).setAttribute("aria-busy", "true")
})

// Fired whether or not an answer came: `htmx:after:request` is skipped where none did
document.body.addEventListener("htmx:finally:request", (event) => {
    getRequestSource(event).removeAttribute("aria-busy")
    const reason = failureOf(event)
    if (reason) {
        serverErrorEl.textContent = reason
        serverErrorEl.hidden = false
        // The form can be taller than the window, with its button far below the message
        serverErrorEl.scrollIntoView({ block: "nearest" })
    }
})

// A refused form has taken the place of the submitted one, whose disabled button lost the focus: the first refused field gets
// it, as in a dialog. Heard on the document, as the submitted form has left it
document.addEventListener("htmx:after:settle", () => {
    document
        .querySelector("#setupForm div:has(> div.error) > :is(input, select)")
        ?.focus()
})

/** Why the submission failed, or null. Only the route's own refusals, plain-text 400s, are written for people. */
function failureOf(event) {
    const status = getResponseStatus(event)
    if (status === undefined) {
        return NO_ANSWER
    }
    if (status < 400) {
        return null
    }
    const isText = String(getResponseHeader(event, "Content-Type") ?? "")
        .toLowerCase()
        .startsWith("text/plain")
    const text = String(getResponseText(event) ?? "").trim()
    return status === 400 && isText && text ? text : SETUP_FAILED
}
