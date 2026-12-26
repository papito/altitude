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

// Not the app's system fonts: a figure embeds the glyphs it shows, which the
// license of macOS' system font forbids
const FONTS = [
    { token: "--font", family: "Inter", package: "inter" },
    {
        token: "--font-nav",
        family: "JetBrains Mono",
        package: "jetbrains-mono",
    },
]
const FONT_WEIGHTS = [400, 500, 600, 700]

const FORM_FONT_STYLES =
    "button, input, select, textarea { font-family: var(--font); }"

// domotion leaves out the children of `display: contents`, and paints the
// shadow of a box with no background under the box too
const CAPTURE_STYLES = `
    #searchControl .batch-ops > .actions { display: flex; }
    #content, #explorer { box-shadow: none; }
`
// domotion draws no ::before or ::after that has a mask or a clip path, or
// whose element has no height, so these get real elements in their place
const DRAWN_BY_PSEUDO_ELEMENTS =
    "#assets .checkmark, .histogram .crushed, .histogram .blown"

const ACCOUNT_KEY_STYLES = ".account-keys { display: none !important; }"

// domotion draws only the first tile of a repeated gradient, and no shadow
// around a box with a backdrop blur
const UNDRAWN_STYLES = `
    .divider::before { display: none; }
    #modalContainer .modal-box { box-shadow: var(--sheen-shadow) !important; }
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

export async function openStage(browser, { session, theme, path: view = "" }) {
    const context = await browser.newContext({
        viewport: VIEWPORT,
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
