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

test("With nothing kept there is none", () => {
    assert.deepEqual(readRecentDestinations("library"), [])
})

test("The folder last moved into is first, and one moved into again comes first and is there once", () => {
    recordAll("library", "a", "b", "c")
    assert.deepEqual(readRecentDestinations("library"), ["c", "b", "a"])

    recordAll("library", "a")
    assert.deepEqual(readRecentDestinations("library"), ["a", "c", "b"])

    recordAll("library", "a")
    assert.deepEqual(readRecentDestinations("library"), ["a", "c", "b"])
})

test("Five are kept: a sixth folder takes the place of the oldest, and one of the five takes none", () => {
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

test("Each Library has its own five, all under the one key, by the folders' IDs alone", () => {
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

test("What another tab recorded meanwhile is read, and stays when this one records", () => {
    recordAll("library", "a")
    assert.deepEqual(readRecentDestinations("library"), ["a"])

    keep({ library: ["b", "a"], other: ["1"] })
    assert.deepEqual(readRecentDestinations("library"), ["b", "a"])

    recordAll("library", "c")
    assert.deepEqual(keptNow(), { library: ["c", "b", "a"], other: ["1"] })
})

for (const value of ["", "a,b", "null", "42", '"a"', '["a"]']) {
    test(`A kept value that is no object, ${value || "an empty one"}, reads as none and is written over`, () => {
        storage.setItem(KEY, value)
        assert.deepEqual(readRecentDestinations("library"), [])

        recordAll("library", "b")
        assert.deepEqual(keptNow(), { library: ["b"] })
    })
}

for (const value of [null, 42, "abc", { 0: "a" }]) {
    test(`A Library's value that is no list, ${JSON.stringify(value)}, reads as none and is written over alone`, () => {
        keep({ library: value, other: ["1"] })
        assert.deepEqual(readRecentDestinations("library"), [])

        recordAll("library", "b")
        assert.deepEqual(keptNow(), { library: ["b"], other: ["1"] })
    })
}

test("Storage the browser refuses whole reads as none, and a folder recorded is lost without an error", () => {
    for (const get of [refuse, () => undefined, refusingStorage]) {
        standIn(get)
        recordAll("library", "a")
        assert.deepEqual(readRecentDestinations("library"), [])
    }
})

test("A write refused, as by a full quota, is lost without an error and leaves what was kept", () => {
    recordAll("library", "a")

    standIn(() => ({ ...storage, setItem: refuse }))
    recordAll("library", "b")

    assert.deepEqual(readRecentDestinations("library"), ["a"])
})
