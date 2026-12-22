/**
 * Makes the user guide's figures (`make guide-figures`; README.md): starts Altitude on a copy of a seeded Library, performs each
 * scene of scenes/ in a browser, once per theme, and writes it as one animated SVG per theme. figures.json, beside them, gives
 * the server each figure's description, size and hint.
 *
 *   SCENE  the one scene to make, by its file's name without the extension; every scene when unset
 *   FRESH  set to 1 to seed the Library anew rather than take the one an earlier run left
 *   JAR    the platform jar to run, instead of the one ./mill altitude.platformJar built
 */
import { createHash } from "node:crypto"
import { constants } from "node:fs"
import { cp, mkdir, readFile, rm, writeFile } from "node:fs/promises"
import path from "node:path"
import { fileURLToPath } from "node:url"

import { compareWithPage, picturesAt, problemsOf } from "./check.mjs"
import {
    LIBRARY_KEY,
    fetchPhotos,
    importPhotos,
    organizePhotos,
    setUp,
    signIn,
} from "./library.mjs"
import { hintMarkup, loadScene, manifestWith, sceneNames } from "./scenes.mjs"
import { findJar, startServer } from "./server.mjs"
import { launchBrowser, openStage } from "./stage.mjs"

const THEMES = ["light", "dark"]

const here = path.dirname(fileURLToPath(import.meta.url))
const repoRoot = path.resolve(here, "../..")
const outFolder = path.join(repoRoot, "out/guide-figures")
const reviewFolder = path.join(outFolder, "review")
const figuresFolder = path.join(repoRoot, "altitude/static/images/guide")
const manifestFile = path.join(figuresFolder, "figures.json")

/** A Data directory that holds the imported photos, made once and never run on again: `{ dataDir, libraryId }` */
async function seededLibrary(jar) {
    const schema = await readFile(
        path.join(repoRoot, "altitude/resources/migrations/sqlite/all.sql"),
    )
    const key = createHash("sha256")
        .update(LIBRARY_KEY)
        .update(schema)
        .digest("hex")
        .slice(0, 12)
    const folder = path.join(outFolder, `library-${key}`)
    const dataDir = path.join(folder, "data")
    const stamp = path.join(folder, "seeded.json")

    if (process.env.FRESH !== "1") {
        // Written last, so a seeding that was cut short is done again
        const seeded = await readFile(stamp, "utf8").catch(() => null)
        if (seeded) {
            return { dataDir, ...JSON.parse(seeded) }
        }
    }

    const photos = await fetchPhotos(path.join(outFolder, "photos"))
    await rm(folder, { recursive: true, force: true })
    await mkdir(dataDir, { recursive: true })

    console.log(`Importing ${photos.length} photos into a blank Library`)
    const server = await startServer({
        jar,
        dataDir,
        logFile: path.join(folder, "server.log"),
    })
    let session
    try {
        session = await setUp(server.url)
        await importPhotos(session, photos)
        await organizePhotos(session)
    } finally {
        await server.stop()
    }

    const { libraryId } = session
    await writeFile(stamp, JSON.stringify({ libraryId }))
    return { dataDir, libraryId }
}

async function scenesToMake() {
    const names = await sceneNames()
    const chosen = process.env.SCENE

    if (chosen && !names.includes(chosen)) {
        throw new Error(`No scene ${chosen}: there are ${names.join(", ")}`)
    }

    return Promise.all(
        (chosen ? [chosen] : names).map(async (name) => ({
            name,
            ...(await loadScene(name)),
        })),
    )
}

