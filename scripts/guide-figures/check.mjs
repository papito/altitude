/**
 * What a figure has to be before it is written: one self-contained file an <img> can show, and a picture of the app as it is.
 */
import { DEVICE_SCALE } from "./stage.mjs"

// The app serves a figure to every reader of the guide, in both themes
const MAX_BYTES = 300_000

// The figure and the page are compared by the difference of their color channels, of 255, in two ways. By the most different
// square of BLOCK_PX CSS pixels, which finds a small thing missing or wrong; text, which the two draw a little differently, is
// what the limit leaves room for. And by the mean of the whole picture, which finds a tint too faint for any one square
const BLOCK_PX = 8
const MAX_BLOCK_DIFFERENCE = 30
const MAX_MEAN_DIFFERENCE = 2

/** What is wrong with the file itself, a line each */
export function problemsOf(svg) {
    const problems = []
    const bytes = Buffer.byteLength(svg)

    if (bytes > MAX_BYTES) {
        problems.push(`it is ${bytes} bytes, over ${MAX_BYTES}`)
    }

    for (const element of ["script", "foreignObject", "iframe"]) {
        if (svg.includes(`<${element}`)) {
            problems.push(`it has a <${element}>`)
        }
    }

    // An <img> loads nothing a figure points at. A namespace is a name, not an address
    const references = [
        ...svg.matchAll(/(?:href|src)="([^"]*)"/g),
        ...svg.matchAll(/url\(\s*["']?([^"')]*)/g),
    ].map(([, target]) => target)
    for (const target of new Set(references)) {
        if (!target.startsWith("#") && !/^data:(image|font)\//.test(target)) {
            problems.push(`it points at ${target.slice(0, 80)}`)
        }
    }

    return problems
}

/**
 * Shows the figure at each of its moments, without the overlay, and compares it with the page's screenshot of that moment:
 * `{ at, mean, worst: { difference, x, y }, isAlike, drawn }`, where `worst` is the most different square and `drawn` the
 * figure's own picture
 */
export async function compareWithPage(browser, { svg, moments, clip }) {
    const page = await openFigure(browser, svg, clip)
    await page.addStyleTag({ content: ".overlay { display: none; }" })

    const results = []
    for (const { at, screenshot } of moments) {
        await seek(page, at)
        const drawn = await page.screenshot()
        const { mean, worst } = await difference(page, screenshot, drawn)
        const isAlike =
            mean <= MAX_MEAN_DIFFERENCE &&
            worst.difference <= MAX_BLOCK_DIFFERENCE
        results.push({ at, mean, worst, isAlike, drawn })
    }

    await page.context().close()
    return results
}

/** The figure as a reader sees it at the given times: a PNG each */
export async function picturesAt(browser, { svg, times, clip }) {
    const page = await openFigure(browser, svg, clip)
    const pictures = []

    for (const at of times) {
        await seek(page, at)
        pictures.push(await page.screenshot())
    }

    await page.context().close()
    return pictures
}

async function openFigure(browser, svg, { width, height }) {
    const context = await browser.newContext({
        viewport: { width, height },
        deviceScaleFactor: DEVICE_SCALE,
    })
    const page = await context.newPage()
    const markup = svg.slice(svg.indexOf("<svg"))
    await page.setContent(
        `<!doctype html><style>body { margin: 0 } svg { display: block }</style>${markup}`,
    )
    await page.evaluate(() => document.fonts.ready)

    return page
}

function seek(page, at) {
    return page.evaluate(async (time) => {
        for (const animation of document.getAnimations()) {
            animation.pause()
            animation.currentTime = time
        }

        await new Promise((resolve) =>
            requestAnimationFrame(() => requestAnimationFrame(resolve)),
        )
    }, at)
}

function difference(page, expected, actual) {
    return page.evaluate(
        async ([pngs, size, scale]) => {
            const [a, b] = await Promise.all(
                pngs.map(async (png) => {
                    const response = await fetch(`data:image/png;base64,${png}`)
                    const bitmap = await createImageBitmap(
                        await response.blob(),
                    )
                    const { width, height } = bitmap
                    const context = new OffscreenCanvas(
                        width,
                        height,
                    ).getContext("2d")
                    context.drawImage(bitmap, 0, 0)
                    return context.getImageData(0, 0, width, height)
                }),
            )
            if (a.width !== b.width || a.height !== b.height) {
                throw new Error(
                    `The page's picture is ${a.width}x${a.height}, the figure's ${b.width}x${b.height}`,
                )
            }

            const rounded = (number) => Math.round(number * 10) / 10
            let worst = { difference: 0, x: 0, y: 0 }
            let total = 0
            for (let top = 0; top < a.height; top += size) {
                for (let left = 0; left < a.width; left += size) {
                    const right = Math.min(left + size, a.width)
                    const bottom = Math.min(top + size, a.height)
                    let sum = 0
                    for (let y = top; y < bottom; y++) {
                        for (let x = left; x < right; x++) {
                            const i = 4 * (y * a.width + x)
                            for (let channel = 0; channel < 3; channel++) {
                                sum += Math.abs(
                                    a.data[i + channel] - b.data[i + channel],
                                )
                            }
                        }
                    }

                    total += sum
                    const difference =
                        sum / (3 * (right - left) * (bottom - top))
                    if (difference > worst.difference) {
                        worst = {
                            difference: rounded(difference),
                            x: left / scale,
                            y: top / scale,
                        }
                    }
                }
            }

            return { worst, mean: rounded(total / (3 * a.width * a.height)) }
        },
        [
            [expected.toString("base64"), actual.toString("base64")],
            BLOCK_PX * DEVICE_SCALE,
            DEVICE_SCALE,
        ],
    )
}
