/**
 * The search parameters' rules for a description, for the map area in what the results count, for the
 * Triage subsets, and for the picked Field values (`altitude/static/js/stores/search-params.js`).
 * The store's module is loaded as the browser runs it: `constants.js` publishes itself on `window`,
 * and the store reads remembered choices from `localStorage` and the tab's own from `sessionStorage`,
 * so a stand-in for each is in place before the module is loaded. Run by `make test-js`.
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
    countSearchFilters,
    createSearchParamsStore,
    searchFiltersOf,
    seedSearchParams,
    serializeSearchParams,
} = await import("../../altitude/static/js/stores/search-params.js")

beforeEach(() => {
    remembered.clear()
    tab.clear()
})

/** The parameters a query string holds, by name */
const sent = (query) => Object.fromEntries(new URLSearchParams(query))

test("a link that names something of a Feature that is off opens without it, and with the rest", () => {
    const { triage, folders, albums, locations, people } = Const.features
    const NAMED = [
        [triage, "subset=noFolder"],
        [folders, "folderId=trips"],
        [folders, "subset=noFolder"],
        [albums, "albumId=best"],
        [locations, "locationId=lisbon"],
        [locations, "subset=noLocation"],
        [people, "personId=ann"],
        [people, "subset=unknownPeople"],
    ]

    for (const [off, named] of NAMED) {
        const seeded = (hasFeature) =>
            serializeSearchParams(
                seedSearchParams(`?${named}&sort=filename0`, { hasFeature }),
            )

        assert.equal(
            seeded(() => true),
            `view=repository&${named}&sort=filename0`,
        )
        assert.equal(
            seeded((feature) => feature !== off),
            "view=repository&sort=filename0",
            named,
        )
    }

    assert.equal(
        seedSearchParams("?view=triage", {
            hasFeature: (feature) => feature !== triage,
        }).view,
        Const.views.repository,
    )
})

test("Reloading keeps the description and its filters", () => {
    const url =
        "view=repository&folderId=trips&personId=ann%2Cbob&locationId=lisbon&peopleMatch=any" +
        "&takenFrom=2024-06-01&takenTo=2024-06-30&importedFrom=2025-01-08&q=beach" +
        "&describe=woman+in+a+park&triaged=true&rpp=100"

    assert.equal(serializeSearchParams(seedSearchParams(`?${url}`)), url)
})

test("A description is trimmed without changing internal line breaks", () => {
    assert.equal(
        seedSearchParams("?describe=%20%20a+cactus%0Ain+a+pot%20%0A").describe,
        "a cactus\nin a pot",
    )
})

test("Invalid descriptions are omitted", () => {
    assert.equal(seedSearchParams("?describe=").describe, null)
    assert.equal(seedSearchParams("?describe=+%0A+").describe, null)
    assert.equal(
        seedSearchParams(`?describe=${"a".repeat(301)}`).describe,
        null,
    )
    assert.equal(
        seedSearchParams(`?describe=${"a".repeat(300)}`).describe,
        "a".repeat(300),
    )
})

test("Describe sends sort and grouping while keeping the map layout in the store", () => {
    const params = seedSearchParams(
        "?describe=a+cactus&q=beach&sort=relevance&groupBy=dateTaken&groupDirection=asc&layout=map",
    )

    assert.deepEqual(sent(serializeSearchParams(params)), {
        view: "repository",
        q: "beach",
        describe: "a cactus",
        sort: "relevance",
        groupBy: "dateTaken",
        groupDirection: "asc",
    })
    assert.equal(params.sort, "relevance")
    assert.equal(params.groupBy, "dateTaken")
    assert.equal(params.groupDirection, "asc")
    assert.equal(params.layout, "map")
})

