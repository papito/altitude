/**
 * The TODO rows on the client: which metadata fields this browser shows, the TODO row's on until turned off
 * (`altitude/static/js/search-results/metadata-fields.js`), and when rows are read again, of which assets, in how many
 * requests (`altitude/static/js/search-results/todo-refresh.js`). The modules load behind a `window` stand-in, as
 * `constants.js` sets `window.Const`, and the fields are remembered in a stand-in for `localStorage`. Run by
 * `make test-js`.
 */
import { test } from "node:test"
import assert from "node:assert/strict"

globalThis.window = globalThis

const { Const } = await import("../../altitude/static/js/constants.js")
const { readShownFields, writeShownFields, TRIAGE_TODOS_FIELD } = await import(
    "../../altitude/static/js/search-results/metadata-fields.js"
)
const { ALL, NONE, batchesOf, createTodoRefresh } = await import(
    "../../altitude/static/js/search-results/todo-refresh.js"
)

/** A stand-in for `localStorage`, holding `entries` */
function storage(entries = {}) {
    const kept = new Map(Object.entries(entries))
    return {
        kept,
        getItem: (key) => kept.get(key) ?? null,
        setItem: (key, value) => kept.set(key, String(value)),
        removeItem: (key) => kept.delete(key),
    }
}

const LIST = Const.localStore.gridMetadataFields
const HIDDEN = Const.localStore.hideTriageTodos

test("With nothing kept, the TODO row's field is the one shown", () => {
    assert.deepEqual(readShownFields(storage()), [TRIAGE_TODOS_FIELD])
})

test("A list saved before the TODO row existed leaves it on, and an older comma-separated list still loads", () => {
    assert.deepEqual(readShownFields(storage({ [LIST]: '["fileName","fileSize"]' })), [
        "fileName",
        "fileSize",
        TRIAGE_TODOS_FIELD,
    ])
    assert.deepEqual(readShownFields(storage({ [LIST]: "fileName,dimensions" })), [
        "fileName",
        "dimensions",
        TRIAGE_TODOS_FIELD,
    ])
    // A value that is no list shows the defaults alone
    assert.deepEqual(readShownFields(storage({ [LIST]: "42" })), [TRIAGE_TODOS_FIELD])
})

test("The TODO row turned off stays off, whatever the list names", () => {
    assert.deepEqual(readShownFields(storage({ [LIST]: '["fileName"]', [HIDDEN]: "true" })), ["fileName"])
    // The key alone decides: a list naming the row's field does not turn it on
    assert.deepEqual(readShownFields(storage({ [LIST]: `["${TRIAGE_TODOS_FIELD}"]`, [HIDDEN]: "true" })), [])
})

test("Writing keeps the TODO row's field out of the list and sets its key only while it is off", () => {
    const kept = storage()

    writeShownFields(kept, new Set(["fileName"]))
    assert.equal(kept.getItem(LIST), '["fileName"]')
    assert.equal(kept.getItem(HIDDEN), "true")
    assert.deepEqual(readShownFields(kept), ["fileName"])

    writeShownFields(kept, new Set(["fileName", TRIAGE_TODOS_FIELD]))
    assert.equal(kept.getItem(LIST), '["fileName"]')
    assert.equal(kept.getItem(HIDDEN), null)
    assert.deepEqual(readShownFields(kept), ["fileName", TRIAGE_TODOS_FIELD])
})

test("Batches keep the order and hold at most the size", () => {
    assert.deepEqual(batchesOf([1, 2, 3, 4, 5], 2), [[1, 2], [3, 4], [5]])
    assert.deepEqual(batchesOf([1, 2], 2), [[1, 2]])
    assert.deepEqual(batchesOf([], 2), [])
})

// Lets the microtasks and promise callbacks queued so far run
const settled = () => new Promise((resolve) => setImmediate(resolve))

/**
 * A refresh over a grid holding `loaded` (asset IDs, an asset repeated as a Location grouping repeats it), whose reads the
 * test answers by hand, in batches of `batchSize`
 */
function setUp({ loaded = [], batchSize = 3, on = true } = {}) {
    const reads = []
    const failures = []
    const state = { on }
    const todoRefresh = createTodoRefresh({
        isOn: () => state.on,
        assetIdsOf: (asked) => [...new Set(asked === ALL ? loaded : asked.filter((id) => loaded.includes(id)))],
        refresh: (assetIds) =>
            new Promise((resolve, reject) => {
                reads.push({ assetIds, resolve, reject })
            }),
        onFailure: (error) => failures.push(error.message),
        batchSize,
    })
    return { todoRefresh, reads, failures, state }
}

test("The asks of one task are one read of their assets together", async () => {
    const { todoRefresh, reads } = setUp({ loaded: ["a", "b", "c"] })

    todoRefresh.ask(["a"])
    todoRefresh.ask(["b", "a"])
    assert.equal(reads.length, 0, "nothing is read before the task ends")
    await settled()

    assert.deepEqual(reads.map((read) => read.assetIds), [["a", "b"]])
})

