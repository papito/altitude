/**
 * What the page updates after a change to assets (`altitude/static/js/assets/after-change.js`): the cells that leave the
 * grid, the Selection, the search run again, the rows read again and the counts asked for, by what the change says of
 * itself. The stores are Alpine's own and the search is the page's (`altitude/static/js/search-results/search.js`), on
 * stand-ins for the results pane and for htmx, which notes each search. The grid's removal and the reloads note what
 * they are asked. Run by `make test-js`.
 */
import { beforeEach, test } from "node:test"
import assert from "node:assert/strict"
import {
    EVERY_COUNT,
    notingReloads,
    StandInElement,
    standInForBrowser,
} from "./stand-ins.mjs"

/** The searches sent, each by its query */
let searches = []
/** The reloads asked for, each as its name and, for a kind of row, the assets */
let done = []
/** The assets whose cells the grid was told to remove, a list each time */
let removed = []

/** The results pane, which htmx marks while a search for it is out */
const contentEl = new StandInElement()

standInForBrowser({
    page: { getElementById: (id) => (id === "content" ? contentEl : null) },
})
globalThis.htmx = {
    ajax(_method, url) {
        searches.push(url.split("?")[1])
        return Promise.resolve()
    },
}
globalThis.ctx = { getRepoId: () => "library" }

const js = "../../altitude/static/js/"
const { Alpine } = await import(`${js}lib/alpine.esm.min.js`)
const { Const } = await import(`${js}constants.js`)
const { ALBUMS, LOCATIONS, createAfterChange } = await import(
    `${js}assets/after-change.js`
)
const { ALL } = await import(`${js}search-results/row-refresh.js`)
const { createSelectedAssetsStore } = await import(
    `${js}search-results/selection.js`
)
const { createSearchParamsStore } = await import(`${js}stores/search-params.js`)

Alpine.store(Const.state.resultsTotal, { count: 1234, isCapped: false })
Alpine.store(Const.state.searchParams, createSearchParamsStore())
Alpine.store(Const.state.selectedAssets, createSelectedAssetsStore())

const { afterChange, afterResultsReplaced } = createAfterChange({
    removeFromGrid: (assetIds) => removed.push(assetIds),
    reloads: notingReloads((...asked) => done.push(asked)),
})

const selection = () => Alpine.store(Const.state.selectedAssets)
const searchParams = () => Alpine.store(Const.state.searchParams)

/** The search whose results are displayed, and another one */
const SHOWN = { view: "repository", folderId: "trips" }
const OTHER = { view: "repository", folderId: "winter" }
const queryOf = (search) => new URLSearchParams(search).toString()

/** The assets that a change names */
const AB = ["A", "B"]

const picked = (...ids) => ({ picked: ids, isAll: false })
const selected = () => ({
    picked: selection().toArray(),
    isAll: selection().isAll,
})

/** What is selected when `afterChange` is told of a change: nothing, A and B with C picked since, or everything */
const SELECTIONS = {
    nothing: () => {},
    picks: () => ["A", "B", "C"].forEach((id) => selection().select(id)),
    all: () => selection().selectAll(),
}
const ALWAYS = Object.keys(SELECTIONS)

/** What a change leaves of each: all of it, all but A and B, or all but the all state */
const KEPT = {
    nothing: picked(),
    picks: picked("A", "B", "C"),
    all: { picked: [], isAll: true },
}
const UNPICKED = { ...KEPT, picks: picked("C") }
const ENDED = { ...KEPT, all: picked() }

const LOCATION_COUNTS = ["locations", "triage"]
const EVERY_LOCATION_ROW = [
    ["todoRows", ALL],
    ["locationRows", ALL],
]
const EVERY_ROW = [...EVERY_LOCATION_ROW, ["dateRows", ALL]]

/**
 * Each change with what follows it: what it `leaves` of the Selection, the `rows` read again, the `counts` asked for,
 * and which cells of A and B it `removes`. `searches` names the Selections under which the displayed search runs
 * again: the Selection is then cleared, and no row is read. `isOut` says that a search is out when `afterChange` is told
 * of the change.
 */
