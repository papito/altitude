/**
 * The search parameters' rules for the advanced search panel's "Search in" row
 * (`altitude/static/js/stores/search-params.js`): a pick of Library, Triage or All is the search's
 * view and triage filter, lasts for the search it was made for, and is never remembered. The
 * module loads behind the same stand-ins as in `triage-filter.test.mjs`. Run by `make test-js`.
 */
import { beforeEach, test } from "node:test"
import assert from "node:assert/strict"
import { standInForStorage } from "./stand-ins.mjs"

globalThis.window = globalThis
/** What the browser remembers, and the tab's `sessionStorage`: cleared, it is a new tab */
const { localStorage: remembered, sessionStorage: tab } = standInForStorage()

const {
    applySearchFilters,
    applySearchParamChanges,
    createSearchParamsStore,
    seedSearchParams,
    serializeSearchParams,
} = await import("../../altitude/static/js/stores/search-params.js")

const KEY = "showTriaged"

/** The three picks of the row, as the panel's form holds them in its `view` and `triaged` inputs */
const LIBRARY = { view: "repository", triaged: "false" }
const ALL = { view: "repository", triaged: "true" }
const TRIAGE = { view: "triage", triaged: "" }

/** The search of an account that sees triaged items, a member, as a page load seeds it */
const seedMember = (search) => seedSearchParams(search, { seesTriaged: true })

/** A store seeded for an account that sees triaged items */
const memberStore = (search = "") => {
    const store = createSearchParamsStore()
    store.seedFromLocation(search, { seesTriaged: true })
    return store
}

/** The parameters a query string holds, by name */
const sent = (query) => Object.fromEntries(new URLSearchParams(query))

beforeEach(() => {
    remembered.clear()
    tab.clear()
})

test("Search in sets the view and triage filter for Library, All or Triage, with no filter for Triage", () => {
    const browsing = seedMember("")

    assert.deepEqual(
        sent(serializeSearchParams(applySearchFilters(browsing, { q: "beach", ...LIBRARY }))),
        { view: "repository", q: "beach", triaged: "false" },
    )
    assert.deepEqual(
        sent(serializeSearchParams(applySearchFilters(browsing, { q: "beach", ...ALL }))),
        { view: "repository", q: "beach", triaged: "true" },
    )
    assert.deepEqual(
        sent(serializeSearchParams(applySearchFilters(browsing, { q: "beach", ...TRIAGE }))),
        { view: "triage", q: "beach" },
    )
})

test("Choosing Library or All from Triage searches Browse and includes the triage filter in the URL", () => {
    remembered.set(KEY, "false")
    const inTriage = seedMember("?view=triage&subset=noLocation")

    const all = applySearchFilters(inTriage, { describe: "a cactus", ...ALL })

    assert.equal(
        serializeSearchParams(all),
        "view=repository&describe=a+cactus&triaged=true&sort=similarity",
    )
    // Browse opens on the URL's filter, which wins over the remembered choice
    assert.equal(seedMember(`?${serializeSearchParams(all)}`).triaged, "true")
})

test("Describe ranks Triage by similarity and keeps its grouping", () => {
    const store = memberStore("?view=triage&groupBy=sequence")

    store.replaceFilters({ describe: "a cactus", personId: "ann", ...TRIAGE })

    assert.equal(
        store.toQueryString(),
        "view=triage&personId=ann&describe=a+cactus&sort=similarity&groupBy=sequence",
    )
})

test("A Search in choice is temporary and lasts until the search is replaced", () => {
    const store = memberStore()
    assert.equal(store.triaged, "true")

    store.replaceFilters({ q: "beach", takenFrom: "2024-06-01", ...LIBRARY })
    assert.equal(store.triaged, "false")
    assert.equal(remembered.has(KEY), false)

    // What reorders or lays out the search keeps it
    store.merge({ sort: "filename0", layout: "map", groupBy: "dateTaken" })
    store.merge({ rpp: 100 })
    assert.equal(store.triaged, "false")

    for (const elsewhere of [
        { folderId: "trips" },
        { personId: "ann" },
        { albumId: "best" },
        { locationId: "lisbon" },
        { personId: "" },
        { q: "sunset" },
        { q: "" },
    ]) {
        const next = applySearchParamChanges(store.snapshot(), elsewhere)

        assert.equal(next.triaged, "true", JSON.stringify(elsewhere))
    }

    store.merge({ folderId: "trips" })
    assert.equal(store.triaged, "true")
    assert.equal(remembered.has(KEY), false)
})

