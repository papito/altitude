import { Const } from "../constants.js"

const RELOADS_AT_ONCE = 6

const RETRY_AFTER_MS = 5000

const RELOADED_SELECTOR = `img[${Const.attributes.imageFailed}]:not(#imageDetailStage img)`

const CONTENT_PATH = "/content/"

let isReachable = false

let retryTimer = null

let retried = new WeakMap()

export function markFailedImages() {
    document.addEventListener("error", onSettled, { capture: true })
    document.addEventListener("load", onSettled, { capture: true })
}

function onSettled({ type, target }) {
    if (target.tagName === "IMG") {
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

export function allowReloads() {
    isReachable = true
    reloadFailedImages()
}

export function holdReloads({ isOutage = false } = {}) {
    isReachable = false
    if (isOutage) {
        retried = new WeakMap()
    }
}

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
    if (
        !imgEl.isConnected ||
        !imgEl.hasAttribute(Const.attributes.imageFailed) ||
        retried.get(imgEl) === src
    ) {
        return
    }
    retried.set(imgEl, src)
    // The browser would not request a lazy image out of view, so the wait below
    // would not end
    imgEl.loading = "eager"
    await new Promise((resolve) => {
        imgEl.addEventListener("load", resolve, { once: true })
        imgEl.addEventListener("error", resolve, { once: true })
        // Safari requests a failed URL again only if `src` was removed first
        const srcset = imgEl.getAttribute("srcset")
        imgEl.removeAttribute("srcset")
        imgEl.removeAttribute("src")
        if (srcset) {
            imgEl.setAttribute("srcset", srcset)
        }
        imgEl.setAttribute("src", src)
    })
    if (!isKnownReachable()) {
        retried.delete(imgEl)
    }
}
