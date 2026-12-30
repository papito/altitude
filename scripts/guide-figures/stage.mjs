import { readFile } from "node:fs/promises"
import { createRequire } from "node:module"
import path from "node:path"
import { fileURLToPath } from "node:url"

import wawoff2 from "wawoff2"

import { overlay } from "./overlay.mjs"

const require = createRequire(import.meta.url)

// Without these, domotion downloads native helpers at the first text it renders
process.env.DOMOTION_DISABLE_HELPER = "1"
process.env.DOMOTION_DISABLE_ICU_HELPER = "1"
const domotion = await import("domotion-svg")

const staticFolder = path.resolve(
    path.dirname(fileURLToPath(import.meta.url)),
    "../../altitude/static",
)

const VIEWPORT = { width: 1240, height: 900 }

export const DEVICE_SCALE = 2

// The app's fonts without their system fallbacks: a figure embeds the glyphs it
// shows, which the license of macOS' system font forbids
const FONTS = [
    { token: "--font", family: "Inter", package: "inter" },
    {
        token: "--font-nav",
        family: "JetBrains Mono",
        package: "jetbrains-mono",
    },
]
const FONT_WEIGHTS = [400, 500, 600, 700]
// Not data URIs in the page's styles: domotion reads every style sheet at each
// capture, and takes seconds over one that long
const FONTS_PATH = "/guide-figure-fonts/"

const FORM_FONT_STYLES =
    "button, input, select, textarea { font-family: var(--font); }"

// domotion leaves out the children of `display: contents`, takes two
// screenshots for each element that could have a scrollbar, draws an open
// popover under what follows it, paints the shadow of a box with no
// background under the box too, and skips an inset shadow with no blur and the
// ring of a shadow around a translucent box
const CAPTURE_STYLES = `
    #searchControl .batch-ops > .actions { display: flex; gap: inherit; }
    * { scrollbar-width: none !important; }
    :popover-open { z-index: 2147483647; }
    #content, #explorer { box-shadow: none; }
    #assets .cell { box-shadow: none; outline: 1px solid var(--cell-edge-color); }
    nav .menu[aria-current="page"] { box-shadow: inset 0 calc(-1 * var(--border-heavy-width)) 0.01px var(--theme-accent); }
`
// domotion draws no ::before or ::after that has a mask or a clip path, or
// whose element has no height, so these get real elements in their place
const DRAWN_BY_PSEUDO_ELEMENTS =
    "#assets .checkmark, .histogram .crushed, .histogram .blown"

// domotion draws no hole in a shadow that spreads around a box, so a child with
// an outline of the same width takes its place
const DIMMED_AROUND = "#cropRect"

// domotion takes five screenshots for each ::before or ::after of an element
// that is not rendered
const UNRENDERED = "data-figure-unrendered"

// A canvas is captured as a PNG, many times the size of the photo it shows
const RASTER_MAX_LENGTH = 100_000

const ACCOUNT_KEY_STYLES = ".account-keys { display: none !important; }"

// domotion draws only the first tile of a repeated gradient, no shadow around a
// box with a backdrop blur, and an ellipsis as a white block
const UNDRAWN_STYLES = `
    .divider::before { display: none; }
    #modalContainer .modal-box, .listbox, .face-listbox { box-shadow: var(--sheen-shadow) !important; }
    #assets .metadata * { text-overflow: clip !important; }
`

// The figures' fonts have no glyph for these
const STAND_INS = { "⋯": "···" }

const PHOTO_SCALE = 1.5
const PHOTO_QUALITY = 0.75

const DRAG_STEP_MS = 60

export async function launchBrowser() {
    await registerFonts()
    return domotion.launchChromium()
}

