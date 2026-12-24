/**
 * What an upload of the Import page makes of a file's answer (`altitude/static/js/import/upload-run.js`). Run by
 * `make test-js`.
 */
import { test } from "node:test"
import assert from "node:assert/strict"

import { standInForBrowser } from "./stand-ins.mjs"

let answerTo
const sent = []

standInForBrowser({
    http: {
        post: async (url) => {
            const [, what] = url.match(/([a-z]+)$/)
            sent.push(what)
            return what === "files" ? answerTo() : { data: { id: "import" } }
        },
    },
})
globalThis.addEventListener ??= () => {}
globalThis.removeEventListener ??= () => {}

const { runUpload } = await import("../../altitude/static/js/import/upload-run.js")

const refusal = (status, data) => () => {
    throw Object.assign(new Error(), { response: { status, data } })
}
const files = Array.from({ length: 10 }, (_, i) => ({ relPath: `${i}.jpg`, file: { size: 1 } }))

test("The server's own 503 ends the upload at once with its words, and a proxy's 503 fails only that file, after the retries", async (t) => {
    t.mock.timers.enable({ apis: ["setTimeout"] })
    const run = async (answer, some) => {
        answerTo = answer
        sent.length = 0
        const upload = runUpload({
            importsUrl: "/imports",
            files: some,
            signal: new AbortController().signal,
            onProgress() {},
        })
        let isOver = false
        upload.finally(() => (isOver = true))
        while (!isOver) {
            await new Promise(setImmediate)
            t.mock.timers.tick(1000)
        }
        const { stopped, failed } = await upload
        return { stopped, failed, sent: sent.filter((what) => what === "files").length }
    }

    // Those that were out together, once each
    assert.deepEqual(await run(refusal(503, { error: "Out of reach" }), files), {
        stopped: "Out of reach",
        failed: 0,
        sent: 3,
    })
    assert.equal(sent.at(-1), "close")

    assert.deepEqual(await run(refusal(503, "<html>"), files.slice(0, 1)), { stopped: null, failed: 1, sent: 3 })
    assert.deepEqual(sent.slice(-2), ["failures", "close"])
})
