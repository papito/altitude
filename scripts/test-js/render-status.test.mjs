/**
 * What a render leaves the grid showing (`altitude/static/js/edit/render-status.js`): the asset's cells at
 * the Preview of the revision the server names. Run by `make test-js`.
 */
import { afterEach, test } from "node:test"
import assert from "node:assert/strict"

import { standInForBrowser } from "./stand-ins.mjs"

standInForBrowser()

const { swapGridPreviews } =
    await import("../../altitude/static/js/edit/render-status.js")

const repoId = "5009277e-6c3d-4103-8b19-c41ddb8f22ad"
const assetId = "323689d6-9cc2-46f8-8e44-c518bf96129c"
const preview = `/content/r/${repoId}/preview/${assetId}`

/** Puts cells in the grid, each showing the image of its `src` */
function showing(...images) {
    const cells = images.map(({ src, contentKey }) => {
        const img = {
            dataset: {
                src,
                ...(contentKey === undefined ? {} : { contentKey }),
            },
            src,
            getAttribute: () => img.src,
        }
        return {
            img,
            closest: () => ({ querySelector: () => img }),
        }
    })
    globalThis.document.querySelectorAll = () => cells
    return cells.map((cell) => cell.img)
}

afterEach(() => {
    globalThis.document.querySelectorAll = () => []
})

test("a render points every cell of the asset at the edited Preview of its revision", () => {
    const images = showing({ src: preview }, { src: `${preview}?v=1` })
    assert.equal(swapGridPreviews({ repoId, assetId, rev: 2 }), 2)
    for (const img of images) {
        assert.equal(img.src, `${preview}?v=2`)
        assert.equal(img.dataset.src, `${preview}?v=2`)
    }
    assert.equal(swapGridPreviews({ repoId, assetId, rev: 2 }), 0)
})

test("an Edit taken back shows the original's Preview again, an External asset's by the key its cell has", () => {
    const [own, external] = showing(
        { src: `${preview}?v=2` },
        { src: `${preview}?v=2`, contentKey: "0f3a5c7e9b1d2f46" },
    )
    assert.equal(swapGridPreviews({ repoId, assetId, rev: 0 }), 2)
    assert.equal(own.src, preview)
    assert.equal(external.src, `${preview}?c=0f3a5c7e9b1d2f46`)
})
