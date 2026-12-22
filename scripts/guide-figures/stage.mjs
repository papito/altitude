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
    #content { box-shadow: none; }
`
// Nor does it draw a ::before or ::after through a mask, or at all in an element with no height, and these are drawn by theirs
// alone: they get real elements in their place
const DRAWN_BY_PSEUDO_ELEMENTS = "#assets .checkmark"

// The keys an account can change, as `ShortcutHints.html` writes them. Hidden: a figure's reader may have other keys
const ACCOUNT_KEY_STYLES = ".account-keys { display: none !important; }"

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
        content: `${await fontStyles()}\n${ACCOUNT_KEY_STYLES}`,
    })
    await page.evaluate(() => document.fonts.ready)

    return new Stage(page)
}

class Stage {
    #clip = null
    // The figure's clock, in milliseconds
    #now = 0
    // The pointer's positions, when its button was held, and the app's selection box, each in the page's pixels
    #pointer = []
    #holds = []
    #boxes = []
    #frames = []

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
    }

    /** Moves the pointer in a line, starting and ending slowly, and follows the selection box the app draws */
    async moveTo(point, { ms }) {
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
        }

        this.#now = start + ms
    }

    /** The selection box on the page, in the page's pixels; null while there is none */
    get box() {
        return this.#boxes.at(-1)?.rect ?? null
    }

    /** Takes the page as it is now: what the figure shows from this moment of its clock on */
    async capture() {
        const { page, clip } = this
        await this.#inlinePhotos()
        await this.#requireOwnFonts()

        const screenshot = await page.screenshot({ clip })
        const restore = await this.#makeDrawable()
        const altered = await page.screenshot({ clip })
        if (!screenshot.equals(altered)) {
            throw new Error(
                "What the stage changes for a capture shows on the page: the app's styles have moved on, so review CAPTURE_STYLES and DRAWN_BY_PSEUDO_ELEMENTS",
            )
        }

        const tree = await domotion.captureElementTree(page, "#content", clip)
        await restore()

        this.#frames.push({ at: this.#now, tree, screenshot })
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
        const svg = domotion.generateAnimatedSvg({
            width,
            height,
            title,
            desc: description,
            background: colors.background,
            fontFaceCss: domotion.getEmbeddedFontFaceCss(),
            frames,
        })

        const layer = overlay({
            pointer: this.#pointer.map((sample) => this.#inClip(sample)),
            holds: this.#holds,
            boxes: this.#boxes.map(({ at, rect }) => ({
                at,
                rect: rect && this.#inClip(rect),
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

    // The photos take the session to read, which the page has and domotion does not
    async #inlinePhotos() {
        await this.page.evaluate(async () => {
            const asDataUri = async (url) => {
                const response = await fetch(url)
                if (!response.ok) {
                    throw new Error(`${url} answered ${response.status}`)
                }

                const blob = await response.blob()
                return new Promise((resolve, reject) => {
                    const reader = new FileReader()
                    reader.onload = () => resolve(reader.result)
                    reader.onerror = () => reject(reader.error)
                    reader.readAsDataURL(blob)
                })
            }

            for (const image of document.querySelectorAll(
                "#content img[data-src]",
            )) {
                image.src = await asDataUri(image.dataset.src)
                await image.decode()
                // Nor does the grid's lazy loading put the URL back
                image.removeAttribute("data-src")
            }
        })
    }

    // A system font's glyphs would otherwise end up in the figure unnoticed, from one control with a font of its own
    async #requireOwnFonts() {
        const client = await this.page.context().newCDPSession(this.page)
        await client.send("DOM.enable")
        await client.send("CSS.enable")
        const { root } = await client.send("DOM.getDocument", { depth: 0 })
        const { nodeIds } = await client.send("DOM.querySelectorAll", {
            nodeId: root.nodeId,
            selector: "#content, #content *",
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
                        standIns.push([host, standIn])
                    }
                }

                standIns.forEach(([host, standIn]) => host.append(standIn))
                style.textContent = `${styles} ${selector}::before, ${selector}::after { content: none !important; }`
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
