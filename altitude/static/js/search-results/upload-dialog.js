import { bytesOf } from "../common/byte-count.js"
import { askInDialog, closeChoiceDialog } from "../common/choice-dialog.js"
import { getHttpErrorMessage } from "../http/client.js"
import { entriesOfDrop } from "../import/chosen-files.js"

const DIALOG_ID = "uploadVersionDialog"

export async function askForUpload({ accept, send, pageOf, failLater }) {
    const dialogEl = document.getElementById(DIALOG_ID)
    const partOf = (name) => dialogEl.querySelector(`[data-app-upload-${name}]`)
    const formEl = dialogEl.querySelector("form")
    const { file: fileEl, comment: commentEl } = formEl.elements
    const closed = new AbortController()
    let request = null
    let isSent = false

    formEl.reset()
    fileEl.accept = accept
    showProgress(null)
    showReason("")
    showTooLong(false)

    const on = (el, type, listener) =>
        el.addEventListener(type, listener, { signal: closed.signal })
    on(formEl, "submit", submit)
    on(fileEl, "change", () => showReason(""))
    on(commentEl, "input", () => showTooLong(false))
    on(dialogEl, "dragover", (event) => event.preventDefault())
    on(dialogEl, "drop", drop)

    await askInDialog(dialogEl)
    closed.abort()
    if (!isSent) {
        request?.abort()
    }

    async function submit(event) {
        event.preventDefault()
        if (request) {
            return
        }
        const length = [...commentEl.value.normalize().trim()].length
        if (length > Number(commentEl.dataset.maxLength)) {
            showTooLong(true)
            commentEl.focus()
            return
        }
        request = new AbortController()
        isSent = false
        const { signal } = request
        const [file] = fileEl.files
        showReason("")
        showProgress({ loaded: 0, total: file.size })
        try {
            await send({
                file,
                comment: commentEl.value,
                signal,
                onUploadProgress: ({ loaded, total }) => {
                    isSent = loaded === total
                    showProgress({ loaded, total })
                },
            })
            if (!closed.signal.aborted) {
                closeChoiceDialog()
            }
        } catch (error) {
            if (!closed.signal.aborted) {
                showProgress(null)
                showRefusal(error)
            } else if (!signal.aborted) {
                failLater(error)
            }
        } finally {
            request = null
        }
    }

    function drop(event) {
        event.preventDefault()
        if (request) {
            return
        }
        const entries = entriesOfDrop(event.dataTransfer)
        if (entries.length === 1 && entries[0].isFile) {
            fileEl.files = event.dataTransfer.files
            showReason("")
        } else {
            showReason("Drop one file")
        }
    }

    function showProgress(progress) {
        if (closed.signal.aborted) {
            return
        }
        const isSending = progress !== null
        fileEl.disabled = isSending
        commentEl.readOnly = isSending
        partOf("send").setAttribute("aria-disabled", String(isSending))
        partOf("cancel").textContent = isSent && isSending ? "Close" : "Cancel"
        partOf("progress").hidden = !isSending
        if (!isSending) {
            partOf("state").textContent = ""
            return
        }
        const { loaded, total } = progress
        const barEl = partOf("progress").querySelector("progress")
        if (isSent) {
            barEl.removeAttribute("value")
        } else {
            barEl.max = total
            barEl.value = loaded
        }
        partOf("bytes").textContent = isSent ? "" : bytesOf(loaded, total)
        partOf("state").textContent = isSent
            ? "Adding the new version. It can no longer be cancelled, but you can close this dialog."
            : "Uploading…"
    }

    function showRefusal(error) {
        const { state, assetId = null } = error.response?.data ?? {}
        const reason = getHttpErrorMessage(error)
        showReason(
            state
                ? `${reason} Upload again to add your file on top of it.`
                : reason,
            { isOfFile: error.response?.status === 400, assetId },
        )
    }

    function showReason(reason, { isOfFile = false, assetId = null } = {}) {
        const refusalEl = partOf("refusal")
        refusalEl.hidden = !reason
        refusalEl.querySelector("span").textContent = reason
        const linkEl = refusalEl.querySelector("a")
        linkEl.hidden = !assetId
        linkEl.href = assetId ? pageOf(assetId) : ""
        markRefused(fileEl, isOfFile)
    }

    function showTooLong(isTooLong) {
        partOf("comment-refusal").hidden = !isTooLong
        markRefused(commentEl, isTooLong)
    }

    function markRefused(el, isRefused) {
        el.classList.toggle("error", isRefused)
        el.setAttribute("aria-invalid", String(isRefused))
    }
}