export async function openPage(
    browser,
    { session, theme, path: view = "", viewport = VIEWPORT },
) {
    const context = await browser.newContext({
        viewport,
        deviceScaleFactor: DEVICE_SCALE,
        colorScheme: theme,
    })
    await context.addCookies([
        { name: "auth_token", value: session.token, url: session.url },
    ])
    await context.addInitScript(
        (chosen) => localStorage.setItem("theme", chosen),
        theme,
    )
    await context.route(
        (url) => url.origin !== session.url,
        (route) => route.abort(),
    )

    const page = await context.newPage()
    await page.goto(`${session.url}/r/${session.libraryId}${view}`)

    return page
}

export async function openStage(browser, { setUp, ...options }) {
    const page = await openPage(browser, options)
    if (setUp) {
        const address = page.url()
        await setUp(page)
        await page.goto(address)
    }
    await page.context().route(
        (url) => url.pathname.startsWith(FONTS_PATH),
        (route) =>
            route.fulfill({
                path: fontFile(
                    ...path
                        .basename(new URL(route.request().url()).pathname)
                        .split("."),
                ),
                contentType: "font/woff2",
            }),
    )
    await page.addStyleTag({
        content: [fontStyles(), ACCOUNT_KEY_STYLES, UNDRAWN_STYLES].join("\n"),
    })
    await page.evaluate(() => document.fonts.ready)

    return new Stage(page)
}

export class Stage {
    #clip = null
    #now = 0
    #pointer = []
    #holds = []
    #boxes = []
    #carried = []
    #frames = []
    #photos = new Map()

    root = "body"

    constructor(page) {
        this.page = page
    }

    get clip() {
        return this.#clip
    }

