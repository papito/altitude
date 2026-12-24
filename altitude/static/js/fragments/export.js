import { isRequestSuccessful } from "../common/htmx-events.js"
import { isModalOpenActive } from "../common/modal.js"
import { FAILED_MESSAGE } from "../common/request-failure.js"
import { showErrorSnackBar } from "../common/snackbar.js"

// Chrome silently drops the downloads that a page starts beyond 10 in one second
const PAUSE_MS = 250

/**
 * The dialog of an Export: offers separate files only with a card that allows them, shows the archive's name, and starts the
 * download, which the browser itself receives. The page cannot read why a download is refused, so the form is first submitted to
 * a check, and the download starts once that passes. With nothing to export the dialog has no field.
 */
export function hydrateExportFragment({ fragmentEl, openId }) {
    const separateEl = fragmentEl.querySelector("[data-app-export-separate]")
    if (!separateEl) {
        return
    }

    const { layout, format } = fragmentEl.elements
    const reasonEls = [
        ...fragmentEl.querySelectorAll("[data-app-export-reason]"),
    ]
    const savesAsEl = fragmentEl.querySelector("[data-app-export-saves-as]")
    const archiveNameEl = savesAsEl.querySelector("output")

    fragmentEl.addEventListener("change", () => {
        reasonEls.forEach((el) => {
            el.hidden = el.dataset.appExportReason !== layout.value
        })
        separateEl.disabled = reasonEls.some((el) => !el.hidden)
        if (separateEl.disabled && separateEl.checked) {
            format.value = "zip"
        }

        savesAsEl.hidden = separateEl.checked
        if (!separateEl.checked) {
            archiveNameEl.value = [...format].find(
                (el) => el.checked,
            ).dataset.appArchiveName
        }
    })

    fragmentEl.addEventListener("htmx:after:request", (event) => {
        if (!isRequestSuccessful(event) || !isModalOpenActive(openId)) {
            return
        }

        if (separateEl.checked) {
            downloadFiles(JSON.parse(fragmentEl.dataset.appExportFiles))
        } else {
            downloadArchive(fragmentEl)
        }
    })
}

async function downloadFiles(urls) {
    for (const url of urls) {
        const linkEl = document.createElement("a")
        linkEl.href = url
        linkEl.download = ""
        linkEl.click()
        await new Promise((resolve) => setTimeout(resolve, PAUSE_MS))
    }
}

/**
 * Posts the form into a hidden frame, so that a refusal does not replace the page. A download loads nothing there, so a page that
 * does load is a failure since the check: a refusal, the login page or the browser's own error page. Each archive has its own
 * frame, as a second post into one would cancel the first while the server prepares it.
 */
function downloadArchive(formEl) {
    const frameEl = document.createElement("iframe")
    frameEl.hidden = true
    frameEl.name = `export${Date.now()}`
    document.body.append(frameEl)

    frameEl.addEventListener("load", () => {
        // The empty page a new frame starts with, whose load event can come late. A page the frame may not show has no document
        if (frameEl.contentDocument?.URL !== "about:blank") {
            showErrorSnackBar(FAILED_MESSAGE)
            frameEl.remove()
        }
    })

    formEl.target = frameEl.name
    formEl.submit()
}