const CHANGES = [
    {
        says: "assetIds",
        change: { assetIds: AB },
        leaves: UNPICKED,
        rows: [["todoRows", AB]],
    },
    {
        says: "assetIds, left",
        change: { assetIds: AB, left: true },
        leaves: UNPICKED,
        rows: [["todoRows", AB]],
        removes: AB,
    },
    {
        says: "assetIds, left, keptIds",
        change: { assetIds: AB, left: true, keptIds: ["A"] },
        leaves: UNPICKED,
        rows: [["todoRows", AB]],
        removes: ["B"],
    },
    {
        says: "assetIds, left, stayed",
        change: { assetIds: AB, left: true, stayed: 1 },
        leaves: UNPICKED,
        rows: EVERY_ROW,
        searches: ["nothing"],
    },
    {
        says: "assetIds, regrouped",
        change: { assetIds: AB, regrouped: true },
        leaves: UNPICKED,
        rows: EVERY_ROW,
        searches: ["nothing"],
    },
    {
        says: "assetIds, left, stayed, with a search out",
        change: { assetIds: AB, left: true, stayed: 1 },
        isOut: true,
        searches: ALWAYS,
    },
    {
        says: "search",
        change: { search: SHOWN },
        leaves: ENDED,
        rows: EVERY_ROW,
    },
    {
        says: "search, with different results displayed",
        change: { search: OTHER },
        rows: EVERY_ROW,
    },
    {
        says: "search, left",
        change: { search: SHOWN, left: true },
        searches: ALWAYS,
    },
    {
        says: "search, left, with different results displayed",
        change: { search: OTHER, left: true },
        rows: EVERY_ROW,
        searches: ["nothing"],
    },
    {
        says: "search, left, with different results displayed and a search out",
        change: { search: OTHER, left: true },
        isOut: true,
        searches: ALWAYS,
    },
    {
        says: "assetIds, search, left",
        change: { assetIds: AB, search: SHOWN, left: true },
        searches: ALWAYS,
    },
    {
        says: "assetIds, search, left, with different results displayed",
        change: { assetIds: AB, search: OTHER, left: true },
        leaves: UNPICKED,
        rows: EVERY_ROW,
        searches: ["nothing"],
    },
    { says: "nothing", change: {}, rows: EVERY_ROW },
    { says: "left", change: { left: true }, searches: ALWAYS },
    {
        says: "came",
        change: { came: true },
        rows: EVERY_ROW,
        searches: ["nothing"],
    },
    {
        says: "came, with a search out",
        change: { came: true },
        isOut: true,
        searches: ALWAYS,
    },
    {
        says: "left, came",
        change: { left: true, came: true },
        searches: ALWAYS,
    },
    {
        says: "assetIds, left, only ALBUMS",
        change: { assetIds: AB, left: true, only: ALBUMS },
        leaves: UNPICKED,
        counts: ["albums"],
        removes: AB,
    },
    {
        says: "search, only ALBUMS",
        change: { search: SHOWN, only: ALBUMS },
        leaves: ENDED,
        counts: ["albums"],
    },
    {
        says: "assetIds, only LOCATIONS",
        change: { assetIds: AB, only: LOCATIONS },
        leaves: UNPICKED,
        rows: [
            ["todoRows", AB],
            ["locationRows", AB],
        ],
        counts: LOCATION_COUNTS,
    },
    {
        says: "search, only LOCATIONS",
        change: { search: SHOWN, only: LOCATIONS },
        leaves: ENDED,
        rows: EVERY_LOCATION_ROW,
        counts: LOCATION_COUNTS,
    },
    {
        says: "only LOCATIONS",
        change: { only: LOCATIONS },
        rows: EVERY_LOCATION_ROW,
        counts: LOCATION_COUNTS,
    },
]

/** The results of `SHOWN` are displayed, with nothing selected and no later search asked for */
function show() {
    Object.assign(searchParams(), createSearchParamsStore())
    searchParams().merge(SHOWN)
    searchParams().resultsLanded(queryOf(SHOWN))
    selection().reset()
    contentEl.classList.remove("htmx-request")
    searches = []
    done = []
    removed = []
}

beforeEach(show)

for (const {
    says,
    change,
    isOut = false,
    leaves = KEPT,
    rows = [],
    counts = EVERY_COUNT,
    removes,
    searches: searching = [],
} of CHANGES) {
    test(`A change that says ${says} updates the Selection, the grid, the search, the rows and the counts`, () => {
        for (const [name, select] of Object.entries(SELECTIONS)) {
            show()
            select()
            contentEl.classList.toggle("htmx-request", isOut)
            const searchesAgain = searching.includes(name)

            const answer = afterChange(change)

            assert.deepEqual(
                selected(),
                searchesAgain ? picked() : leaves[name],
                name,
            )
            assert.deepEqual(
                searches,
                searchesAgain ? [queryOf(SHOWN)] : [],
                name,
            )
            assert.equal(answer instanceof Promise, searchesAgain, name)
            if (!searchesAgain) {
                assert.equal(answer, null, name)
            }
            assert.deepEqual(removed, removes ? [removes] : [], name)
            assert.deepEqual(
                done,
                [
                    ...counts.map((count) => [count]),
                    ...(searchesAgain ? [] : rows),
                ],
                name,
            )
        }
    })
}

test("A change to an album or to Locations counts the Field values again only where the displayed results go by it", () => {
    for (const [shown, only, isCounted] of [
        [{ albumId: "best" }, ALBUMS, true],
        [{ albumId: "best" }, LOCATIONS, false],
        [{ locationId: "home" }, LOCATIONS, true],
        [{ locationId: "home" }, ALBUMS, false],
    ]) {
        show()
        searchParams().resultsLanded(queryOf(shown))

        afterChange({ assetIds: AB, only })

        assert.equal(
            done.some(([name]) => name === "fields"),
            isCounted,
            `${only} over ${queryOf(shown)}`,
        )
    }
})

test("The search run again is the displayed one after a later search failed, and the later one while it is out", () => {
    searchParams().merge({ folderId: "gone" })
    afterChange({ left: true })
    assert.deepEqual(searches, [queryOf(SHOWN)])
    assert.equal(searchParams().folderId, "trips")

    show()
    searchParams().merge({ folderId: "summer" })
    contentEl.classList.add("htmx-request")
    afterChange({ left: true })
    assert.deepEqual(searches, [queryOf({ ...SHOWN, folderId: "summer" })])
    assert.equal(searchParams().folderId, "summer")
})

test("Replaced results clear the Selection and reload every count, with no row and no search", () => {
    for (const select of [SELECTIONS.picks, SELECTIONS.all]) {
        show()
        select()

        afterResultsReplaced()

        assert.deepEqual(selected(), picked())
        assert.deepEqual(
            done,
            EVERY_COUNT.map((count) => [count]),
        )
        assert.deepEqual(searches, [])
        assert.deepEqual(removed, [])
    }
})