    set clip({ x, y, width, height }) {
        const left = Math.ceil(x)
        const top = Math.ceil(y)

        this.#clip = {
            x: left,
            y: top,
            width: Math.floor(x + width) - left,
            height: Math.floor(y + height) - top,
        }
    }

    async pointAt(point) {
        await this.page.mouse.move(point.x, point.y)
        this.#pointer.push({ at: this.#now, ...point })
    }

    wait(ms) {
        this.#now += ms
    }

    async press() {
        await this.page.mouse.down()
        this.#holds.push({ from: this.#now, to: null })
    }

    async release() {
        await this.page.mouse.up()
        this.#holds.at(-1).to = this.#now
        this.#boxes.push({ at: this.#now, rect: null })
        this.#carrying?.places.push({ at: this.#now, rect: null })
    }

    async moveTo(point, { ms, carrying, captureEvery }) {
        const from = this.#pointer.at(-1)
        const start = this.#now
        const steps = Math.round(ms / DRAG_STEP_MS)

        for (let step = 1; step <= steps; step++) {
            const share = easeInOut(step / steps)
            const x = from.x + (point.x - from.x) * share
            const y = from.y + (point.y - from.y) * share
            const at = start + (ms * step) / steps

            await this.page.mouse.move(x, y)
            this.#pointer.push({ at, x, y })

            const rect = await this.#selectionBox()
            if (rect) {
                this.#boxes.push({ at, rect })
            }
            if (carrying) {
                await this.#follow(carrying, at)
            }
            if (step % captureEvery === 0 && step < steps) {
                await this.#captureAt(at)
            }
        }

        this.#now = start + ms
    }

    get box() {
        return this.#boxes.at(-1)?.rect ?? null
    }

    capture() {
        return this.#captureAt(this.#now)
    }

    async #captureAt(at) {
        const { clip } = this
        await this.#standIn()
        await this.#requireOwnFonts()

        const showCarried = await this.#hide(this.#carrying?.selector)
        const { tree, screenshot } = await this.#drawable(clip, this.root)
        await showCarried()

        this.#frames.push({ at, tree, screenshot })
    }

    async compose({ title, description }) {
        const { width, height } = this.clip
        const duration = this.#now
        const colors = await this.#colors()

        domotion.clearEmbeddedFonts()
        const frames = this.#frames.map(({ at, tree }, index) => ({
            svgContent: domotion.elementTreeToSvgInner(
                tree,
                width,
                height,
                `frame${index}-`,
                true,
                DEVICE_SCALE,
                false,
            ),
            duration: (this.#frames[index + 1]?.at ?? duration) - at,
            transition: { type: "cut", duration: 0 },
        }))
        // Rendered before getEmbeddedFontFaceCss(), or their glyphs are missing
        for (const [index, carried] of this.#carried.entries()) {
            const { tree, width, height } = carried
            carried.picture = domotion.elementTreeToSvgInner(
                tree,
                width,
                height,
                `carried${index}-`,
                true,
                DEVICE_SCALE,
                false,
            )
        }
        const svg = domotion.generateAnimatedSvg({
            width,
            height,
            title,
            desc: description,
            background: colors.background,
            fontFaceCss: domotion.getEmbeddedFontFaceCss(),
            frames,
        })

        const inClip = (places) =>
            places.map(({ at, rect }) => ({
                at,
                rect: rect && this.#inClip(rect),
            }))
        const layer = overlay({
            pointer: this.#pointer.map((sample) => this.#inClip(sample)),
            holds: this.#holds,
            boxes: inClip(this.#boxes),
            carried: this.#carried.map(({ picture, places }) => ({
                picture,
                places: inClip(places),
            })),
            frameCount: frames.length,
            duration,
            colors,
        })
        const end = svg.lastIndexOf("</svg>")

        return {
            svg: `${svg.slice(0, end)}${layer}\n</svg>\n`,
            duration,
            moments: this.#frames.map(({ at, screenshot }, index) => ({
                at: at + frames[index].duration / 2,
                screenshot,
            })),
        }
    }

    shortcutKeys() {
        return this.page.evaluate(() =>
            JSON.parse(document.getElementById("shortcutKeys").textContent),
        )
    }

    stylesheet() {
        return this.page.evaluate(async () => {
            const { href } = document.querySelector('link[href^="/assets/"]')
            return (await fetch(href)).text()
        })
    }

    close() {
        return this.page.context().close()
    }

    #inClip(shape) {
        return {
            ...shape,
            x: shape.x - this.clip.x,
            y: shape.y - this.clip.y,
        }
    }

    get #carrying() {
        const last = this.#carried.at(-1)
        return last?.places.at(-1).rect ? last : null
    }

    async #follow(selector, at) {
        const rect = await this.page.evaluate((carried) => {
            const element = document.querySelector(carried)
            if (!element?.checkVisibility()) {
                return null
            }

            const { x, y, width, height } = element.getBoundingClientRect()
            return { x, y, width, height }
        }, selector)
        if (!rect) {
            return
        }

        const place = {
            at,
            rect: { x: rect.x, y: rect.y, width: 1, height: 1 },
        }
        if (this.#carrying) {
            this.#carrying.places.push(place)
            return
        }

        const { tree } = await this.#drawable(rect, selector)
        this.#carried.push({
            selector,
            tree,
            width: rect.width,
            height: rect.height,
            places: [place],
        })
        await this.#captureAt(at)
    }

    async #hide(selector) {
        if (!selector) {
            return () => {}
        }

        const element = this.page.locator(selector)
        const visibility = await element.evaluate((carried) => {
            const before = carried.style.visibility
            carried.style.visibility = "hidden"
            return before
        })

        return () =>
            element.evaluate((carried, before) => {
                carried.style.visibility = before
            }, visibility)
    }

    // A capture can make the app load a photo at the edge of the window: the
    // tree then has a photo that the page's picture does not
    async #drawable(clip, root) {
        for (let attempt = 1; ; attempt++) {
            const unloaded = await this.page.evaluateHandle(() =>
                [...document.images].filter((image) => image.naturalWidth <= 1),
            )
            const drawable = await this.#drawableOnce(clip, root)
            const hasLoaded = await unloaded.evaluate((images) =>
                images.some((image) => image.naturalWidth > 1),
            )
            await unloaded.dispose()
            if (!hasLoaded) {
                await this.#inlinePhotos(drawable.tree)
                return drawable
            }
            if (attempt === 3) {
                throw new Error("Photos load each time the page is captured")
            }
        }
    }

    async #drawableOnce(clip, root) {
        const { page } = this
        const { screenshot, restore } = await this.#matchingChanges(clip)

        const releaseFocus = await this.#muteFocusEvents()
        const tree = await domotion.captureElementTree(page, root, clip)
        await releaseFocus()
        await restore()

        return { tree, screenshot }
    }

    // Chrome can leave stale text in a box with a backdrop blur until the box is
    // repainted, which the first attempt does
    async #matchingChanges(clip) {
        for (let attempt = 1; ; attempt++) {
            const screenshot = await still(this.page, clip)
            const restore = await this.#makeDrawable()
            const altered = await this.page.screenshot({ clip })
            if (screenshot.equals(altered)) {
                return { screenshot, restore }
            }
            if (attempt === 2) {
                throw new Error(
                    "What the stage changes for a capture shows on the page: the app's styles have moved on, so review CAPTURE_STYLES and DRAWN_BY_PSEUDO_ELEMENTS",
                )
            }
            await restore()
        }
    }

    // domotion moves the focus away and back as it captures, and an open list
    // closes as its field loses the focus
    async #muteFocusEvents() {
        const muted = await this.page.evaluateHandle(() => {
            const types = ["blur", "focus", "focusout", "focusin"]
            const mute = (event) => event.stopImmediatePropagation()
            types.forEach((type) => addEventListener(type, mute, true))

            return () =>
                types.forEach((type) => removeEventListener(type, mute, true))
        })

        return () => muted.evaluate((unmute) => unmute())
    }

    #selectionBox() {
        return this.page.evaluate(async () => {
            // Viselect places its box in the frame after a move
            await new Promise((resolve) =>
                requestAnimationFrame(() => requestAnimationFrame(resolve)),
            )
            const element = document.querySelector(".selection-area")
            if (!element?.checkVisibility()) {
                return null
            }

            const { x, y, width, height } = element.getBoundingClientRect()
            return width > 0 && height > 0 ? { x, y, width, height } : null
        })
    }

    async #inlinePhotos(tree) {
        const photos = []
        const collect = (nodes) => {
            for (const node of nodes) {
                const sources = [
                    [node, "imageSrc"],
                    [node.replacedSnapshot, "dataUri"],
                ]
                for (const [holder, property] of sources) {
                    if (holder?.[property] && isFullSize(holder[property])) {
                        photos.push({ node, holder, property })
                    }
                }
                collect(node.children ?? [])
            }
        }
        collect(tree)

        for (const { node, holder, property } of photos) {
            const { width, height } = node
            const imageSrc = holder[property]
            const key = `${imageSrc} ${width} ${height}`
            if (!this.#photos.has(key)) {
                this.#photos.set(
                    key,
                    await this.page.evaluate(photoAsDataUri, [
                        imageSrc,
                        { width, height },
                        PHOTO_SCALE,
                        PHOTO_QUALITY,
                    ]),
                )
            }
            holder[property] = this.#photos.get(key)
        }
    }

    async #standIn() {
        await this.page.evaluate((standIns) => {
            const texts = document.createTreeWalker(
                document.body,
                NodeFilter.SHOW_TEXT,
            )
            while (texts.nextNode()) {
                const text = texts.currentNode
                for (const [glyph, standIn] of Object.entries(standIns)) {
                    if (text.data.includes(glyph)) {
                        text.data = text.data.replaceAll(glyph, standIn)
                    }
                }
            }
        }, STAND_INS)
    }

    async #requireOwnFonts() {
        const SHOWN = "data-figure-shows"
        await this.page.evaluate(
            ([shown, mark]) => {
                for (const element of document.body.querySelectorAll("*")) {
                    const box = element.getBoundingClientRect()
                    const isShown =
                        element.checkVisibility() &&
                        box.x < shown.x + shown.width &&
                        shown.x < box.right &&
                        box.y < shown.y + shown.height &&
                        shown.y < box.bottom
                    element.toggleAttribute(mark, isShown)
                }
            },
            [this.clip, SHOWN],
        )

        const client = await this.page.context().newCDPSession(this.page)
        await client.send("DOM.enable")
        await client.send("CSS.enable")
        const { root } = await client.send("DOM.getDocument", { depth: 0 })
        const { nodeIds } = await client.send("DOM.querySelectorAll", {
            nodeId: root.nodeId,
            selector: `[${SHOWN}]`,
        })

        const foreign = new Set()
        for (const nodeId of nodeIds) {
            const { fonts } = await client.send("CSS.getPlatformFontsForNode", {
                nodeId,
            })
            fonts
                .filter(({ isCustomFont }) => !isCustomFont)
                .forEach(({ familyName }) => foreign.add(familyName))
        }
        await client.detach()

        if (foreign.size > 0) {
            throw new Error(
                `The page shows text in fonts a figure may not embed: ${[...foreign].join(", ")}`,
            )
        }
    }

    async #makeDrawable() {
        const added = await this.page.evaluateHandle(
            ([styles, selector, dimmed, unrendered]) => {
                const style = document.createElement("style")
                const standIns = []

                for (const host of document.querySelectorAll(dimmed)) {
                    const { boxShadow, outlineWidth } = getComputedStyle(host)
                    const [, color, spread] =
                        boxShadow.match(/^(.+) 0px 0px 0px ([\d.]+px)$/) ?? []
                    if (!spread) {
                        continue
                    }

                    const standIn = document.createElement("div")
                    standIn.style.cssText = `position: absolute; inset: 0; outline: ${spread} solid ${color}; outline-offset: ${outlineWidth}; pointer-events: none;`
                    standIns.push([host, standIn, "::before"])
                    host.style.setProperty("--crop-dim-shadow", "none")
                }

                for (const host of document.querySelectorAll(selector)) {
                    for (const pseudo of ["::before", "::after"]) {
                        const computed = getComputedStyle(host, pseudo)
                        if (computed.content === "none") {
                            continue
                        }

                        const standIn = document.createElement("div")
                        for (const property of computed) {
                            standIn.style.setProperty(
                                property,
                                computed.getPropertyValue(property),
                            )
                        }
                        standIns.push([host, standIn, pseudo])
                    }
                }

                standIns.forEach(([host, standIn, pseudo]) =>
                    pseudo === "::before"
                        ? host.prepend(standIn)
                        : host.append(standIn),
                )
                for (const element of document.body.querySelectorAll("*")) {
                    if (getComputedStyle(element).display === "none") {
                        element.setAttribute(unrendered, "")
                    }
                }
                const inUnrendered = ["", " *"]
                    .flatMap((within) => [
                        `[${unrendered}]${within}::before`,
                        `[${unrendered}]${within}::after`,
                    ])
                    .join(", ")
                style.textContent = `${styles} :is(${selector})::before, :is(${selector})::after, ${inUnrendered} { content: none !important; }`
                document.head.append(style)

                return [style, ...standIns.map(([, standIn]) => standIn)]
            },
            [
                CAPTURE_STYLES,
                DRAWN_BY_PSEUDO_ELEMENTS,
                DIMMED_AROUND,
                UNRENDERED,
            ],
        )

        return () =>
            added.evaluate(
                (elements, [dimmed, unrendered]) => {
                    elements.forEach((element) => element.remove())
                    document
                        .querySelectorAll(dimmed)
                        .forEach((host) =>
                            host.style.removeProperty("--crop-dim-shadow"),
                        )
                    document
                        .querySelectorAll(`[${unrendered}]`)
                        .forEach((element) =>
                            element.removeAttribute(unrendered),
                        )
                },
                [DIMMED_AROUND, UNRENDERED],
            )
    }

    #colors() {
        return this.page.evaluate(() => {
            const probe = document.createElement("span")
            document.body.appendChild(probe)
            const resolved = (color) => {
                probe.style.color = color
                return getComputedStyle(probe).color
            }

            const colors = {
                background: getComputedStyle(document.body).backgroundColor,
                box: resolved("var(--theme-neutral-3)"),
                held: resolved("var(--theme-primary)"),
            }
            probe.remove()
            return colors
        })
    }
}

