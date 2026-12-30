import { mkdir, writeFile } from "node:fs/promises"
import path from "node:path"

import { chosenScenes } from "./scenes.mjs"
import { repoRoot, seededLibrary, withLibrary } from "./seeded.mjs"
import { findJar } from "./server.mjs"
import { Stage, launchBrowser, openPage, still } from "./stage.mjs"

const THEMES = ["light", "dark"]

const runFolder = path.join(repoRoot, "out/screenshots/run")
const screenshotsFolder = path.join(
    repoRoot,
    "altitude/static/images/screenshots",
)

// An unloaded photo is a 1-pixel placeholder, and a map's tiles never load:
// the browser loads nothing from outside
function picturesLoaded(page, clip) {
    return page.waitForFunction(
        (shown) => {
            const area = shown ?? {
                x: 0,
                y: 0,
                width: innerWidth,
                height: innerHeight,
            }

            return [...document.images]
                .filter(
                    ({ src }) =>
                        !src.startsWith("http") ||
                        src.startsWith(location.origin),
                )
                .filter((image) => {
                    const box = image.getBoundingClientRect()
                    return (
                        image.checkVisibility() &&
                        box.right > area.x &&
                        box.left < area.x + area.width &&
                        box.bottom > area.y &&
                        box.top < area.y + area.height
                    )
                })
                .every((image) => image.complete && image.naturalWidth > 1)
        },
        clip,
        { timeout: 5000 },
    )
}

async function takeScreenshot(browser, { session, scene, theme }) {
    const name = `${scene.name}.${theme}.png`
    const { play, view, viewport } = scene
    const page = await openPage(browser, {
        session,
        theme,
        path: view,
        viewport,
    })
    const stage = new Stage(page)
    await play(stage).catch((error) => {
        throw new Error(`${name}: ${error.message}`, { cause: error })
    })
    await page.evaluate(() => document.fonts.ready)
    await picturesLoaded(page, stage.clip).catch((error) => {
        throw new Error(
            `${name}: a photo in the picture has not loaded. The app loads one only once its middle is in view, so change the window's height or the clip`,
            { cause: error },
        )
    })

    const png = await still(page, stage.clip ?? undefined)
    await page.context().close()
    await writeFile(path.join(screenshotsFolder, name), png)
    console.log(`${name}: ${Math.round(png.length / 1000)} kB`)
}

async function main() {
    const scenes = await chosenScenes("screenshots")
    const jar = await findJar(repoRoot)
    const seeded = await seededLibrary(jar)
    await mkdir(screenshotsFolder, { recursive: true })

    const browser = await launchBrowser()
    try {
        for (const scene of scenes) {
            for (const theme of THEMES) {
                await withLibrary(
                    jar,
                    seeded,
                    { folder: runFolder, look: scene.look },
                    (session) =>
                        takeScreenshot(browser, { session, scene, theme }),
                )
            }
        }
    } finally {
        await browser.close()
    }

    console.log(`In ${screenshotsFolder}`)
}

await main()
