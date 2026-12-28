/**
 * Which search the nav's search field runs, and the words it shows (`js/search-results/search-mode.js`): by Keyword, by
 * Describe, or All options, the advanced search panel's. Run by `make test-js`.
 */
import { test } from "node:test"
import assert from "node:assert/strict"
import { standInForStorage } from "./stand-ins.mjs"

globalThis.window = globalThis
standInForStorage()

const js = "../../altitude/static/js/"
const { seedSearchParams } = await import(`${js}stores/search-params.js`)
const { modeOf, searchFor, SearchMode, wordsOf } = await import(
    `${js}search-results/search-mode.js`
)
const { keyword, describe, all } = SearchMode

const of = (search, picked = keyword) =>
    modeOf(seedSearchParams(search), picked)

test("A search by words alone or by a description alone shows as its own mode, whatever was picked", () => {
    for (const picked of [keyword, describe]) {
        assert.equal(of("?q=beach", picked), keyword)
        assert.equal(of("?describe=a+cactus", picked), describe)
        assert.equal(of("?view=triage&describe=a+cactus", picked), describe)
    }
})

test("A search that the field cannot hold on its own shows as All options", () => {
    for (const search of [
        "?q=beach&describe=a+cactus",
        "?q=beach&folderId=trips",
        "?describe=a+cactus&personId=ann",
        "?folderId=trips&locationId=lisbon",
        "?personId=ann,bob",
        "?takenFrom=2024-06-01",
        "?fieldValues=colour:red",
        "?albumId=best&fieldValues=colour:red",
        "?q=beach&fieldValues=colour:red",
    ]) {
        assert.equal(of(search), all, search)
    }
})

test("Browsing a view, a folder, a Person, an album or a Location keeps the mode that was picked", () => {
    for (const search of [
        "",
        "?view=trashbin",
        "?folderId=trips",
        "?personId=ann",
        "?albumId=best",
        "?locationId=lisbon",
        "?view=triage&subset=noFolder",
    ]) {
        assert.equal(of(search), keyword, search)
        assert.equal(of(search, describe), describe, search)
    }
})

test("The field shows the words of the search, on one line, and both kinds under All options", () => {
    const words = (search, mode) => wordsOf(seedSearchParams(search), mode)

    assert.equal(words("?q=beach", keyword), "beach")
    assert.equal(words("?describe=a+cactus%0Ain+a+pot", describe), "a cactus in a pot")
    assert.equal(words("?q=beach&describe=a+cactus", all), "a cactus, beach")
    assert.equal(words("?takenFrom=2024-06-01", all), "")
    assert.equal(words("?folderId=trips", keyword), "")
})

test("The field's words search by the mode alone, a description no longer than the server takes", () => {
    assert.deepEqual(searchFor(keyword, " beach "), { q: "beach" })
    assert.deepEqual(searchFor(describe, " beach "), { describe: "beach" })
    assert.deepEqual(searchFor(describe, ""), { describe: "" })
    assert.equal(searchFor(describe, "a".repeat(400)).describe.length, 300)
})
