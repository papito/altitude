import { isRequestSuccessful } from "../common/htmx-events.js"
import { isModalOpenActive } from "../common/modal.js"
import { FAILED_MESSAGE } from "../common/request-failure.js"
import { showErrorSnackBar } from "../common/snackbar.js"

// Chrome silently drops the downloads that a page starts beyond 10 a second
const PAUSE_MS = 250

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

function downloadArchive(formEl) {
    const frameEl = document.createElement("iframe")
    frameEl.hidden = true
    // A second post into one frame would cancel an archive still being prepared
    frameEl.name = `export${Date.now()}`
    document.body.append(frameEl)

    frameEl.addEventListener("load", () => {
        // A download loads no page. The load event of a new frame's empty page
        // can come late, and a browser's error page has no readable document
        if (frameEl.contentDocument?.URL !== "about:blank") {
            showErrorSnackBar(FAILED_MESSAGE)
            frameEl.remove()
        }
    })

    formEl.target = frameEl.name
    formEl.submit()
}
