/**
 * The Recent destinations this browser remembers (`altitude/static/js/assets/recent-destinations.js`): their order and
 * number, each Library's apart from the others', what another tab writes meanwhile, and storage that holds something
 * else or refuses. The module loads behind a `window` stand-in, as `constants.js` sets `window.Const`, and remembers in
 * a stand-in for `localStorage`. Run by `make test-js`.
 */
import { beforeEach, test } from "node:test"
import assert from "node:assert/strict"
import { keepingStorage, refusingStorage } from "./stand-ins.mjs"

globalThis.window = globalThis

const { Const } = await import("../../altitude/static/js/constants.js")
const { readRecentDestinations, recordRecentDestination } =
    await import("../../altitude/static/js/assets/recent-destinations.js")

const KEY = Const.localStore.recentDestinations

/** What `localStorage` is while the browser refuses nothing, which every tab of it reads and writes */
let storage = null

const { setItem: refuse } = refusingStorage()

/** Puts a stand-in for `localStorage` in place, as what its getter answers */
const standIn = (get) =>
    Object.defineProperty(globalThis, "localStorage", {
        configurable: true,
        get,
    })

const keep = (value) => storage.setItem(KEY, JSON.stringify(value))
const keptNow = () => JSON.parse(storage.getItem(KEY))

const recordAll = (repoId, ...folderIds) =>
    folderIds.forEach((folderId) => recordRecentDestination(repoId, folderId))

beforeEach(() => {
    storage = keepingStorage()
    standIn(() => storage)
})

test("Empty storage has no Recent destinations", () => {
    assert.deepEqual(readRecentDestinations("library"), [])
})

test("The latest destination comes first, and revisiting it moves it to the front without a duplicate", () => {
    recordAll("library", "a", "b", "c")
    assert.deepEqual(readRecentDestinations("library"), ["c", "b", "a"])

    recordAll("library", "a")
    assert.deepEqual(readRecentDestinations("library"), ["a", "c", "b"])

    recordAll("library", "a")
    assert.deepEqual(readRecentDestinations("library"), ["a", "c", "b"])
})

test("A sixth distinct Recent destination replaces the oldest, and revisiting a saved one evicts nothing", () => {
    recordAll("library", "a", "b", "c", "d", "e")
    assert.deepEqual(readRecentDestinations("library"), [
        "e",
        "d",
        "c",
        "b",
        "a",
    ])

    recordAll("library", "a")
    assert.deepEqual(readRecentDestinations("library"), [
        "a",
        "e",
        "d",
        "c",
        "b",
    ])

    recordAll("library", "f")
    assert.deepEqual(readRecentDestinations("library"), [
        "f",
        "a",
        "e",
        "d",
        "c",
    ])
})

test("Each Library stores its own five destination IDs under the shared storage key", () => {
    recordAll("library", "a", "b")
    recordAll("other", "1", "2", "3", "4", "5", "6")

    assert.deepEqual(readRecentDestinations("library"), ["b", "a"])
    assert.deepEqual(readRecentDestinations("other"), ["6", "5", "4", "3", "2"])
    assert.deepEqual(readRecentDestinations("third"), [])

    assert.equal(storage.length, 1)
    assert.deepEqual(keptNow(), {
        library: ["b", "a"],
        other: ["6", "5", "4", "3", "2"],
    })
})

test("Recording a destination reads and preserves changes saved by another tab", () => {
    recordAll("library", "a")
    assert.deepEqual(readRecentDestinations("library"), ["a"])

    keep({ library: ["b", "a"], other: ["1"] })
    assert.deepEqual(readRecentDestinations("library"), ["b", "a"])

    recordAll("library", "c")
    assert.deepEqual(keptNow(), { library: ["c", "b", "a"], other: ["1"] })
})

for (const value of ["", "a,b", "null", '"a"', '["a"]']) {
    test(`A stored non-object value (${value || "empty"}) is read as empty and replaced`, () => {
        storage.setItem(KEY, value)
        assert.deepEqual(readRecentDestinations("library"), [])

        recordAll("library", "b")
        assert.deepEqual(keptNow(), { library: ["b"] })
    })
}

for (const value of [null, 42, "abc", { 0: "a" }]) {
    test(`A non-list value for a Library (${JSON.stringify(value)}) is read as empty and only that Library's value is replaced`, () => {
        keep({ library: value, other: ["1"] })
        assert.deepEqual(readRecentDestinations("library"), [])

        recordAll("library", "b")
        assert.deepEqual(keptNow(), { library: ["b"], other: ["1"] })
    })
}

test("Blocked browser storage reads as empty and silently drops writes", () => {
    for (const get of [refuse, () => undefined, refusingStorage]) {
        standIn(get)
        recordAll("library", "a")
        assert.deepEqual(readRecentDestinations("library"), [])
    }
})

test("A refused write leaves stored destinations intact and raises no error", () => {
    recordAll("library", "a")

    standIn(() => ({ ...storage, setItem: refuse }))
    recordAll("library", "b")

    assert.deepEqual(readRecentDestinations("library"), ["a"])
})
