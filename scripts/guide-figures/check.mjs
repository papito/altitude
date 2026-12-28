import { DEVICE_SCALE } from "./stage.mjs"

const MAX_BYTES = 300_000

const BLOCK_PX = 8
const MAX_BLOCK_DIFFERENCE = 30
const MAX_MEAN_DIFFERENCE = 2
// The browser can place a line of text up to a CSS pixel apart in the page and
// in the figure
const SHIFTS = [-2, -1, 0, 1, 2]

export function problemsOf(svg, maxBytes = MAX_BYTES) {
    const problems = []
    const bytes = Buffer.byteLength(svg)

    if (bytes > maxBytes) {
        problems.push(`it is ${bytes} bytes, over ${maxBytes}`)
    }

    for (const element of ["script", "foreignObject", "iframe"]) {
        if (svg.includes(`<${element}`)) {
            problems.push(`it has a <${element}>`)
        }
    }

    // An SVG in an <img> loads no other file. The comparison would not
    // show one missing, as it inlines the SVG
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
        async ([pngs, size, scale, shifts]) => {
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
            const distance = (left, top, right, bottom, dx, dy) => {
                let sum = 0
                for (let y = top; y < bottom; y++) {
                    const row = Math.min(Math.max(y + dy, 0), a.height - 1)
                    for (let x = left; x < right; x++) {
                        const column = Math.min(
                            Math.max(x + dx, 0),
                            a.width - 1,
                        )
                        const i = 4 * (y * a.width + x)
                        const j = 4 * (row * a.width + column)
                        for (let channel = 0; channel < 3; channel++) {
                            sum += Math.abs(
                                a.data[i + channel] - b.data[j + channel],
                            )
                        }
                    }
                }

                return sum
            }

            let worst = { difference: 0, x: 0, y: 0 }
            let total = 0
            for (let top = 0; top < a.height; top += size) {
                for (let left = 0; left < a.width; left += size) {
                    const right = Math.min(left + size, a.width)
                    const bottom = Math.min(top + size, a.height)
                    let sum = Infinity
                    for (const dy of shifts) {
                        for (const dx of shifts) {
                            sum = Math.min(
                                sum,
                                distance(left, top, right, bottom, dx, dy),
                            )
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
            SHIFTS,
        ],
    )
}
