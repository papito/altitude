const pendingMediaLoads = new WeakMap()

export function setMediaSrcAndWait({ mediaEl, url }) {
    pendingMediaLoads.get(mediaEl)?.()
    const loadedEvent = mediaEl.tagName === "VIDEO" ? "loadedmetadata" : "load"

    return new Promise((resolve, reject) => {
        const onLoad = () => {
            cleanup()
            resolve(mediaEl)
        }
        const onError = (e) => {
            cleanup()
            reject(e)
        }

        const cleanup = () => {
            pendingMediaLoads.delete(mediaEl)
            mediaEl.removeEventListener(loadedEvent, onLoad)
            mediaEl.removeEventListener("error", onError)
        }

        pendingMediaLoads.set(mediaEl, () => {
            cleanup()
            reject(new DOMException("A later load took over", "AbortError"))
        })
        mediaEl.addEventListener(loadedEvent, onLoad, { once: true })
        mediaEl.addEventListener("error", onError, { once: true })

        mediaEl.src = url
    })
}

export function isImageLoaded(imgEl, url) {
    return (
        imgEl.getAttribute("src") === url &&
        imgEl.complete &&
        imgEl.naturalWidth > 0
    )
}

export async function loadImage(imgEl, url) {
    if (isImageLoaded(imgEl, url)) {
        return
    }
    try {
        await setMediaSrcAndWait({ mediaEl: imgEl, url })
    } catch (error) {
        if (error.name !== "AbortError") {
            // Safari does not request a failed URL again while `src` holds it
            imgEl.removeAttribute("src")
        }
        throw error
    }
}