test("Removing the description restores the layout and preserves the column sort and grouping", () => {
    const described = seedSearchParams(
        "?describe=a+cactus&folderId=trips&sort=filename0&groupBy=location&layout=map",
    )
    const { describe: _, ...rest } = searchFiltersOf(described)

    assert.deepEqual(
        sent(serializeSearchParams(applySearchFilters(described, rest))),
        {
            view: "repository",
            folderId: "trips",
            layout: "map",
            sort: "filename0",
            groupBy: "location",
        },
    )
})

test("Describe searches Browse or Triage and omits album, subset and map area scopes", () => {
    assert.equal(
        seedSearchParams("?view=trashbin&describe=a+cactus").view,
        "repository",
    )
    assert.equal(
        seedSearchParams("?view=triage&describe=a+cactus").view,
        "triage",
    )

    const params = seedSearchParams(
        "?describe=a+cactus&albumId=best&subset=noLocation&bbox=1,2,3,4&folderId=trips",
    )

    assert.deepEqual(sent(serializeSearchParams(params)), {
        view: "repository",
        folderId: "trips",
        describe: "a cactus",
    })
})

test("Describe keeps the triage filter and page size", () => {
    const params = applySearchParamChanges(
        seedSearchParams("?describe=a+cactus"),
        { triaged: "true", rpp: 100 },
    )

    assert.deepEqual(sent(serializeSearchParams(params)), {
        view: "repository",
        describe: "a cactus",
        triaged: "true",
        rpp: "100",
    })
})

test("Changing the scope, view or quick search text clears the description and the other panel filters", () => {
    const described = () =>
        seedSearchParams(
            "?describe=a+cactus&q=beach&takenFrom=2024-06-01&personId=ann,bob&peopleMatch=any",
        )
    const elsewhere = [
        { folderId: "trips" },
        { personId: "ann" },
        { albumId: "best" },
        { locationId: "lisbon" },
        { subset: "noLocation" },
        { personId: "" },
        { view: "triage" },
        { q: "sunset" },
        { q: "" },
    ]

    for (const change of elsewhere) {
        const next = applySearchParamChanges(described(), change)

        assert.equal(next.describe, null, JSON.stringify(change))
        assert.equal(next.takenFrom, null, JSON.stringify(change))
        assert.equal(next.peopleMatch, null, JSON.stringify(change))
    }
})

test("Changing sort, grouping or layout keeps the description and sends the new sort and grouping", () => {
    const next = applySearchParamChanges(
        seedSearchParams("?describe=a+cactus"),
        { sort: "filename0", groupBy: "dateTaken", layout: "map" },
    )

    assert.equal(next.describe, "a cactus")
    assert.deepEqual(sent(serializeSearchParams(next)), {
        view: "repository",
        describe: "a cactus",
        sort: "filename0",
        groupBy: "dateTaken",
    })
})

test("Adding or changing a description selects Similarity sort, which is cleared with the description", () => {
    const browsing = seedSearchParams("?sort=filename0&groupBy=location")
    const described = applySearchFilters(browsing, { describe: "a cactus" })
    assert.equal(described.sort, "similarity")
    assert.equal(described.groupBy, "location")

    // A sort picked for the description stays while the filters around it change
    const byName = applySearchParamChanges(described, { sort: "filename0" })
    const narrowed = applySearchFilters(byName, {
        describe: "a cactus",
        q: "beach",
    })
    assert.equal(narrowed.sort, "filename0")

    // Another description opens most alike first again
    const changed = applySearchFilters(narrowed, {
        describe: "a man in a suit",
    })
    assert.equal(changed.sort, "similarity")

    // With the description gone the Similarity sort is no sort; a column sort stays
    assert.equal(applySearchFilters(changed, { q: "beach" }).sort, null)
    assert.equal(applySearchFilters(narrowed, { q: "beach" }).sort, "filename0")
    assert.equal(seedSearchParams("?sort=similarity").sort, null)
    assert.equal(
        seedSearchParams("?describe=a+cactus&sort=similarity").sort,
        "similarity",
    )
})

