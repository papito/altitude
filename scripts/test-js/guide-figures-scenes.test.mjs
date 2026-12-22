/**
 * The scenes of the guide figures (`scripts/guide-figures/scenes.mjs`): each script records the hash of its current prose. Run by
 * `make test-js`.
 */
import { test } from "node:test"
import assert from "node:assert/strict"

import {
    hashOf,
    loadScene,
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