export async function still(page, clip) {
    const deadline = Date.now() + 5000
    let last = await page.screenshot({ clip })

    for (;;) {
        await page.waitForTimeout(100)
        const next = await page.screenshot({ clip })
        if (next.equals(last)) {
            return next
        }
        if (Date.now() > deadline) {
            throw new Error("The page did not stop changing within 5 seconds")
        }

        last = next
    }
}

async function photoAsDataUri([url, box, scale, quality]) {
    const response = await fetch(url)
    if (!response.ok) {
        throw new Error(`${url} answered ${response.status}`)
    }

    let blob = await response.blob()
    const bitmap = await createImageBitmap(blob)
    const share = Math.min(
        1,
        Math.max(
            (box.width * scale) / bitmap.width,
            (box.height * scale) / bitmap.height,
        ),
    )
    if (share < 1 || blob.type !== "image/webp") {
        const canvas = new OffscreenCanvas(
            Math.round(bitmap.width * share),
            Math.round(bitmap.height * share),
        )
        canvas
            .getContext("2d")
            .drawImage(bitmap, 0, 0, canvas.width, canvas.height)
        blob = await canvas.convertToBlob({ type: "image/webp", quality })
    }

    return new Promise((resolve, reject) => {
        const reader = new FileReader()
        reader.onload = () => resolve(reader.result)
        reader.onerror = () => reject(reader.error)
        reader.readAsDataURL(blob)
    })
}

