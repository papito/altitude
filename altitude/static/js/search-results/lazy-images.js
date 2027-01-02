import { Const } from "../constants.js"

const placeholderImageData =
    "data:image/gif;base64,R0lGODlhAQABAIAAAP///wAAACH5BAEAAAAALAAAAAABAAEAAAICRAEAOw=="

let lazyImageObserver = null

export function bindLazyImages({ assetsElement }) {
    if (assetsElement.dataset.appLazyLoadBound === "true") {
        return
    }

    assetsElement.dataset.appLazyLoadBound = "true"

    const observer = getLazyImageObserver()

    assetsElement.addEventListener("htmx:after:settle", (event) => {
        event.detail.newContent.forEach((cellEl) => {
            if (cellEl instanceof Element) {
                observeImages({ root: cellEl, observer })
            }
        })
    })

    observeImages({ root: assetsElement, observer })
}

function observeImages({ root, observer }) {
    root.querySelectorAll(".cell img").forEach((imgEl) =>
        observer.observe(imgEl),
    )
}

function getLazyImageObserver() {
    if (lazyImageObserver) {
        return lazyImageObserver
    }

    lazyImageObserver = new IntersectionObserver(
        (entries) => {
            entries.forEach((entry) => {
                const imgEl = entry.target
                const url = imgEl.getAttribute(Const.attributes.dataSrc)

                if (!url) {
                    return
                }

                if (entry.isIntersecting) {
                    if (imgEl.getAttribute("src") !== url) {
                        imgEl.srcset = imgEl.getAttribute(
                            Const.attributes.dataSrcset,
                        )
                        imgEl.src = url
                    }
                    return
                }

                if (imgEl.getAttribute("src") !== placeholderImageData) {
                    imgEl.removeAttribute("srcset")
                    imgEl.src = placeholderImageData
                }
            })
        },
        {
            root: null,
            rootMargin: "100% 0px",
            threshold: [0, 1],
        },
    )

    return lazyImageObserver
}
