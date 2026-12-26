import { Const } from "./constants.js"

export const MAX_RECONNECTS = 5

const HISTORY_ID = "importHistoryList"
const attributes = Const.attributes

const statuses = new WeakMap()

const reading = new Map()

export function registerImportStatus() {
    const notice = document.getElementById("importStatusLost")
    const history = document.getElementById("importHistory")
    if (!notice || !history) {
        return
    }
    let hasOpened = false

    htmx.on("htmx:ws:before:connection", (event) => {
        const connection = event.detail.connection
        if (connection.attempt > MAX_RECONNECTS) {
            console.debug(
                `Import status: ${MAX_RECONNECTS} reconnects failed, giving up`,
            )
            connection.cancelled = true
            event.preventDefault()
            notice.hidden = false
        }
    })

    htmx.on("htmx:ws:after:connection", () => {
        notice.hidden = true
        if (hasOpened) {
            readAgain(document.getElementById(HISTORY_ID))
        }
        hasOpened = true
    })

    htmx.on("htmx:ws:before:message:incoming", (event) => {
        event.detail.waitUntil(readStatus(event.detail))
    })

    htmx.on("htmx:ws:after:message:incoming", (event) => {
        followStatus(statuses.get(event.detail.message))
    })

    history.addEventListener("click", (event) => {
        const control = event.target.closest(`[${attributes.view}]`)
        if (control) {
            request(
                control.closest(`[${attributes.viewUrl}]`),
                control.getAttribute(attributes.view),
            )
        }
    })

    history.addEventListener(
        "toggle",
        (event) => {
            const files = event.target
            if (files.matches?.(`[${attributes.importFiles}]`) && files.open) {
                readAgain(files.querySelector(`[${attributes.viewUrl}]`))
            }
        },
        // `toggle` does not bubble
        true,
    )

    keepExpandedImportInPlace()
}

async function readStatus(detail) {
    let status
    try {
        status = await detail.message.json()
    } catch {
        detail.cancelled = true
        return
    }

    if (status?.watchFolders) {
        document.body.dispatchEvent(
            new CustomEvent(Const.events.watchFoldersChanged),
        )
    }
    if (!status?.target) {
        return
    }
    if (!document.querySelector(status.target)) {
        detail.cancelled = true
        readAgain(document.getElementById(HISTORY_ID))
        return
    }
    statuses.set(detail.message, status)
}

function followStatus(status) {
    if (!status) {
        return
    }

    const files = document
        .querySelector(status.target)
        ?.closest(`[${attributes.importId}]`)
        ?.querySelector(`[${attributes.importFiles}]`)
    if (files?.open) {
        readAgain(files.querySelector(`[${attributes.viewUrl}]`))
    }
    if (status.closed) {
        readAgain(document.getElementById(HISTORY_ID))
    }
}

export function readAgain(root) {
    request(root, null)
}

async function request(root, url) {
    const id = root?.id
    if (!id) {
        return
    }

    const part = reading.get(id)
    if (part) {
        if (url !== null || part.next === undefined) {
            part.next = url
        }
        return
    }

    const own = { next: url }
    reading.set(id, own)
    try {
        while (own.next !== undefined) {
            const target = document.getElementById(id)
            const route = own.next ?? target?.getAttribute(attributes.viewUrl)
            own.next = undefined
            if (!target || !route) {
                break
            }
            await htmx.ajax("GET", route, { target, swap: "outerHTML" })
        }
    } finally {
        reading.delete(id)
    }
}

function keepExpandedImportInPlace() {
    let kept = null

    document.addEventListener("htmx:before:swap", (event) => {
        if (event.detail.ctx?.target?.id !== HISTORY_ID) {
            return
        }
        const inView = [
            ...event.detail.ctx.target.querySelectorAll(
                `[${attributes.importFiles}][open]`,
            ),
        ].find((files) => {
            const box = files.getBoundingClientRect()
            return box.bottom > 0 && box.top < window.innerHeight
        })
        kept = inView
            ? { files: inView, top: inView.getBoundingClientRect().top }
            : null
    })

    document.addEventListener("htmx:before:settle", () => {
        if (!kept) {
            return
        }
        if (kept.files.isConnected) {
            window.scrollBy(
                0,
                kept.files.getBoundingClientRect().top - kept.top,
            )
        }
        kept = null
    })
}
