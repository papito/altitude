import { startSetupBackground } from "./setup-background/setup-background.js"
import {
    getRequestSource,
    getResponseHeader,
    getResponseStatus,
    getResponseText,
} from "./common/htmx-events.js"

const SETUP_FAILED = "Setup failed. The server log says why."
const NO_ANSWER = "The server did not respond. Please try again."

startSetupBackground(document.getElementById("setupBackground"))

const serverErrorEl = document.getElementById("serverError")

document.body.addEventListener("htmx:before:request", (event) => {
    serverErrorEl.hidden = true
    getRequestSource(event).setAttribute("aria-busy", "true")
})

// htmx fires no `htmx:after:request` when the server does not answer
document.body.addEventListener("htmx:finally:request", (event) => {
    getRequestSource(event).removeAttribute("aria-busy")
    const reason = failureOf(event)
    if (reason) {
        serverErrorEl.textContent = reason
        serverErrorEl.hidden = false
        serverErrorEl.scrollIntoView({ block: "nearest" })
    }
})

// The body would not hear it: the submitted form is replaced by then, and htmx
// dispatches the events of an element that left the page on `document`
document.addEventListener("htmx:after:settle", () => {
    document
        .querySelector("#setupForm div:has(> div.error) > :is(input, select)")
        ?.focus()
})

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