test("A description on its own replaces the search it is made from, and opens most alike first", () => {
    const from = [
        "?q=beach&sort=relevance",
        "?folderId=trips&sort=filename0",
        "?albumId=best&fieldValues=colour:red",
        "?view=trashbin",
        "?personId=ann,bob&peopleMatch=any&takenFrom=2024-06-01",
        "?describe=a+man+in+a+suit&sort=filename0",
    ]

    for (const search of from) {
        const next = applySearchParamChanges(seedSearchParams(search), {
            describe: "a cactus",
        })

        assert.equal(
            serializeSearchParams(next),
            "view=repository&describe=a+cactus&sort=similarity",
            search,
        )
    }

    // The same one again keeps the sort picked for it
    assert.equal(
        applySearchParamChanges(
            seedSearchParams("?describe=a+cactus&sort=filename0"),
            { describe: "a cactus" },
        ).sort,
        "filename0",
    )
    assert.equal(
        applySearchParamChanges(seedSearchParams("?view=triage"), {
            describe: "a cactus",
        }).view,
        "triage",
    )
    // Emptied, it leaves the whole of its view
    assert.equal(
        serializeSearchParams(
            applySearchParamChanges(
                seedSearchParams("?describe=a+cactus&folderId=trips&sort=similarity"),
                { describe: "" },
            ),
        ),
        "view=repository",
    )
})

test("The panel sets the description alongside its filters and clears it when omitted", () => {
    const browsing = seedSearchParams("?albumId=best&sort=filename0")
    const described = applySearchFilters(browsing, {
        describe: "  woman in a park ",
        q: "beach",
        folderId: "trips",
    })

    assert.deepEqual(searchFiltersOf(described), {
        q: "beach",
        folderId: "trips",
        personId: null,
        locationId: null,
        describe: "woman in a park",
        peopleMatch: null,
        fieldValues: null,
        takenFrom: null,
        takenTo: null,
        importedFrom: null,
        importedTo: null,
    })
    assert.deepEqual(sent(serializeSearchParams(described)), {
        view: "repository",
        folderId: "trips",
        q: "beach",
        describe: "woman in a park",
        sort: "similarity",
    })

    assert.equal(
        applySearchFilters(described, { folderId: "trips" }).describe,
        null,
    )
})

test("A description counts as one filter", () => {
    assert.equal(countSearchFilters(seedSearchParams("?describe=a+cactus")), 1)
    assert.equal(
        countSearchFilters(
            seedSearchParams("?describe=a+cactus&q=beach&takenFrom=2024-06-01"),
        ),
        3,
    )
    assert.equal(countSearchFilters(seedSearchParams("")), 0)
})

test("A Describe continuation keeps the description, filters, sort and cursor", () => {
    const params = seedSearchParams(
        "?describe=a+cactus&folderId=trips&sort=filename0&groupBy=dateTaken&layout=map",
    )
    // What infinite scroll sends for a grid rendered flat
    const continuation = serializeSearchParams(params, {
        layout: "grid",
        groupBy: null,
        groupDirection: null,
        after: "cursor",
        isContinuousScroll: true,
    })

    assert.deepEqual(sent(continuation), {
        view: "repository",
        folderId: "trips",
        describe: "a cactus",
        sort: "filename0",
        after: "cursor",
        isContinuousScroll: "true",
    })
})

