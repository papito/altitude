/**
 * The content URLs the client builds (`altitude/static/js/common/content-urls.js`), which must
 * match the server's `Urls.Content.preview`, `Urls.Content.original` and content route, and the repointing of a grid cell's image
 * at a new Preview after a render, and whether an original is there. Run by `make test-js`.
 */
import { test } from "node:test"
import assert from "node:assert/strict"

import {
    displayUrl,
    isOriginalGone,
    originalUrl,
    previewUrl,
    repointImage,
} from "../../altitude/static/js/common/content-urls.js"

const repo = "5009277e-6c3d-4103-8b19-c41ddb8f22ad"
const asset = "323689d6-9cc2-46f8-8e44-c518bf96129c"

test("a Preview is the edited one by its revision above 0, and the original's at 0 or with none", () => {
    assert.equal(
        previewUrl(repo, asset, 3),
        `/content/r/${repo}/preview/${asset}?v=3`,
    )
    assert.equal(
        previewUrl(repo, asset, 0),
        `/content/r/${repo}/preview/${asset}`,
    )
    assert.equal(previewUrl(repo, asset), `/content/r/${repo}/preview/${asset}`)
    assert.equal(
        previewUrl(repo, asset, undefined),
        `/content/r/${repo}/preview/${asset}`,
    )
})

test("the Display image is named by its revision, the original by nothing", () => {
    assert.equal(
        displayUrl(repo, asset, 2),
        `/content/r/${repo}/display/${asset}?v=2`,
    )
    assert.equal(originalUrl(repo, asset), `/content/r/${repo}/file/${asset}`)
})

test("an External asset's original and unedited Preview carry the key of their content, an edited image its revision alone", () => {
    const key = "0f3a5c7e9b1d2f46"
    assert.equal(
        previewUrl(repo, asset, 0, key),
        `/content/r/${repo}/preview/${asset}?c=${key}`,
    )
    assert.equal(
        previewUrl(repo, asset, 3, key),
        `/content/r/${repo}/preview/${asset}?v=3`,
    )
    assert.equal(
        originalUrl(repo, asset, key),
        `/content/r/${repo}/file/${asset}?c=${key}`,
    )
    for (const none of [null, undefined]) {
        assert.equal(
            previewUrl(repo, asset, 0, none),
            `/content/r/${repo}/preview/${asset}`,
        )
        assert.equal(
            originalUrl(repo, asset, none),
            `/content/r/${repo}/file/${asset}`,
        )
    }
})

/** A stand-in for a cell's `<img>`: its `src` attribute, its `data-src` and the `src` property's writes */
function cellImage({ src, dataSrc }) {
    const attributes = new Map(src === null ? [] : [["src", src]])
    return {
        dataset: { src: dataSrc },
        getAttribute: (name) => attributes.get(name) ?? null,
        get src() {
            return attributes.get("src")
        },
        set src(value) {
            attributes.set("src", value)
        },
    }
}

test("a shown image is repointed in both its src and data-src", () => {
    const old = previewUrl(repo, asset)
    const img = cellImage({ src: old, dataSrc: old })
    assert.equal(repointImage(img, previewUrl(repo, asset, 1)), true)
    assert.equal(img.dataset.src, previewUrl(repo, asset, 1))
    assert.equal(img.getAttribute("src"), previewUrl(repo, asset, 1))
})

test("a released image keeps its placeholder and is repointed in data-src alone, which the lazy loader reads", () => {
    const placeholder = "data:image/gif;base64,R0lGOD"
    const img = cellImage({
        src: placeholder,
        dataSrc: previewUrl(repo, asset),
    })
    assert.equal(repointImage(img, previewUrl(repo, asset, 1)), true)
    assert.equal(img.dataset.src, previewUrl(repo, asset, 1))
    assert.equal(img.getAttribute("src"), placeholder)
})

test("an image not loaded yet (no src) is repointed in data-src alone, and one already pointed is left alone", () => {
    const img = cellImage({ src: null, dataSrc: previewUrl(repo, asset) })
    assert.equal(repointImage(img, previewUrl(repo, asset, 1)), true)
    assert.equal(img.getAttribute("src"), null)
    assert.equal(repointImage(img, previewUrl(repo, asset, 1)), false)
})

test("an original is gone where the server has none at its URL, asked for one byte and not from the cache", async (t) => {
    const url = originalUrl(repo, asset)
    const answers = [206, 200, 404, 403, 500]
    const found = []

    for (const status of answers) {
        const fetched = t.mock.method(globalThis, "fetch", async () => ({
            status,
        }))
        found.push(await isOriginalGone(url))
        const [[asked, options]] = fetched.mock.calls.map(
            ({ arguments: given }) => given,
        )
        assert.equal(asked, url)
        assert.equal(options.cache, "no-store")
        assert.deepEqual(options.headers, { Range: "bytes=0-0" })
        fetched.mock.restore()
    }
    assert.deepEqual(found, [false, false, true, false, false])

    // A server that does not answer says nothing of the file
    t.mock.method(globalThis, "fetch", async () => {
        throw new TypeError("Failed to fetch")
    })
    assert.equal(await isOriginalGone(url), false)
})
