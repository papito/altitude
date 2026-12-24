import { Const } from "../constants.js"

// As many as a browser requests of a server at a time over HTTP/1.1. Over HTTP/2 it would ask for all at once
const RELOADS_AT_ONCE = 6

// Asset detail's stage shows its asset again itself, as the size of the box follows from the image (`detail-navigator.js`)
const RELOADED_SELECTOR = `img[${Const.attributes.imageFailed}]:not(#imageDetailStage img)`

// The start of every URL of `content-urls.js`, and of the server's `Urls.Content`
const CONTENT_PATH = "/content/"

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
        target.toggleAttribute(
            Const.attributes.imageFailed,
            type === "error" && src.startsWith(CONTENT_PATH),
        )
    }
}

/** Requests the images marked once more, each once and few at a time. One that fails again stays marked */
export async function reloadFailedImages() {
    const failed = [...document.querySelectorAll(RELOADED_SELECTOR)]
    const reloadNext = async () => {
        while (failed.length) {
            await reload(failed.shift())
        }
    }
    await Promise.all(Array.from({ length: RELOADS_AT_ONCE }, reloadNext))
}

async function reload(imgEl) {
    // Gone from the page, or loaded or replaced, since the reload began
    if (
        !imgEl.isConnected ||
        !imgEl.hasAttribute(Const.attributes.imageFailed)
    ) {
        return
    }
    // A lazy one out of view would not settle, and hold up the rest
    imgEl.loading = "eager"
    await new Promise((resolve) => {
        imgEl.addEventListener("load", resolve, { once: true })
        imgEl.addEventListener("error", resolve, { once: true })
        // Safari does not request a URL again that failed, unless it was gone between
        const src = imgEl.getAttribute("src")
        imgEl.removeAttribute("src")
        imgEl.setAttribute("src", src)
    })
}