test("The store initializes, replaces and clears the description and exposes the results layout", () => {
    const store = createSearchParamsStore()
    store.seedFromLocation("?describe=a+cactus&layout=map&sort=filename0")

    assert.equal(store.filters().describe, "a cactus")
    assert.equal(store.filterCount(), 1)
    assert.equal(
        store.toQueryString(),
        "view=repository&describe=a+cactus&sort=filename0",
    )
    assert.equal(
        store.toQueryString({ after: "cursor", isContinuousScroll: true }),
        "view=repository&describe=a+cactus&sort=filename0&after=cursor&isContinuousScroll=true",
    )
    // The map is kept for the search after it: a description's results are on the grid
    assert.equal(store.layout, "map")
    assert.equal(store.showsMap(), false)

    // Another description opens most alike first, in place of the sort in force
    store.replaceFilters({ describe: "a man in a suit", q: "beach" })
    assert.equal(
        store.toQueryString(),
        "view=repository&q=beach&describe=a+man+in+a+suit&sort=similarity",
    )

    // The Similarity sort goes with the description
    store.merge({ q: "sunset" })
    assert.equal(store.describe, null)
    assert.equal(store.filterCount(), 1)
    assert.equal(store.showsMap(), true)
    assert.equal(store.toQueryString(), "view=repository&q=sunset&layout=map")
})

/** The store once the results of the search `query` asks for are on show, as a page load leaves it */
function showing(query) {
    const store = createSearchParamsStore()
    store.seedFromLocation(`?${query}`)
    store.resultsLanded(store.toQueryString())
    return store
}

test("Whole-search actions include the map area for grid results and omit it for map results", () => {
    const store = showing(
        "view=triage&folderId=trips&bbox=1,2,3,4&layout=map&sort=filename0&groupBy=sequence",
    )

    // The map's total is the whole search's: the area narrows the crowded-pin panel alone
    assert.equal(store.showsMap(), true)
    assert.deepEqual(store.shownParams(), {
        view: "triage",
        folderId: "trips",
        layout: "map",
        sort: "filename0",
        groupBy: "sequence",
    })

    // The search itself keeps the area, for the panel and the bookmarkable URL
    assert.equal(store.bbox, "1,2,3,4")
    assert.equal(sent(store.toQueryString()).bbox, "1,2,3,4")

    // "Show only these in the grid": the area narrows the grid's results, and so what is counted
    store.merge({ layout: "grid" })
    store.resultsLanded(store.toQueryString())
    assert.deepEqual(store.shownParams(), {
        view: "triage",
        folderId: "trips",
        bbox: "1,2,3,4",
        sort: "filename0",
        groupBy: "sequence",
    })

    // With no area the two are one search
    store.merge({ bbox: null, layout: "map" })
    store.resultsLanded(store.toQueryString())
    assert.deepEqual(store.shownParams(), sent(store.toQueryString()))
})

test("A request about the visible results names their search while the store holds a newer one", () => {
    const store = showing(
        "view=repository&folderId=trips&bbox=1,2,3,4&layout=map",
    )

    // A Describe search submitted from the map: the store holds it before its results replace the map
    store.merge({ describe: "a cactus" })
    assert.equal(sent(store.toQueryString()).describe, "a cactus")

    // What the map asks for its cells: the search it plots, in its viewport at its zoom
    assert.deepEqual(
        sent(store.shownQueryString({ viewport: "5,6,7,8", zoom: 9 })),
        {
            view: "repository",
            folderId: "trips",
            layout: "map",
            viewport: "5,6,7,8",
            zoom: "9",
        },
    )
})

test("Displayed search parameters are strings, always include the view and omit unset values", () => {
    // The view is sent though it is the default; every other default is left to the server
    assert.deepEqual(showing("").shownParams(), { view: "repository" })

    // As typed, whatever it holds, and a number as a text
    const store = showing(
        "view=repository&rpp=50&triaged=true&q=" +
            encodeURIComponent('"harbor <dawn>" & -dusk + 100%'),
    )
    assert.deepEqual(store.shownParams(), {
        view: "repository",
        q: '"harbor <dawn>" & -dusk + 100%',
        triaged: "true",
        rpp: "50",
    })

    // Several people are one text, as the search request sends them
    store.replaceFilters({ personId: "alice,bob", peopleMatch: "any" })
    store.resultsLanded(store.toQueryString())
    assert.equal(store.shownParams().personId, "alice,bob")
    assert.equal(store.shownParams().peopleMatch, "any")
})