function isFullSize(source) {
    return !source.startsWith("data:") || source.length > RASTER_MAX_LENGTH
}

function easeInOut(share) {
    return (1 - Math.cos(Math.PI * share)) / 2
}

async function registerFonts() {
    const register = (family, weight, bytes) => {
        const isRegistered = domotion.registerWebfont(
            family,
            weight,
            "normal",
            bytes,
            undefined,
            undefined,
            String(weight),
        )
        if (!isRegistered) {
            throw new Error(`domotion cannot read ${family} ${weight}`)
        }
    }

    for (const { family, package: name } of FONTS) {
        for (const weight of FONT_WEIGHTS) {
            register(family, weight, await fontBytes(name, weight))
        }
    }

    register(
        "Font Awesome 5 Free",
        900,
        await readFile(path.join(staticFolder, "webfonts/fa-solid-900.ttf")),
    )
}

// domotion reads no WOFF2, though it registers one without an error
async function fontBytes(name, weight) {
    const compressed = await readFile(fontFile(name, weight))
    return Buffer.from(await wawoff2.decompress(compressed))
}

function fontFile(name, weight) {
    return require.resolve(
        `@fontsource/${name}/files/${name}-latin-${weight}-normal.woff2`,
    )
}

function fontStyles() {
    const faces = FONTS.flatMap(({ family, package: name }) =>
        FONT_WEIGHTS.map(
            (weight) =>
                `@font-face { font-family: "${family}"; font-weight: ${weight}; src: url("${FONTS_PATH}${name}.${weight}") format("woff2"); }`,
        ),
    )
    const tokens = FONTS.map(({ token, family }) => `${token}: "${family}";`)

    return [...faces, `:root { ${tokens.join(" ")} }`, FORM_FONT_STYLES].join(
        "\n",
    )
}