/** Performs a scene and writes its figure in one theme, once it passes every check; the pictures to review come first */
async function makeFigure(browser, { session, scene, theme }) {
    const name = `${scene.name}.${theme}`
    const { title, description, play, view } = scene

    const stage = await openStage(browser, { session, theme, path: view })
    // A hint that names no shortcut ends the build here, before the figure is made
    const hint =
        scene.hint && hintMarkup(scene.hint, await stage.shortcutKeys())
    await writeFile(
        path.join(reviewFolder, "app.css"),
        await stage.stylesheet(),
    )
    await play(stage).catch((error) => {
        throw new Error(`${name}: ${error.message}`, { cause: error })
    })
    const { clip } = stage
    const { svg, duration, moments } = await stage.compose({
        title,
        description,
    })
    await stage.close()

    const review = (suffix, content) =>
        writeFile(path.join(reviewFolder, `${name}.${suffix}`), content)
    const comparisons = await compareWithPage(browser, { svg, moments, clip })
    await review("svg", svg)
    for (const [index, { drawn }] of comparisons.entries()) {
        await review(`${index + 1}-page.png`, moments[index].screenshot)
        await review(`${index + 1}-figure.png`, drawn)
    }
    const times = Array.from(
        { length: 8 },
        (_, i) => (duration * (i + 0.5)) / 8,
    )
    const pictures = await picturesAt(browser, { svg, times, clip })
    for (const [index, picture] of pictures.entries()) {
        await review(`at-${Math.round(times[index])}ms.png`, picture)
    }

    const problems = [
        ...problemsOf(svg),
        ...comparisons
            .filter(({ isAlike }) => !isAlike)
            .map(
                ({ at, mean, worst }) =>
                    `at ${at} ms it differs from the page by ${mean} on the whole and by ${worst.difference} around ${worst.x},${worst.y}`,
            ),
    ]
    if (problems.length > 0) {
        throw new Error(
            `${name} is not written: ${problems.join("; ")}. Its pictures are in ${reviewFolder}`,
        )
    }

    await writeFile(path.join(figuresFolder, `${name}.svg`), svg)
    const worst = Math.max(...comparisons.map((c) => c.worst.difference))
    console.log(
        `${name}.svg: ${Math.round(Buffer.byteLength(svg) / 1000)} kB, ${duration / 1000} s, at most ${worst} of 255 from the page`,
    )

    return {
        name,
        theme,
        title,
        hint,
        width: clip.width,
        height: clip.height,
    }
}

/** Lists a scene in figures.json once its figures are written. Every theme's <img> gets the same size, so the figures must match */
async function listFigures({ name, description, hint }, figures) {
    const [{ width, height }] = figures
    if (
        figures.some(
            (figure) => figure.width !== width || figure.height !== height,
        )
    ) {
        throw new Error(`${name} differs in size between themes`)
    }

    const manifest = JSON.parse(
        await readFile(manifestFile, "utf8").catch(() => "{}"),
    )
    const listed = manifestWith(
        manifest,
        { [name]: { description, width, height, hint } },
        await sceneNames(),
    )
    await writeFile(manifestFile, `${JSON.stringify(listed, null, 4)}\n`)
}

/**
 * Every figure made, each in its theme, as the app shows it (`includes/guide_figure`): through an <img>, its hint over it in the
 * default keys, styled by the app's stylesheet
 */
function previewPage(figures) {
    const items = figures.map(
        ({ name, theme, title, hint, width, height }) =>
            `<section style="color-scheme: ${theme}"><figure class="guide-figure"><img src="${name}.svg" width="${width}" height="${height}" alt="${title}">${hint ? `<figcaption>${hint}</figcaption>` : ""}</figure><p>${name}</p></section>`,
    )

    return `<!doctype html><meta charset="utf-8"><title>Guide figures</title>
<link rel="stylesheet" href="app.css">
<style>
body { display: block; }
section { padding: 32px; background: var(--theme-neutral-2); color: var(--theme-neutral-4); }
</style>
${items.join("\n")}
`
}

async function main() {
    const scenes = await scenesToMake()
    const jar = await findJar(repoRoot)
    const seeded = await seededLibrary(jar)
    await rm(reviewFolder, { recursive: true, force: true })
    await mkdir(reviewFolder, { recursive: true })
    await mkdir(figuresFolder, { recursive: true })

    const browser = await launchBrowser()
    const figures = []
    try {
        for (const scene of scenes) {
            for (const theme of THEMES) {
                await withLibrary(jar, seeded, async (session) =>
                    figures.push(
                        await makeFigure(browser, { session, scene, theme }),
                    ),
                )
            }
            await listFigures(scene, figures.slice(-THEMES.length))
        }
    } finally {
        await browser.close()
    }

    await writeFile(
        path.join(reviewFolder, "preview.html"),
        previewPage(figures),
    )
    console.log(`To review: ${path.join(reviewFolder, "preview.html")}`)
}

/** Runs Altitude on a copy of the seeded Library, since a scene may change what it holds */
async function withLibrary(jar, { dataDir, libraryId }, work) {
    const folder = path.join(outFolder, "run")
    const copy = path.join(folder, "data")
    await rm(folder, { recursive: true, force: true })
    await mkdir(folder, { recursive: true })
    await cp(dataDir, copy, {
        recursive: true,
        mode: constants.COPYFILE_FICLONE,
    })

    const server = await startServer({
        jar,
        dataDir: copy,
        logFile: path.join(folder, "server.log"),
    })
    try {
        const token = await signIn(server.url)
        await work({ url: server.url, libraryId, token })
    } finally {
        await server.stop()
    }
}

await main()
