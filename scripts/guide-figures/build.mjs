import { mkdir, readFile, rm, writeFile } from "node:fs/promises"
import path from "node:path"

import { compareWithPage, picturesAt, problemsOf } from "./check.mjs"
import {
    chosenScenes,
    hintMarkup,
    manifestWith,
    sceneNames,
} from "./scenes.mjs"
import { outFolder, repoRoot, seededLibrary, withLibrary } from "./seeded.mjs"
import { findJar } from "./server.mjs"
import { launchBrowser, openStage } from "./stage.mjs"

// Dark only, to save build time. For both themes, use ["light", "dark"]
const THEMES = ["dark"]

const runFolder = path.join(outFolder, "run")
const reviewFolder = path.join(outFolder, "review")
const figuresFolder = path.join(repoRoot, "altitude/static/images/guide")
const manifestFile = path.join(figuresFolder, "figures.json")

async function makeFigure(browser, { session, scene, theme }) {
    const name = `${scene.name}.${theme}`
    const { title, description, play, view, viewport, setUp, maxBytes } = scene

    const stage = await openStage(browser, {
        session,
        theme,
        path: view,
        viewport,
        setUp,
    })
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
        ...problemsOf(svg, maxBytes),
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
    const scenes = await chosenScenes("scenes")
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
                await withLibrary(
                    jar,
                    seeded,
                    { folder: runFolder, look: scene.look },
                    async (session) =>
                        figures.push(
                            await makeFigure(browser, {
                                session,
                                scene,
                                theme,
                            }),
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

await main()
