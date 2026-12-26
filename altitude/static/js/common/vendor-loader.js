const loads = new Map()

function load(url, createEl) {
    if (!loads.has(url)) {
        const loaded = new Promise((resolve, reject) => {
            const el = createEl()
            el.addEventListener("load", resolve, { once: true })
            el.addEventListener(
                "error",
                () => {
                    loads.delete(url)
                    el.remove()
                    reject(new Error(`Could not load ${url}`))
                },
                { once: true },
            )
            document.head.append(el)
        })
        loads.set(url, loaded)
    }

    return loads.get(url)
}

function script(src) {
    return load(src, () =>
        Object.assign(document.createElement("script"), { src }),
    )
}

function stylesheet(href) {
    return load(href, () =>
        Object.assign(document.createElement("link"), {
            rel: "stylesheet",
            href,
        }),
    )
}

// A `<link>` cannot put its stylesheet in a cascade layer, and without one the
// library's rules, loaded last, could override the application's.
function layeredStylesheet(href, layer) {
    return load(href, () =>
        Object.assign(document.createElement("style"), {
            textContent: `@import url("${href}") layer(${layer});`,
        }),
    )
}

export function loadLeaflet() {
    return Promise.all([
        script("/static/js/lib/leaflet.js"),
        stylesheet("/static/css/leaflet.css"),
    ])
}

export function loadMapLibraries() {
    return Promise.all([
        loadLeaflet(),
        script("/static/js/lib/supercluster.min.js"),
    ])
}

export function loadMediaChrome() {
    return script("/static/js/lib/media-chrome.js")
}

export function loadFlatpickr() {
    return Promise.all([
        script("/static/js/lib/flatpickr.min.js"),
        layeredStylesheet("/static/css/flatpickr.css", "flatpickr"),
    ])
}
