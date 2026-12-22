/**
 * What a scene works on: the app's page in a browser, signed in and in one theme, with the figures' fonts. A scene moves a real
 * mouse over it and says when the figure takes the page's state; the stage keeps both on the figure's own clock and composes them
 * into one SVG. The one module that knows domotion-svg, which captures the page as vectors.
 */
import { readFile } from "node:fs/promises"
import { createRequire } from "node:module"
import path from "node:path"
import { fileURLToPath } from "node:url"

import wawoff2 from "wawoff2"

import { overlay } from "./overlay.mjs"

const require = createRequire(import.meta.url)

// domotion downloads a glyph extractor and an ICU build at the first text it renders. Without them it reads the same fonts in
// JavaScript, which is all the figures' fonts need. Read when it loads, so set before
process.env.DOMOTION_DISABLE_HELPER = "1"
process.env.DOMOTION_DISABLE_ICU_HELPER = "1"
const domotion = await import("domotion-svg")

const staticFolder = path.resolve(
    path.dirname(fileURLToPath(import.meta.url)),
    "../../altitude/static",
)

const VIEWPORT = { width: 1240, height: 900 }

// The screenshots a figure is compared with (check.mjs) are taken at this scale, and so is the figure
export const DEVICE_SCALE = 2

// The figures' own fonts, both under the Open Font License, in place of the app's system fonts: a figure embeds the glyphs it
// shows, and the licence of macOS' system font does not allow that. They also lay a figure out the same on a machine with other system fonts
const FONTS = [
    { token: "--font", family: "Inter", package: "inter" },
    {
        token: "--font-nav",
        family: "JetBrains Mono",
        package: "jetbrains-mono",
    },
]
const FONT_WEIGHTS = [400, 500, 600, 700]

// A button, which the app leaves in the browser's own font, takes the page's here
const FORM_FONT_STYLES =
    "button, input, select, textarea { font-family: var(--font); }"

// In force only while domotion reads the page, around what it does not draw as a browser does. Each changes no pixel, which
// `capture` checks:
// - The children of `display: contents`, the batch ops' buttons, are left out
// - The shadow of a box with no background is painted under it, where a browser leaves it out
const CAPTURE_STYLES = `
    #searchControl .batch-ops > .actions { display: flex; }
    #content, #explorer { box-shadow: none; }
`
// Nor does it draw a ::before or ::after through a mask or a clip path, or at all in an element with no height, and these are
// drawn by theirs alone: they get real elements in their place
const DRAWN_BY_PSEUDO_ELEMENTS =
    "#assets .checkmark, .histogram .crushed, .histogram .blown"

// The keys an account can change, as `ShortcutHints.html` writes them. Hidden: a figure's reader may have other keys
const ACCOUNT_KEY_STYLES = ".account-keys { display: none !important; }"

// What domotion draws differently from a browser, and no change during a capture can fix. The stage's page goes without it,
// and so does every figure:
// - A divider's dotted grip, a repeated gradient tile: it draws the first tile alone
// - The shadow that a dialog casts: it draws none around a box that blurs what is behind it
const UNDRAWN_STYLES = `
    .divider::before { display: none; }
    #modalContainer .modal-box { box-shadow: var(--sheen-shadow) !important; }
`

// Glyphs that the figures' fonts lack, such as the "⋯" of a menu's button, and what stands in for each
const STAND_INS = { "⋯": "···" }

// A photo larger than this many times its shown size is shrunk to that size, at this quality: sharp in a figure, and a
// fraction of the bytes
const PHOTO_SCALE = 1.5
const PHOTO_QUALITY = 0.75

// How often the figure's clock samples a drag
const DRAG_STEP_MS = 60

export async function launchBrowser() {
    await registerFonts()
    return domotion.launchChromium()
}

