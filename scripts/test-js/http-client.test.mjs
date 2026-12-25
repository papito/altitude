/**
 * What the HTTP client sends, and what it makes of the answer (`altitude/static/js/http/client.js`). Run by
 * `make test-js`.
 */
import { beforeEach, test } from "node:test"
import assert from "node:assert/strict"
import { StandInRequest } from "./stand-ins.mjs"
import { http, HttpError, allowHttpStatuses } from "../../altitude/static/js/http/client.js"

/** The requests sent, newest last. A test settles each by the browser's own events */
let sent
/** Where the window was sent */
let wentTo

globalThis.XMLHttpRequest = class extends StandInRequest {
    send(body) {
        this.body = body
        sent.push(this)
    }
}

beforeEach(() => {
    sent = []
    wentTo = []
    globalThis.window = {
        location: { pathname: "/r/library", search: "?view=triage", assign: (url) => wentTo.push(url) },
    }
})

/** The error of a request that has to fail */
const failureOf = (request) =>
    request.then(
        () => assert.fail("the request succeeded"),
        (error) => {
            assert.ok(error instanceof HttpError)
            return error
        },
    )

test("Each kind of request sends its body, its parameters and headers that ask for JSON", () => {
    const file = new Blob(["photo"])
    http.get("/list", { params: { q: "a&b c", none: null, missing: undefined, zero: 0 } })
    http.get("/cells?zoom=3", { params: { q: "x" } })
    http.post("/close")
    http.put("/move", { ids: ["1"] })
    http.delete("/assets", { data: { ids: ["2"] } })
    http.post("/files", file, { headers: { "Content-Type": "application/octet-stream" } })

    const url = new URL(sent[0].url, "http://page")
    assert.deepEqual([...url.searchParams], [["q", "a&b c"], ["zero", "0"]])
    assert.deepEqual(
        sent.slice(1).map((xhr) => [xhr.method, xhr.url, xhr.body, xhr.headers["Content-Type"]]),
        [
            ["GET", "/cells?zoom=3&q=x", undefined, undefined],
            ["POST", "/close", undefined, undefined],
            ["PUT", "/move", '{"ids":["1"]}', "application/json"],
            ["DELETE", "/assets", '{"ids":["2"]}', "application/json"],
            ["POST", "/files", file, "application/octet-stream"],
        ],
    )
    assert.ok(sent.every((xhr) => xhr.headers.Accept.includes("application/json")))
})

test("JSON is parsed unless the caller asks for text, and any other answer is left as it is", async () => {
    const answered = async (request, ...answer) => {
        sent.at(-1).answer(...answer)
        return request
    }

    const json = await answered(http.get("/a"), 200, '{"count":2}', { "app-success-detail": '{"a": "b: c"}', "x-empty": "" })
    assert.deepEqual(json.data, { count: 2 })
    assert.deepEqual(json.headers, { "app-success-detail": '{"a": "b: c"}', "x-empty": "" })
    assert.equal((await answered(http.get("/a", { responseType: "text" }), 200, "12")).data, "12")
    assert.equal((await answered(http.get("/a"), 200, "<p>12</p>")).data, "<p>12</p>")
    assert.equal((await answered(http.get("/a"), 204)).data, "")
})

test("A refusal rejects with its answer, unless the caller allows its status", async () => {
    const refused = failureOf(http.put("/move", {}))
    sent[0].answer(409, '{"error":"Taken"}')
    const { response, config, isTimeout } = await refused
    assert.deepEqual([response.status, response.data, config.url, isTimeout], [409, { error: "Taken" }, "/move", false])

    const allowed = http.put("/move", {}, { validateStatus: allowHttpStatuses(409) })
    sent[1].answer(409, "Taken")
    assert.equal((await allowed).data, "Taken")
    assert.deepEqual(wentTo, [])
})

test("A 401 sends the window to the login, unless nobody asked for the request", async () => {
    const unasked = failureOf(http.get("/tree", { isUnasked: true }))
    sent[0].answer(401)
    assert.equal((await unasked).response.status, 401)
    assert.deepEqual(wentTo, [])

    const asked = failureOf(http.get("/tree"))
    sent[1].answer(401)
    await asked
    assert.deepEqual(wentTo, [`/login?redirect=${encodeURIComponent("/r/library?view=triage")}`])
})

test("A request with no answer rejects with no response, and tells a timeout from a lost connection", async () => {
    const late = failureOf(http.get("/a", { timeout: 60 }))
    assert.equal(sent[0].timeout, 60)
    sent[0].ontimeout()
    const lost = failureOf(http.get("/a"))
    sent[1].onerror()

    assert.deepEqual(
        [await late, await lost].map(({ response, isTimeout }) => [response, isTimeout]),
        [[undefined, true], [undefined, false]],
    )
})

test("Aborting the signal cancels a request that is out, and keeps a later one from being sent", async () => {
    const canceller = new AbortController()
    const out = failureOf(http.get("/a", { signal: canceller.signal }))
    canceller.abort()
    assert.equal((await out).response, undefined)

    await failureOf(http.get("/a", { signal: canceller.signal }))
    assert.equal(sent.length, 1)
})

test("An answered request lets go of its signal", async () => {
    const canceller = new AbortController()
    const request = http.get("/a", { signal: canceller.signal })
    sent[0].abort = () => assert.fail("an answered request was aborted")
    sent[0].answer(200)
    await request
    canceller.abort()
})

test("An upload tells of the bytes sent", () => {
    const loaded = []
    http.post("/files", new Blob(["photo"]), { onUploadProgress: (event) => loaded.push(event.loaded) })
    sent[0].upload.onprogress({ loaded: 3 })
    assert.deepEqual(loaded, [3])
})