test("The displayed search stays current while a newer request is pending, fails or is never sent", () => {
    // No results yet, so none is on show
    const loading = createSearchParamsStore()
    loading.seedFromLocation("?view=triage&folderId=trips")
    assert.deepEqual(loading.shownParams(), {})

    const store = showing("view=triage&folderId=trips&sort=filename0")
    const trips = { view: "triage", folderId: "trips", sort: "filename0" }

    // A search is in flight; one that fails brings nothing, and leaves it so
    store.merge({ subset: "noLocation" })
    const second = store.toQueryString()
    assert.deepEqual(store.shownParams(), trips)

    // Its results land while the store already describes a third: what is on show is the second's
    store.merge({ personId: "ann" })
    store.resultsLanded(second)
    assert.equal(store.personId, "ann")
    assert.deepEqual(store.shownParams(), {
        view: "triage",
        subset: "noLocation",
        sort: "filename0",
    })

    // What a caller adds to the answer stays its own
    store.shownParams().op = "sort"
    assert.equal("op" in store.shownParams(), false)
})

test("A failed search restores all parameters of the displayed search and leaves unrelated searches alone", () => {
    const url =
        "view=repository&folderId=trips&personId=ann%2Cbob&peopleMatch=any&takenFrom=2024-06-01&q=beach" +
        "&triaged=true&sort=filename0&groupBy=dateTaken&groupDirection=asc&rpp=100"
    const store = showing(url)
    const before = store.snapshot()

    // Nothing was asked for since
    store.returnToShown()
    assert.deepEqual(store.snapshot(), before)

    // One that failed changed the place, the filters, the sort and the layout
    store.merge({ albumId: "best" })
    store.merge({ sort: "filename1", layout: "map" })
    store.returnToShown()
    assert.deepEqual(store.snapshot(), before)
    assert.equal(store.toQueryString(), url)

    // The map area of an open crowded-pin panel narrows the panel alone, so it is no other search
    const onMap = showing("view=repository&layout=map")
    onMap.merge({ bbox: "1,2,3,4" })
    onMap.returnToShown()
    assert.equal(onMap.bbox, "1,2,3,4")

    // Nor is the layout kept for the search after a description, which is on the grid
    const described = showing("view=repository&describe=a+cactus&layout=map")
    described.returnToShown()
    assert.equal(described.layout, "map")

    // The page's first search failed, so nothing is on show: what the page was opened on is searched again
    const opened = createSearchParamsStore()
    opened.seedFromLocation("?view=triage&folderId=trips&layout=map")
    const first = opened.snapshot()
    opened.toggleFieldValue("colour:red")
    opened.returnToShown()
    assert.deepEqual(opened.snapshot(), first)
})

test("The results on show go by a place, by its Triage subset and by any name under a text search", () => {
    const cases = [
        ["view=repository&albumId=best", "albumId", true],
        ["view=repository&albumId=best", "locationId", false],
        ["view=triage&subset=noLocation", "locationId", true],
        ["view=triage&subset=noLocation", "personId", false],
        ["view=triage&subset=unknownPeople", "personId", true],
        ["view=triage&subset=noDateTaken", "albumId", false],
        ["view=repository&q=beach", "albumId", true],
        ["view=repository&folderId=trips", "q", false],
    ]

    for (const [query, param, goesBy] of cases) {
        assert.equal(
            showing(query).showsBy(param),
            goesBy,
            `${param}: ${query}`,
        )
    }
})

