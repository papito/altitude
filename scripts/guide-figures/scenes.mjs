/**
 * The scenes in scenes/. Each is a prose file (`<name>.md`) that says what the figure shows, and the script written from it
 * (`<name>.mjs`), which records the prose's hash. The figure's title and description come from the prose.
 */
import { createHash } from "node:crypto"
import { readFile, readdir } from "node:fs/promises"
import path from "node:path"
import { fileURLToPath } from "node:url"

import { labelsOf } from "../../altitude/static/js/common/shortcut-keys.js"

const folder = path.join(path.dirname(fileURLToPath(import.meta.url)), "scenes")

export async function sceneNames() {
    return (await readdir(folder))
        .filter((name) => name.endsWith(".mjs"))
        .map((name) => path.basename(name, ".mjs"))
        .sort()
}

/** The hash of a scene's prose. Ignores line endings, which Git may change on checkout */
export function hashOf(prose) {
    return createHash("sha256")
        .update(prose.replaceAll("\r\n", "\n"))
        .digest("hex")
        .slice(0, 12)
}

/** The figure's title and description, from the start of its prose. Null if either is missing */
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

/** `manifest` updated with the entries of `made`, limited to `names` and in their order. The server reads it (`GuideFigures`) */
export function manifestWith(manifest, made, names) {
    const entries = { ...manifest, ...made }

    return Object.fromEntries(
        names
            .filter((name) => entries[name])
            .map((name) => [name, entries[name]]),
    )
}

/**
 * A hint as the app writes it (`ShortcutKeys.hintHtml`), for the review page. `keys` are a page's `#shortcutKeys`: each
 * shortcut's keys by its ID. Throws if the hint names a shortcut that is not among them
 */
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

/**
 * Loads a scene: what its script exports, with the title and description from its prose. Throws if the prose is missing, no
 * longer matches `proseHash`, or does not start with a title and a description
 */
export async function loadScene(name) {
    const scene = await import(`./scenes/${name}.mjs`)
    const prose = await readFile(path.join(folder, `${name}.md`), "utf8").catch(
        () => {
            throw new Error(
                `scenes/${name}.md is missing: every scene needs its prose`,
            )
        },
    )

    const hash = hashOf(prose)
    if (scene.proseHash !== hash) {
        throw new Error(
            `scenes/${name}.md no longer matches ${name}.mjs. Update the script, then set its proseHash to "${hash}"`,
        )
    }

    const opening = titleAndDescription(prose)
    if (!opening) {
        throw new Error(
            `scenes/${name}.md must start with the figure's title as a heading, then its description as a paragraph`,
        )
    }

    return { ...scene, ...opening }
}
