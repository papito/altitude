/**
 * The figure and screenshot scenes (`scripts/guide-figures/scenes.mjs`): each script records the hash of its current prose, and
 * the manifest lists only existing figures. Screenshot scenes load from their own folder. The review page's hint has the keys
 * of the shortcuts it names. Run by `make test-js`.
 */
import { test } from "node:test"
import assert from "node:assert/strict"

import {
    hashOf,
    hintMarkup,
    loadScene,
    manifestWith,
    sceneNames,
    titleAndDescription,
} from "../guide-figures/scenes.mjs"

test("Every scene's script records the hash of its current prose", async () => {
    const names = await sceneNames()

    assert.ok(names.length > 0)
    for (const name of names) {
        await assert.doesNotReject(loadScene(name))
    }
})

test("A screenshot's scene is read from the screenshots' own folder", async () => {
    const names = await sceneNames("screenshots")

    assert.ok(names.includes("library-overview"))
    for (const name of names) {
        await assert.doesNotReject(loadScene(name, "screenshots"))
    }
})

test("A prose file's hash ignores line endings and changes with its words", () => {
    const hash = hashOf("# A scene\n\nThe pointer rests.\n")

    assert.equal(hashOf("# A scene\r\n\r\nThe pointer rests.\r\n"), hash)
    assert.notEqual(hashOf("# A scene\n\nThe pointer moves.\n"), hash)
})

test("A figure's title and description are its prose's heading and first paragraph", () => {
    const prose =
        "# Select one photo\r\n\r\nThe pointer rests on a photo\r\nand clicks it.\r\n\r\n## Shows\r\n\r\nThe grid.\r\n"

    assert.deepEqual(titleAndDescription(prose), {
        title: "Select one photo",
        description: "The pointer rests on a photo and clicks it.",
    })
})

test("A prose file with no heading, or no paragraph under it, gives no title or description", () => {
    assert.equal(titleAndDescription("The pointer rests.\n"), null)
    assert.equal(titleAndDescription("# Select one photo\n\n## Shows\n"), null)
})

test("The manifest updates rebuilt scenes, keeps the others, drops deleted ones and follows the order of the names", () => {
    const manifest = {
        "select-drag": { width: 752 },
        "open-detail": { width: 600 },
        removed: { width: 100 },
    }

    const listed = manifestWith(manifest, { "open-detail": { width: 640 } }, [
        "new-scene",
        "open-detail",
        "select-drag",
    ])

    assert.deepEqual(Object.entries(listed), [
        ["open-detail", { width: 640 }],
        ["select-drag", { width: 752 }],
    ])
})

test("The review page's hint writes fixed keys as they are and a named shortcut's keys from the page", () => {
    const keys = { "select-all": ["mod a"], redo: ["mod shift z", "mod y"] }

    assert.equal(
        hintMarkup("`Shift`+`Click` to select <one> photo", keys),
        "<kbd>Shift</kbd>+<kbd>Click</kbd> to select &#60;one&#62; photo",
    )
    assert.equal(
        hintMarkup("{select-all} or {redo}", keys),
        "<kbd>Ctrl/Cmd</kbd>+<kbd>A</kbd> or <kbd>Ctrl/Cmd</kbd>+<kbd>Shift</kbd>+<kbd>Z</kbd>",
    )
})

test("A hint that names a shortcut the page does not have is refused, naming it", () => {
    assert.throws(
        () => hintMarkup("{no-such-shortcut} to select", {}),
        /no-such-shortcut/,
    )
})
