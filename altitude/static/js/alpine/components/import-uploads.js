import { Const } from "../../constants.js"
import { showErrorSnackBar } from "../../common/snackbar.js"
import { getHttpErrorMessage } from "../../http/client.js"
import {
    entriesOfDrop,
    filesOfEntries,
    filesOfInput,
    uploadOf,
} from "../../import/chosen-files.js"
import { runUpload } from "../../import/upload-run.js"

const BYTE_UNITS = ["B", "KB", "MB", "GB", "TB"]

function bytesOf(sent, total) {
    const unit = Math.min(
        BYTE_UNITS.length - 1,
        Math.floor(Math.log(Math.max(total, 1)) / Math.log(1024)),
    )
    const inUnit = (bytes) =>
        (bytes / 1024 ** unit).toLocaleString(undefined, {
            maximumFractionDigits: unit < 2 ? 0 : 1,
        })

    return `${inUnit(sent)} of ${inUnit(total)} ${BYTE_UNITS[unit]}`
}

function filesOf(count) {
    return count === 1 ? "1 file" : `${count.toLocaleString()} files`
}

function newSection() {
    return {
        sorting: false,
        destination: null,
        lacksDestination: false,
        over: false,
        notice: "",
        warns: false,
    }
}

export function importUploads() {
    let canceller = null

    return {
        sections: { file: newSection(), folder: newSection() },
        running: null,

        get importsUrl() {
            return this.$root.dataset.appImportsUrl
        },

        get ignored() {
            return JSON.parse(this.$root.dataset.appIgnoredFiles)
        },

        get isBusy() {
            return this.running !== null
        },

        get takesNone() {
            return this.isBusy || "appUploadsClosed" in this.$root.dataset
        },

        get isCancelling() {
            return this.running?.cancelled ?? false
        },

        isRunning(kind) {
            return this.running?.kind === kind
        },

        isSorting(kind) {
            return this.sections[kind].sorting
        },

        setSorting(kind, sorting) {
            this.sections[kind].sorting = sorting
            this.sections[kind].lacksDestination = false
        },

        hasDestination(kind) {
            return this.sections[kind].destination !== null
        },

        destinationLabel(kind) {
            return this.sections[kind].destination?.label ?? ""
        },

        lacksDestination(kind) {
            return this.sections[kind].lacksDestination
        },

        onDestination(event, kind) {
            const chipEl = event.currentTarget.querySelector(
                `[${Const.attributes.optionId}]`,
            )
            const section = this.sections[kind]

            section.destination = chipEl
                ? {
                      id: chipEl.getAttribute(Const.attributes.optionId),
                      label: chipEl.getAttribute(Const.attributes.optionLabel),
                  }
                : null
            if (section.destination) {
                section.lacksDestination = false
            }
        },

        isReady(kind) {
            const section = this.sections[kind]
            if (this.takesNone) {
                return false
            }

            section.lacksDestination = section.sorting && !section.destination
            return !section.lacksDestination
        },

        zoneClasses(kind) {
            return { over: this.sections[kind].over, waiting: this.takesNone }
        },

        onDragOver(event, kind) {
            if (!this.takesNone && event.dataTransfer.types.includes("Files")) {
                event.preventDefault()
                event.dataTransfer.dropEffect = "copy"
                this.sections[kind].over = true
            }
        },

        onDragLeave(event, kind) {
            if (!event.currentTarget.contains(event.relatedTarget)) {
                this.sections[kind].over = false
            }
        },

        onDrop(event, kind) {
            event.preventDefault()
            this.sections[kind].over = false

            // The browser empties `dataTransfer` once this handler returns
            const entries = entriesOfDrop(event.dataTransfer)
            if (entries.length > 0 && this.isReady(kind)) {
                this.upload(kind, () => filesOfEntries(entries, this.ignored))
            }
        },

        choose(kind) {
            if (this.isReady(kind)) {
                this.$refs[`${kind}Input`].click()
            }
        },

        onChosen(event, kind) {
            const inputEl = event.currentTarget
            const picked = filesOfInput(inputEl, this.ignored)
            // Otherwise picking the same files again fires no `change`
            inputEl.value = ""

            if (this.isReady(kind)) {
                this.upload(kind, () => picked)
            }
        },

        async upload(kind, pick) {
            const section = this.sections[kind]
            const destination = section.sorting ? section.destination : null

            section.notice = ""
            canceller = new AbortController()
            this.running = {
                kind,
                files: 0,
                bytes: 0,
                done: 0,
                failed: 0,
                sent: 0,
                cancelled: false,
            }

            try {
                const { name, files } = uploadOf(kind, await pick())
                if (files.length === 0) {
                    this.say(kind, "No importable files selected.", true)
                    return
                }
                if (canceller.signal.aborted) {
                    this.say(kind, "The upload was cancelled.", true)
                    return
                }

                this.running.files = files.length
                this.running.bytes = files.reduce(
                    (sum, { file }) => sum + file.size,
                    0,
                )

                const result = await runUpload({
                    importsUrl: this.importsUrl,
                    name,
                    destFolderId: destination?.id,
                    files,
                    signal: canceller.signal,
                    onProgress: ({ done, failed, bytes }) => {
                        this.running.done = done
                        this.running.failed = failed
                        this.running.sent = bytes
                    },
                })
                this.sayOutcome(kind, files.length, result)
            } catch (error) {
                showErrorSnackBar(
                    `Could not start the upload: ${getHttpErrorMessage(error)}`,
                )
            } finally {
                canceller = null
                this.running = null
            }
        },

        cancel() {
            if (this.running) {
                this.running.cancelled = true
                canceller?.abort()
            }
        },

        get percent() {
            const { sent = 0, bytes = 0 } = this.running ?? {}
            return bytes > 0 ? Math.min(100, (sent / bytes) * 100) : 0
        },

        get progressText() {
            const upload = this.running
            if (!upload) {
                return ""
            }
            if (upload.files === 0) {
                return "Reading…"
            }
            if (upload.cancelled) {
                return "Cancelling…"
            }

            const failed =
                upload.failed > 0
                    ? ` · ${upload.failed.toLocaleString()} failed`
                    : ""
            return `${upload.done.toLocaleString()} of ${filesOf(upload.files)} · ${bytesOf(upload.sent, upload.bytes)}${failed}`
        },

        say(kind, notice, warns = false) {
            this.sections[kind].notice = notice
            this.sections[kind].warns = warns
        },

        sayOutcome(kind, total, { done, failed, cancelled, stopped, closed }) {
            const sent = done - failed
            const parts = [
                sent === total
                    ? `Sent ${filesOf(total)}.`
                    : `Sent ${sent.toLocaleString()} of ${filesOf(total)}.`,
            ]

            if (failed > 0) {
                parts.push(`${failed.toLocaleString()} failed.`)
            }
            if (cancelled) {
                parts.push("The upload was cancelled.")
            }
            if (stopped) {
                parts.push("The upload was stopped.")
                showErrorSnackBar(`The upload was stopped: ${stopped}`)
            }
            if (!closed && !stopped) {
                showErrorSnackBar(
                    "Import status will show In progress until the server restarts.",
                )
            }

            this.say(kind, parts.join(" "), sent < total)
        },

        hasNotice(kind) {
            return this.sections[kind].notice !== "" && !this.isRunning(kind)
        },

        noticeOf(kind) {
            return this.sections[kind].notice
        },

        noticeClasses(kind) {
            return { warning: this.sections[kind].warns }
        },
    }
}