test("An unfiltered Browse search covers the entire scoped folder or Library", () => {
    for (const query of [
        "view=repository",
        "view=repository&folderId=trips",
        // The order, the groups and the page size leave nothing out
        "view=repository&folderId=trips&sort=filename0&groupBy=dateTaken&groupDirection=asc&rpp=50",
        "view=repository&triaged=true",
    ]) {
        assert.equal(showing(query).showsWholeFolder(), true, query)
    }
    for (const query of [
        "view=triage",
        "view=triage&folderId=trips",
        "view=trashbin",
        "view=repository&layout=map",
        "view=repository&folderId=trips&q=beach",
        "view=repository&describe=a+cactus",
        "view=repository&personId=ann",
        "view=repository&albumId=best",
        "view=repository&locationId=lisbon",
        "view=repository&takenFrom=2024-06-01",
        "view=repository&importedTo=2024-06-01",
        "view=repository&folderId=trips&fieldValues=colour:red",
    ]) {
        assert.equal(showing(query).showsWholeFolder(), false, query)
    }

    // It is of what is on show, not of a search that is out, and the tree is read with the triage filter of the page
    const store = showing("view=repository&folderId=trips")
    store.merge({ q: "beach" })
    assert.equal(store.showsWholeFolder(), true)
    store.merge({ q: null, triaged: true })
    assert.equal(store.showsWholeFolder(), false)

    // No results yet
    assert.equal(createSearchParamsStore().showsWholeFolder(), false)
})

test("A valid Triage subset opens from Triage, survives reload and clears on return, and unknown subsets are ignored", () => {
    const triage = seedSearchParams("?view=triage")
    const subsets = ["noFolder", "noLocation", "unknownPeople", "noDateTaken"]

    for (const subset of subsets) {
        // A count of the Triage summary is a trigger naming its subset
        const opened = applySearchParamChanges(triage, { subset })
        const query = serializeSearchParams(opened)

        assert.deepEqual(sent(query), { view: "triage", subset }, subset)
        assert.equal(seedSearchParams(`?${query}`).subset, subset, subset)
        // The Results title's × is a trigger with an empty Person, which clears every place
        const back = applySearchParamChanges(opened, { personId: "" })
        assert.equal(back.subset, null, subset)
    }

    const unknown = seedSearchParams("?view=triage&subset=everything")
    assert.equal(unknown.subset, null)
})

test("Picked Field values survive a reload and count as one filter for each field", () => {
    const url =
        "view=repository&albumId=best&fieldValues=colour%3Ared%2Ccolour%3Ablue%2Cprinted%3Atrue"
    const picked = seedSearchParams(`?${url}`)

    assert.equal(serializeSearchParams(picked), url)
    assert.equal(countSearchFilters(picked), 2)
})

test("Toggling a Field value narrows the search in force, and toggling it again widens it back", () => {
    const searches = [
        "view=repository",
        "view=repository&folderId=trips&triaged=false&sort=filename0&groupBy=dateTaken",
        "view=repository&albumId=best",
        "view=repository&personId=ann",
        "view=repository&locationId=lisbon&q=beach&takenFrom=2024-06-01",
        "view=repository&bbox=1,2,3,4",
        "view=repository&describe=a+cactus&sort=similarity",
        "view=triage&subset=noFolder",
        "view=repository&fieldValues=country:france,printed:true",
    ]

    for (const query of searches) {
        const store = showing(query)
        const { fieldValues, ...rest } = store.shownParams()

        assert.equal(store.toggleFieldValue("colour:red"), true, query)
        assert.deepEqual(
            sent(store.toQueryString()),
            {
                ...rest,
                fieldValues: [fieldValues, "colour:red"]
                    .filter(Boolean)
                    .join(","),
            },
            query,
        )

        // The pick is on show once its results are
        assert.equal(store.shownFieldValues().includes("colour:red"), false)
        store.resultsLanded(store.toQueryString())
        assert.equal(store.shownFieldValues().includes("colour:red"), true)

        assert.equal(store.toggleFieldValue("colour:red"), true, query)
        assert.deepEqual(sent(store.toQueryString()), sent(query), query)
    }
})