/** Opens a view of the Library on a stage: `path` is what follows the Library's URL */
export async function openStage(browser, { session, theme, path: view = "" }) {
    const context = await browser.newContext({
        viewport: VIEWPORT,
        deviceScaleFactor: DEVICE_SCALE,
        colorScheme: theme,
    })
    await context.addCookies([
        { name: "auth_token", value: session.token, url: session.url },
    ])
    // `Const.localStore.theme`, as the nav's theme switch stores it
    await context.addInitScript(
        (chosen) => localStorage.setItem("theme", chosen),
        theme,
    )
    // A figure shows nothing that comes from outside, so it comes out the same on any day
    await context.route(
        (url) => url.origin !== session.url,
        (route) => route.abort(),
    )

    const page = await context.newPage()
    await page.goto(`${session.url}/r/${session.libraryId}${view}`)
    await page.addStyleTag({
        content: [await fontStyles(), ACCOUNT_KEY_STYLES, UNDRAWN_STYLES].join(
            "\n",
        ),
    })
    await page.evaluate(() => document.fonts.ready)

    return new Stage(page)
}

class Stage {
    #clip = null
    // The figure's clock, in milliseconds
    #now = 0
    // The pointer's positions, when its button was held, the app's selection box and what the pointer carries, each in the
    // page's pixels
    #pointer = []
    #holds = []
    #boxes = []
    #carried = []
    #frames = []
    // The photos read so far as data URIs, by their address and shown size
    #photos = new Map()

    /**
     * The element whose content the figure shows: the whole page, unless a scene names one that lies over the rest, as Curation
     * does. Otherwise the figure would also hold what is hidden under it
     */
    root = "body"

    constructor(page) {
        this.page = page
    }

    /** The part of the page the figure shows, in the page's pixels */
    get clip() {
        return this.#clip
    }

    /** A scene sets it before it captures. The whole pixels inside it are taken, since a picture has no others */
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

    /** Puts the pointer somewhere, in no time of the figure's */
    async pointAt(point) {
        await this.page.mouse.move(point.x, point.y)
        this.#pointer.push({ at: this.#now, ...point })
    }

    /** Lets the figure's clock run on with nothing moving */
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

    /**
     * Moves the pointer in a line, starting and ending slowly, and follows the selection box the app draws. `carrying` selects
     * what the app moves with the pointer, such as a dragged photo: the figure shows it moving until the button is released,
     * over the page as the app leaves it after lifting the element
     */
    async moveTo(point, { ms, carrying }) {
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
        }

