/**
 * The URLs of an asset's files that the client builds (`altitude/static/js/common/content-urls.js`), which must
 * match the server's `Urls.Content.preview`, content route and export route, and the repointing of a grid cell's image
 * at another Preview, and whether an original is there. Run by `make test-js`.
 */
import { test } from "node:test"
import assert from "node:assert/strict"

import {
    exportUrl,
    isOriginalGone,
    isOutOfReach,
    previewSources,
    previewUrl,
    repointImage,
} from "../../altitude/static/js/common/content-urls.js"

const repo = "5009277e-6c3d-4103-8b19-c41ddb8f22ad"
const asset = "323689d6-9cc2-46f8-8e44-c518bf96129c"
const key = "0f3a5c7e9b1d2f46"

test("The Preview of the latest or an older version uses its key, and that of the imported file none", () => {
    for (const ofVersion of [key, "7d2b4c6e8f0a1b3c"]) {
        assert.equal(
            previewUrl(repo, asset, ofVersion),
            `/content/r/${repo}/preview/${asset}?c=${ofVersion}`,
        )
    }
    for (const none of ["", undefined]) {
        assert.equal(
            previewUrl(repo, asset, none),
            `/content/r/${repo}/preview/${asset}`,
        )
    }
})

test("A cell's image names both Previews of the version, each with its width", () => {
    const preview = `/content/r/${repo}/preview/${asset}?c=${key}`
    const large = `/content/r/${repo}/large-preview/${asset}?c=${key}`
    assert.deepEqual(previewSources(repo, asset, key), {
        src: preview,
        srcset: `${preview} 200w, ${large} 384w`,
    })
})

test("A Download names an older version by its number and its key, and the latest version by neither", () => {
    const url = `/export/r/${repo}/file/${asset}`
    const cases = [
        [null, url],
        [{ version: 2, fileKey: key }, `${url}?version=2&c=${key}`],
        [{ version: 1, fileKey: "" }, `${url}?version=1`],
    ]
    for (const [olderVersion, expected] of cases) {
        assert.equal(exportUrl(repo, asset, olderVersion), expected)
    }
})

/** A stand-in for a cell's `<img>`: its attributes and `data-` attributes, and the writes of its properties */
function cellImage({ loaded, named }) {
    return {
        ...loaded,
        dataset: { ...named },
        getAttribute: (name) => loaded[name] ?? null,
    }
}

const old = previewSources(repo, asset)
const latest = previewSources(repo, asset, key)

test("A visible image updates what it shows and what the lazy loader reads", () => {
    const img = cellImage({ loaded: old, named: old })
    assert.equal(repointImage(img, latest), true)
    assert.deepEqual(img.dataset, latest)
    assert.deepEqual({ src: img.src, srcset: img.srcset }, latest)
})

test("A released or unloaded image updates only what the lazy loader reads", () => {
    for (const src of ["data:image/gif;base64,R0lGOD", undefined]) {
        const img = cellImage({ loaded: { src }, named: old })
        assert.equal(repointImage(img, latest), true)
        assert.deepEqual(img.dataset, latest)
        assert.deepEqual([img.src, img.srcset], [src, undefined])
    }
})

test("An image that already names the version stays as it is", () => {
    const img = cellImage({ loaded: {}, named: latest })
    assert.equal(repointImage(img, latest), false)
})

test("A fresh single-byte request tells a missing original and files out of reach from any other failure", async (t) => {
    const url = `/content/r/${repo}/file/${asset}`
    const answers = [206, 200, 404, 403, 500, 503]
    const found = []
    const outOfReach = []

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
        outOfReach.push(await isOutOfReach(url))
        fetched.mock.restore()
    }
    assert.deepEqual(found, [false, false, true, false, false, false])
    assert.deepEqual(outOfReach, [false, false, false, false, false, true])

    // A server that does not answer says nothing of the file
    t.mock.method(globalThis, "fetch", async () => {
        throw new TypeError("Failed to fetch")
    })
    assert.equal(await isOriginalGone(url), false)
    assert.equal(await isOutOfReach(url), false)
})
