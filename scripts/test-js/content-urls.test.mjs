/**
 * The content URLs the client builds (`altitude/static/js/common/content-urls.js`), which must
 * match the server's `Urls.Content.preview` and content route, and the repointing of a grid cell's image
 * at a new Preview after a render, and whether an original is there. Run by `make test-js`.
 */
import { test } from "node:test"
import assert from "node:assert/strict"

import {
    displayUrl,
    isOriginalGone,
    isOutOfReach,
    previewUrl,
    repointImage,
} from "../../altitude/static/js/common/content-urls.js"

const repo = "5009277e-6c3d-4103-8b19-c41ddb8f22ad"
const asset = "323689d6-9cc2-46f8-8e44-c518bf96129c"

test("A positive revision uses the edited Preview, while zero or no revision uses the original Preview", () => {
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

test("A Display image URL carries its revision", () => {
    assert.equal(
        displayUrl(repo, asset, 2),
        `/content/r/${repo}/display/${asset}?v=2`,
    )
})

test("The Preview of the latest or an older version uses its key, that of the imported file none, and an edited one only its revision", () => {
    const [latest, older] = ["0f3a5c7e9b1d2f46", "7d2b4c6e8f0a1b3c"]
    for (const key of [latest, older]) {
        assert.equal(
            previewUrl(repo, asset, 0, key),
            `/content/r/${repo}/preview/${asset}?c=${key}`,
        )
    }
    for (const none of ["", undefined]) {
        assert.equal(
            previewUrl(repo, asset, 0, none),
            `/content/r/${repo}/preview/${asset}`,
        )
    }
    assert.equal(
        previewUrl(repo, asset, 3, latest),
        `/content/r/${repo}/preview/${asset}?v=3`,
    )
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

test("A visible image updates both src and data-src", () => {
    const old = previewUrl(repo, asset)
    const img = cellImage({ src: old, dataSrc: old })
    assert.equal(repointImage(img, previewUrl(repo, asset, 1)), true)
    assert.equal(img.dataset.src, previewUrl(repo, asset, 1))
    assert.equal(img.getAttribute("src"), previewUrl(repo, asset, 1))
})

test("A released image keeps its placeholder and updates only the data-src used by the lazy loader", () => {
    const placeholder = "data:image/gif;base64,R0lGOD"
    const img = cellImage({
        src: placeholder,
        dataSrc: previewUrl(repo, asset),
    })
    assert.equal(repointImage(img, previewUrl(repo, asset, 1)), true)
    assert.equal(img.dataset.src, previewUrl(repo, asset, 1))
    assert.equal(img.getAttribute("src"), placeholder)
})

test("An unloaded image updates only data-src, and an image already pointing to the right URL stays unchanged", () => {
    const img = cellImage({ src: null, dataSrc: previewUrl(repo, asset) })
    assert.equal(repointImage(img, previewUrl(repo, asset, 1)), true)
    assert.equal(img.getAttribute("src"), null)
    assert.equal(repointImage(img, previewUrl(repo, asset, 1)), false)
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
