import { Const } from "../constants.js"

// As many as a browser requests of a server at a time over HTTP/1.1. Over HTTP/2 it would ask for all at once
const RELOADS_AT_ONCE = 6

// For an Object store that was asked for too much at once
const RETRY_AFTER_MS = 5000

// Asset detail's stage shows its asset again itself, as the size of the box follows from the image (`detail-navigator.js`)
const RELOADED_SELECTOR = `img[${Const.attributes.imageFailed}]:not(#imageDetailStage img)`

// The start of every URL of `content-urls.js`, and of the server's `Urls.Content`
const CONTENT_PATH = "/content/"

// Whether the page was told that the Library's files can be reached
let isReachable = false

let retryTimer = null

// The URL that each image was requested by again. One that fails even so is not requested a third time, until an outage
let retried = new WeakMap()

/**
 * Marks each of the Library's images that does not load, wherever on the page it is, and `core.css` shows it as a grey
 * tile. The mark stays until the image loads, or another in its place.
 */
export function markFailedImages() {
    // Neither event bubbles
    document.addEventListener("error", onSettled, { capture: true })
    document.addEventListener("load", onSettled, { capture: true })
}

function onSettled({ type, target }) {
    if (target.tagName === "IMG") {
        // None where it was taken away meanwhile
        const src = target.getAttribute("src") ?? ""
        const isFailed = type === "error" && src.startsWith(CONTENT_PATH)
        target.toggleAttribute(Const.attributes.imageFailed, isFailed)

        if (isFailed && isReachable) {
            retryTimer ??= setTimeout(() => {
                retryTimer = null
                reloadFailedImages()
            }, RETRY_AFTER_MS)
        }
    }
}

/**
 * The Library's files can be reached: requests each image marked once more, few at a time, and so each that fails from now
 * on, after a pause. One that fails again stays marked
 */
export function allowReloads() {
    isReachable = true
    reloadFailedImages()
}

/** The files cannot be reached, or nothing is known of them. After an outage every image marked is worth a request again */
export function holdReloads({ isOutage = false } = {}) {
    isReachable = false
    if (isOutage) {
        retried = new WeakMap()
    }
}

// The feed tells a hidden tab nothing (`hx-ws` closes its socket)
const isKnownReachable = () => isReachable && !document.hidden

async function reloadFailedImages() {
    if (!isKnownReachable()) {
        return
    }
    const failed = [...document.querySelectorAll(RELOADED_SELECTOR)]
    const reloadNext = async () => {
        while (failed.length) {
            await reload(failed.shift())
        }
    }
    await Promise.all(Array.from({ length: RELOADS_AT_ONCE }, reloadNext))
}

async function reload(imgEl) {
    const src = imgEl.getAttribute("src")
    // Gone from the page, loaded or replaced since the reload began, or requested again before
    if (
        !imgEl.isConnected ||
        !imgEl.hasAttribute(Const.attributes.imageFailed) ||
        retried.get(imgEl) === src
    ) {
        return
    }
    retried.set(imgEl, src)
    // A lazy one out of view would not settle, and hold up the rest
    imgEl.loading = "eager"
    await new Promise((resolve) => {
        imgEl.addEventListener("load", resolve, { once: true })
        imgEl.addEventListener("error", resolve, { once: true })
        // Safari does not request a URL again that failed, unless it was gone between
        imgEl.removeAttribute("src")
        imgEl.setAttribute("src", src)
    })
    // It may have met an outage that the page was not told of
    if (!isKnownReachable()) {
        retried.delete(imgEl)
    }
}
