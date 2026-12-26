function probeColor(canvas, context, token) {
    canvas.style.color = `var(${token})`
    const color = getComputedStyle(canvas).color
    canvas.style.color = ""

    // Browsers write a computed color in different forms (`rgb()`,
    // `color(srgb …)`, `oklab(…)`), so read the channels from a painted pixel
    context.clearRect(0, 0, 1, 1)
    context.fillStyle = color
    context.fillRect(0, 0, 1, 1)
    const [r, g, b] = context.getImageData(0, 0, 1, 1).data
    return [r, g, b]
}

function resolvePalette(canvas) {
    const scratch = document.createElement("canvas")
    scratch.width = 1
    scratch.height = 1
    const context = scratch.getContext("2d", { willReadFrequently: true })
    const probe = (token) => probeColor(canvas, context, token)
    const field = (n) => probe(`--setup-background-field-${n}`)

    return {
        fields: [1, 2, 3, 4, 5, 6].map(field),
        fieldEdge: probe("--setup-background-field-edge"),
        road: probe("--setup-background-road"),
        cloud: probe("--setup-background-cloud"),
        cloudShadow: probe("--setup-background-cloud-shadow"),
        jet: probe("--setup-background-jet"),
        jetOutline: probe("--setup-background-jet-outline"),
        lightLeft: probe("--error-color"),
        lightRight: probe("--success-color"),
        strobe: probe("--theme-neutral-4"),
    }
}

function readSize(canvas) {
    const { width, height } = canvas.getBoundingClientRect()
    return { width, height, dpr: devicePixelRatio }
}

function watchResolution(onChange) {
    // No event reports a new `devicePixelRatio`: a query for the current ratio
    // fires once when the ratio leaves it, and the new ratio needs its own
    const query = matchMedia(`(resolution: ${devicePixelRatio}dppx)`)
    query.addEventListener(
        "change",
        () => {
            onChange()
            watchResolution(onChange)
        },
        { once: true },
    )
}

export function startSetupBackground(canvas) {
    if (typeof canvas.transferControlToOffscreen !== "function") {
        return
    }

    const reducedMotion = matchMedia("(prefers-reduced-motion: reduce)")
    const palette = resolvePalette(canvas)
    const worker = new Worker(
        new URL("./setup-background-worker.js", import.meta.url),
        { type: "module" },
    )
    const offscreen = canvas.transferControlToOffscreen()

    worker.postMessage(
        {
            type: "init",
            canvas: offscreen,
            ...readSize(canvas),
            palette,
            reduced: reducedMotion.matches,
            hidden: document.hidden,
        },
        [offscreen],
    )

    worker.addEventListener("message", (event) => {
        if (event.data.type === "ready") {
            canvas.classList.add("ready")
        }
    })

    worker.addEventListener("error", () => {
        console.error("Setup background: the Worker failed, no scene drawn")
    })

    const postSize = (size) => worker.postMessage({ type: "resize", ...size })

    const resizeObserver = new ResizeObserver(([entry]) => {
        const { width, height } = entry.contentRect
        postSize({ width, height, dpr: devicePixelRatio })
    })
    resizeObserver.observe(canvas)

    watchResolution(() => postSize(readSize(canvas)))

    document.addEventListener("visibilitychange", () => {
        worker.postMessage({ type: "visible", hidden: document.hidden })
    })

    reducedMotion.addEventListener("change", (event) => {
        worker.postMessage({ type: "motion", reduced: event.matches })
    })
}