test("Replacing a temporary search restores the triage filter last set by the switch", () => {
    remembered.set(KEY, "false")
    const store = memberStore()

    store.replaceFilters({ describe: "a cactus", ...ALL })
    assert.equal(store.triaged, "true")

    store.merge({ q: "beach" })
    assert.equal(store.triaged, "false")
    assert.equal(remembered.get(KEY), "false")
})

test("Changing the switch during a temporary search updates the search and saves the choice", () => {
    const store = memberStore()

    store.replaceFilters({ q: "beach", takenFrom: "2024-06-01", ...LIBRARY })
    store.merge({ triaged: "true" })
    assert.equal(store.triaged, "true")
    assert.equal(remembered.get(KEY), "true")
    assert.equal(store.q, "beach")

    store.merge({ triaged: "false" })
    assert.equal(remembered.get(KEY), "false")

    store.merge({ folderId: "trips" })
    assert.equal(store.triaged, "false")
})

test("Removing a chip keeps the view and Search in choice until the last chip is removed", () => {
    const store = memberStore()
    store.replaceFilters({ q: "beach", takenFrom: "2024-06-01", ...LIBRARY })

    // A chip's × searches by the other chips' filters, with no pick
    store.replaceFilters({ q: "beach" })
    assert.equal(store.triaged, "false")
    assert.equal(store.q, "beach")

    store.replaceFilters({})
    assert.equal(store.triaged, "true")
    assert.equal(store.toQueryString(), "view=repository&triaged=true")

    const inAlbum = memberStore("?albumId=best&fieldValues=colour:red&triaged=false")
    inAlbum.replaceFilters({ albumId: "best" })
    assert.equal(inAlbum.toQueryString(), "view=repository&albumId=best&triaged=false")
    inAlbum.replaceFilters({})
    assert.equal(inAlbum.toQueryString(), "view=repository&triaged=true")

    const inTriage = memberStore("?view=triage&describe=a+cactus&q=beach")
    inTriage.replaceFilters({ q: "beach" })
    assert.equal(inTriage.toQueryString(), "view=triage&q=beach")
    inTriage.replaceFilters({})
    assert.equal(inTriage.toQueryString(), "view=triage")
})

test("Quick search uses the current view except in Trash, where it searches Browse", () => {
    assert.equal(
        applySearchParamChanges(seedMember("?view=triage&personId=ann"), { q: "beach" }).view,
        "triage",
    )
    assert.equal(
        applySearchParamChanges(seedMember("?view=trashbin"), { q: "beach" }).view,
        "repository",
    )
    assert.equal(
        applySearchParamChanges(seedMember("?folderId=trips"), { q: "beach" }).view,
        "repository",
    )

    // Emptied, the text leaves the whole of its view
    const cleared = applySearchParamChanges(seedMember("?view=triage&q=beach"), { q: "" })
    assert.equal(serializeSearchParams(cleared), "view=triage")
})

test("Advanced search always leaves Trash, regardless of Search in", () => {
    const inTrash = seedMember("?view=trashbin")

    assert.equal(applySearchFilters(inTrash, { folderId: "trips" }).view, "repository")
    assert.equal(applySearchFilters(inTrash, { folderId: "trips", ...TRIAGE }).view, "triage")
})

test("A Guest's Advanced search uses Browse without a triage filter or Search in choice", () => {
    const guest = seedSearchParams("?q=beach")

    const searched = applySearchFilters(guest, { q: "beach", takenFrom: "2024-06-01" })
    assert.equal(searched.triaged, null)
    assert.equal(
        serializeSearchParams(searched),
        "view=repository&takenFrom=2024-06-01&q=beach",
    )

    remembered.set(KEY, "true")
    assert.equal(applySearchParamChanges(searched, { folderId: "trips" }).triaged, null)
    assert.equal(applySearchFilters(searched, {}).triaged, null)
})