test("An ask for every loaded cell takes in the others, each asset once", async () => {
    const { todoRefresh, reads } = setUp({ loaded: ["a", "b", "a", "c"], batchSize: 10 })

    todoRefresh.ask(["b"])
    todoRefresh.ask()
    todoRefresh.ask(["z"])
    await settled()

    assert.deepEqual(reads.map((read) => read.assetIds), [["a", "b", "c"]])
})

test("Only assets with a cell are read, and with none left nothing is", async () => {
    const { todoRefresh, reads } = setUp({ loaded: ["a"] })

    todoRefresh.ask(["gone", "a"])
    await settled()
    assert.deepEqual(reads.map((read) => read.assetIds), [["a"]])
    reads[0].resolve()
    await settled()

    todoRefresh.ask(["gone"])
    todoRefresh.ask([])
    await settled()
    assert.equal(reads.length, 1)
})

test("Many assets are read in batches, one request at a time, in order", async () => {
    const { todoRefresh, reads } = setUp({ loaded: ["a", "b", "c", "d", "e", "f", "g"], batchSize: 3 })

    todoRefresh.ask()
    await settled()
    assert.deepEqual(reads.map((read) => read.assetIds), [["a", "b", "c"]])

    reads[0].resolve()
    await settled()
    assert.deepEqual(reads.map((read) => read.assetIds), [["a", "b", "c"], ["d", "e", "f"]])

    reads[1].resolve()
    await settled()
    assert.deepEqual(reads.at(-1).assetIds, ["g"])
})

test("An ask made while a read is out is read once that one lands, joined with every other ask made meanwhile", async () => {
    const { todoRefresh, reads } = setUp({ loaded: ["a", "b", "c"] })

    todoRefresh.ask(["a"])
    await settled()
    todoRefresh.ask(["b"])
    await settled()
    todoRefresh.ask(["c"])
    await settled()
    assert.equal(reads.length, 1, "no second request while the first is out")

    reads[0].resolve()
    await settled()
    assert.deepEqual(reads.map((read) => read.assetIds), [["a"], ["b", "c"]])
})

test("A failed read is reported and the asks go on", async () => {
    const { todoRefresh, reads, failures } = setUp({ loaded: ["a", "b", "c", "d"], batchSize: 2 })

    todoRefresh.ask()
    await settled()
    reads[0].reject(new Error("HTTP 503"))
    await settled()
    assert.deepEqual(failures, ["HTTP 503"])
    assert.deepEqual(reads.at(-1).assetIds, ["c", "d"], "the next batch is read all the same")

    reads[1].resolve()
    await settled()
    todoRefresh.ask(["a"])
    await settled()
    assert.deepEqual(reads.at(-1).assetIds, ["a"])
})

for (const [name, none] of [
    ["NONE", NONE],
    ["An empty list", []],
]) {
    test(`${name} asks for nothing, beside an ask for every loaded cell too`, async () => {
        const { todoRefresh, reads } = setUp({ loaded: ["a", "b"] })

        todoRefresh.ask(none)
        await settled()
        assert.equal(reads.length, 0, "it is no ask for every cell")

        todoRefresh.ask()
        todoRefresh.ask(none)
        await settled()
        assert.deepEqual(reads.map((read) => read.assetIds), [["a", "b"]])

        todoRefresh.ask(none)
        reads[0].resolve()
        await settled()
        assert.equal(reads.length, 1, "made while a read is out, it adds no read after it")
    })
}

test("NONE keeps the assets asked for in the same task", async () => {
    const { todoRefresh, reads } = setUp({ loaded: ["a", "b"] })

    todoRefresh.ask(["a"])
    todoRefresh.ask(NONE)
    await settled()

    assert.deepEqual(reads.map((read) => read.assetIds), [["a"]])
})

test("A read that gets no answer, as one whose time ran out, lets the asks made meanwhile go out", async () => {
    const { todoRefresh, reads, failures } = setUp({ loaded: ["a", "b"] })

    todoRefresh.ask(["a"])
    await settled()
    todoRefresh.ask(["b"])
    await settled()
    assert.equal(reads.length, 1, "the ask waits for the read that is out")

    // axios's error for a request past its `timeout`: no response
    reads[0].reject(Object.assign(new Error("timeout of 60000ms exceeded"), { code: "ECONNABORTED" }))
    await settled()
    assert.deepEqual(failures, ["timeout of 60000ms exceeded"])
    assert.deepEqual(reads.map((read) => read.assetIds), [["a"], ["b"]])
})

test("Nothing is asked while the refresh is off", async () => {
    const { todoRefresh, reads, state } = setUp({ loaded: ["a"], on: false })

    todoRefresh.ask(["a"])
    todoRefresh.ask()
    await settled()
    assert.equal(reads.length, 0)

    state.on = true
    todoRefresh.ask(["a"])
    await settled()
    assert.deepEqual(reads.map((read) => read.assetIds), [["a"]])
})