test("A toggled Field value takes the place of the other values picked in its field", () => {
    const store = showing("view=repository&fieldValues=colour:red,printed:true")

    store.toggleFieldValue("colour:blue")
    assert.equal(store.fieldValues, "printed:true,colour:blue")

    // A link can pick several values of one field, and a pressed one of them is released alone
    const linked = () =>
        showing(
            "view=repository&fieldValues=colour:red,printed:true,colour:blue",
        )
    const replaced = linked()
    replaced.toggleFieldValue("colour:gold")
    assert.equal(replaced.fieldValues, "printed:true,colour:gold")

    const released = linked()
    released.toggleFieldValue("colour:red")
    assert.equal(released.fieldValues, "printed:true,colour:blue")
})

test("A new place, view or quick search clears the picked Field values, and a sort, a grouping or a layout keeps them", () => {
    const picked = seedSearchParams("?folderId=trips&fieldValues=colour:red")
    const elsewhere = [
        { folderId: "home" },
        { albumId: "best" },
        { personId: "ann" },
        { locationId: "lisbon" },
        { subset: "noLocation" },
        { personId: "" },
        { view: "triage" },
        { q: "sunset" },
    ]

    for (const change of elsewhere) {
        assert.equal(
            applySearchParamChanges(picked, change).fieldValues,
            null,
            JSON.stringify(change),
        )
    }
    assert.equal(
        applySearchParamChanges(picked, {
            sort: "filename0",
            groupBy: "dateTaken",
            layout: "map",
        }).fieldValues,
        "colour:red",
    )
})

test("A filter added in the panel keeps the picked Field values, while a value missing from the panel is dropped", () => {
    const store = showing("view=repository&fieldValues=colour:red")

    store.replaceFilters({ ...store.filters(), takenFrom: "2024-06-01" })
    assert.deepEqual(sent(store.toQueryString()), {
        view: "repository",
        fieldValues: "colour:red",
        takenFrom: "2024-06-01",
    })

    store.replaceFilters({ takenFrom: "2024-06-01" })
    assert.equal(store.fieldValues, null)

    // The panel has no field for an album, so its search leaves the album
    const inAlbum = showing(
        "view=repository&albumId=best&fieldValues=colour:red",
    )
    inAlbum.replaceFilters({ ...inAlbum.filters(), folderId: "trips" })
    assert.deepEqual(sent(inAlbum.toQueryString()), {
        view: "repository",
        folderId: "trips",
        fieldValues: "colour:red",
    })
})

test("Picked Field values never make a search that the server refuses", () => {
    const seeded = (query) =>
        sent(serializeSearchParams(seedSearchParams(`?${query}`)))
    const picks = (count) =>
        Array.from({ length: count }, (_, i) => `colour:${i}`).join(",")

    // Several other filters still drop the album, and the Trash takes no picks
    assert.deepEqual(
        seeded("albumId=best&q=beach&folderId=trips&fieldValues=colour:red"),
        {
            view: "repository",
            folderId: "trips",
            fieldValues: "colour:red",
            q: "beach",
        },
    )
    assert.deepEqual(seeded("view=trashbin&fieldValues=colour:red"), {
        view: "repository",
        fieldValues: "colour:red",
    })

    // Malformed and repeated picks go, and so do those over the limit
    assert.equal(
        seeded("fieldValues=red,colour:,:red,a:b:c,colour:red,colour:red")
            .fieldValues,
        "colour:red",
    )
    assert.equal(seedSearchParams("?fieldValues=red").fieldValues, null)
    assert.equal(seeded(`fieldValues=${picks(51)}`).fieldValues, picks(50))

    // At the limit a pick can only be taken away, or give its place to another value of its field
    const full = showing(`view=repository&fieldValues=${picks(50)}`)
    assert.equal(full.toggleFieldValue("country:france"), false)
    assert.equal(full.fieldValues, picks(50))
    assert.equal(full.toggleFieldValue("colour:red"), true)
    assert.equal(full.fieldValues, "colour:red")

    const fullOfFields = showing(
        `view=repository&fieldValues=${picks(49)},country:france`,
    )
    assert.equal(fullOfFields.toggleFieldValue("country:france"), true)
    assert.equal(fullOfFields.fieldValues, picks(49))
})
