import { createHash } from "node:crypto"
import { readFile, readdir } from "node:fs/promises"
import path from "node:path"
import { fileURLToPath, pathToFileURL } from "node:url"

import { labelsOf } from "../../altitude/static/js/common/shortcut-keys.js"

const here = path.dirname(fileURLToPath(import.meta.url))

export async function sceneNames(kind = "scenes") {
    return (await readdir(path.join(here, kind)))
        .filter((name) => name.endsWith(".mjs"))
        .map((name) => path.basename(name, ".mjs"))
        .sort()
}

export function hashOf(prose) {
    return createHash("sha256")
        .update(prose.replaceAll("\r\n", "\n"))
        .digest("hex")
        .slice(0, 12)
}

export function titleAndDescription(prose) {
    const [heading, paragraph] = prose
        .replaceAll("\r\n", "\n")
        .trim()
        .split(/\n{2,}/)

    if (!heading.startsWith("# ") || !paragraph || paragraph.startsWith("#")) {
        return null
    }

    return {
        title: heading.slice(2),
        description: paragraph.replaceAll("\n", " "),
    }
}

export function manifestWith(manifest, made, names) {
    const entries = { ...manifest, ...made }

    return Object.fromEntries(
        names
            .filter((name) => entries[name])
            .map((name) => [name, entries[name]]),
    )
}

export function hintMarkup(hint, keys) {
    const escaped = (text) =>
        text.replace(/[&<>]/g, (character) => `&#${character.charCodeAt()};`)
    const ticked = hint.replace(/\{([a-z-]+)\}/g, (_, id) => {
        if (!keys[id]) {
            throw new Error(`The hint "${hint}" names no shortcut: ${id}`)
        }

        return labelsOf(keys[id][0])
            .map((label) => `\`${label}\``)
            .join("+")
    })

    return ticked
        .split("`")
        .map((part, index) =>
            index % 2 ? `<kbd>${escaped(part)}</kbd>` : escaped(part),
        )
        .join("")
}

export async function chosenScenes(kind) {
    const names = await sceneNames(kind)
    const chosen = process.env.SCENE

    if (chosen && !names.includes(chosen)) {
        throw new Error(`No scene ${chosen}: there are ${names.join(", ")}`)
    }

    return Promise.all(
        (chosen ? [chosen] : names).map(async (name) => ({
            name,
            ...(await loadScene(name, kind)),
        })),
    )
}

export async function loadScene(name, kind = "scenes") {
    const file = (extension) => path.join(here, kind, `${name}.${extension}`)
    const scene = await import(pathToFileURL(file("mjs")))
    const prose = await readFile(file("md"), "utf8").catch(() => {
        throw new Error(
            `${kind}/${name}.md is missing: every scene needs its prose`,
        )
    })

    const hash = hashOf(prose)
    if (scene.proseHash !== hash) {
        throw new Error(
            `${kind}/${name}.md no longer matches ${name}.mjs. Update the script, then set its proseHash to "${hash}"`,
        )
    }

    const opening = titleAndDescription(prose)
    if (!opening) {
        throw new Error(
            `${kind}/${name}.md must start with its title as a heading, then its description as a paragraph`,
        )
    }

    return { ...scene, ...opening }
}