        this.#now = start + ms
    }

    /** The selection box on the page, in the page's pixels; null while there is none */
    get box() {
        return this.#boxes.at(-1)?.rect ?? null
    }

    /** Takes the page as it is now: what the figure shows from this moment of its clock on */
    capture() {
        return this.#captureAt(this.#now)
    }

    async #captureAt(at) {
        const { clip } = this
        await this.#standIn()
        await this.#requireOwnFonts()

        // The overlay draws it, wherever the pointer is by then
        const showCarried = await this.#hide(this.#carrying?.selector)
        const { tree, screenshot } = await this.#drawable(clip, this.root)
        await showCarried()

        this.#frames.push({ at, tree, screenshot })
    }

    /** The figure, and when to compare its captures with the page: `{ svg, duration, moments }` */
    async compose({ title, description }) {
        const { width, height } = this.clip
        const duration = this.#now
        const colors = await this.#colors()

        // One set of embedded fonts for every frame, so the glyphs are in the file once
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
        // With the frames, so that the fonts hold its letters too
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
                // Halfway through the frame, clear of the cuts at its ends
                at: at + frames[index].duration / 2,
                screenshot,
            })),
        }
    }

    /** The account's keys by their shortcut's ID, as the page's key handlers read them */
    shortcutKeys() {
        return this.page.evaluate(() =>
            JSON.parse(document.getElementById("shortcutKeys").textContent),
        )
    }

    /** The app's stylesheet */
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

    /** What the pointer carries now, if anything */
    get #carrying() {
        const last = this.#carried.at(-1)
        return last?.places.at(-1).rect ? last : null
    }

    /** Records where the carried element is, and the first time also what it looks like */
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

        // One pixel in size, because the overlay scales what it places by the size of its `rect`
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
        // What the app leaves behind where it lifted the element
        await this.#captureAt(at)
    }

    /** Takes an element out of sight and returns what puts it back; with no selector, does nothing */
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

    /** A part of the page, of `root` alone, as domotion reads it and as the browser shows it: `{ tree, screenshot }` */
    async #drawable(clip, root) {
        const { page } = this
        const screenshot = await this.#still(clip)
        const restore = await this.#makeDrawable()
        const altered = await page.screenshot({ clip })
        if (!screenshot.equals(altered)) {
            throw new Error(
                "What the stage changes for a capture shows on the page: the app's styles have moved on, so review CAPTURE_STYLES and DRAWN_BY_PSEUDO_ELEMENTS",
            )
        }

        const tree = await domotion.captureElementTree(page, root, clip)
        await restore()
        await this.#inlinePhotos(tree)

        return { tree, screenshot }
    }

    /** A screenshot of a part of the page once it has stopped changing: the app fades in marks and loaded photos */
    async #still(clip) {
        const deadline = Date.now() + 5000
        let last = await this.page.screenshot({ clip })

        for (;;) {
            await this.page.waitForTimeout(100)
            const next = await this.page.screenshot({ clip })
            if (next.equals(last)) {
                return next
            }
            if (Date.now() > deadline) {
                throw new Error(
                    "The page did not stop changing within 5 seconds",
                )
            }

            last = next
        }
    }

    // Viselect places its box in the frame after a move
    #selectionBox() {
        return this.page.evaluate(async () => {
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

    /**
     * Puts the bytes of every photo into a captured tree, in place of its address: only the page has the session needed to
     * read the photos, not domotion. The page keeps its addresses, which the app relies on
     */
    async #inlinePhotos(tree) {
        const photos = []
        const collect = (nodes) => {
            for (const node of nodes) {
                if (node.imageSrc && !node.imageSrc.startsWith("data:")) {
                    photos.push(node)
                }
                collect(node.children ?? [])
            }
        }
        collect(tree)

        for (const node of photos) {
            const { imageSrc, width, height } = node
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
            node.imageSrc = this.#photos.get(key)
        }
    }

    // Again at every capture: the app renders its lists anew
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

    // A system font's glyphs would otherwise end up in the figure unnoticed, from one control with a font of its own
    async #requireOwnFonts() {
        // Only what the figure shows: under its stage Curation writes arrows, which the figures' fonts do not have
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

    /** Puts CAPTURE_STYLES and the stand-ins of DRAWN_BY_PSEUDO_ELEMENTS on the page, and returns what takes them off again */
    async #makeDrawable() {
        const added = await this.page.evaluateHandle(
            ([styles, selector]) => {
                const style = document.createElement("style")
                const standIns = []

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
                style.textContent = `${styles} :is(${selector})::before, :is(${selector})::after { content: none !important; }`
                document.head.append(style)

                return [style, ...standIns.map(([, standIn]) => standIn)]
            },
            [CAPTURE_STYLES, DRAWN_BY_PSEUDO_ELEMENTS],
        )

        return () =>
            added.evaluate((elements) =>
                elements.forEach((element) => element.remove()),
            )
    }

    /** The colors the overlay takes from the app, in the stage's theme */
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
                // `.selection-area`'s border
                box: resolved("var(--theme-neutral-3)"),
                held: resolved("var(--theme-primary)"),
            }
            probe.remove()
            return colors
        })
    }
}

/**
 * In the page: a photo as a data URI. An original is many times the pixels a figure shows of it, and the figure would hold
 * them all, so one larger than its `box` at `scale` is made that size. One that is not WebP becomes WebP, the smallest format
 */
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

function easeInOut(share) {
    return (1 - Math.cos(Math.PI * share)) / 2
}

// What domotion draws the text with: uncompressed, since it reads no WOFF2 here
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

/** A font of @fontsource by its package's name, uncompressed */
async function fontBytes(name, weight) {
    const compressed = await readFile(fontFile(name, weight))
    return Buffer.from(await wawoff2.decompress(compressed))
}

function fontFile(name, weight) {
    return require.resolve(
        `@fontsource/${name}/files/${name}-latin-${weight}-normal.woff2`,
    )
}

// What the browser lays the page out with: the same fonts
async function fontStyles() {
    const faces = await Promise.all(
        FONTS.flatMap(({ family, package: name }) =>
            FONT_WEIGHTS.map(async (weight) => {
                const bytes = await readFile(fontFile(name, weight))
                return `@font-face { font-family: "${family}"; font-weight: ${weight}; src: url("data:font/woff2;base64,${bytes.toString("base64")}") format("woff2"); }`
            }),
        ),
    )
    const tokens = FONTS.map(({ token, family }) => `${token}: "${family}";`)

    return [...faces, `:root { ${tokens.join(" ")} }`, FORM_FONT_STYLES].join(
        "\n",
    )
}
