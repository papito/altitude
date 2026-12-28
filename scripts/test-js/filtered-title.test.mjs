/**
 * The chips over a filtered search's results (`js/search-results/filtered-title.js`): the × of one searches by what the
 * other chips name. The modules are the page's own, with Alpine's own stores; htmx notes the searches. Run by
 * `make test-js`.
 */
import { beforeEach, test } from "node:test"
import assert from "node:assert/strict"
import { standInForBrowser } from "./stand-ins.mjs"

/** The searches htmx was asked for */
let searches = []

const quickSearchForm = { elements: { q: { value: "" } } }

standInForBrowser({
    page: {
        getElementById: (id) => (id === "searchForm" ? quickSearchForm : null),
    },
})
globalThis.htmx = {
    ajax(_method, url) {
        searches.push(
            Object.fromEntries(new URL(url, "http://page").searchParams),
        )
        return Promise.resolve()
    },
}

const js = "../../altitude/static/js/"
const { Alpine } = await import(`${js}lib/alpine.esm.min.js`)
const { Const } = await import(`${js}constants.js`)
const { context } = await import(`${js}context.js`)
const { createSearchParamsStore } = await import(`${js}stores/search-params.js`)
const { bindFilteredTitle } = await import(
    `${js}search-results/filtered-title.js`
)

globalThis.ctx = context
Alpine.store(Const.context.repoId, "library")

beforeEach(() => {
    searches = []
})

/** Shows the results of `query` under `chips`, each the parameter and the value it names, and clicks the × of `removed` */
function remove(removed, { query, chips }) {
    const searchParams = createSearchParamsStore()
    searchParams.seedFromLocation(`?${query}`)
    Alpine.store(Const.state.searchParams, searchParams)
    Alpine.store(Const.state.currentView, { view: searchParams.view })

    let shown = chips.map(([param, value]) => {
        const key = `appFilter${param[0].toUpperCase()}${param.slice(1)}`
        const removeEl = new EventTarget()
        const chipEl = {
            value,
            dataset: { appFilter: "", [key]: value },
            querySelector: () => removeEl,
            remove: () => {
                shown = shown.filter((other) => other !== chipEl)
            },
        }
        return chipEl
    })
    bindFilteredTitle({
        fragmentEl: {
            querySelectorAll: () => shown,
            querySelector: () => null,
        },
    })

    shown
        .find((chipEl) => chipEl.value === removed)
        .querySelector()
        .dispatchEvent(new Event("click"))
}

const ALBUM = ["albumId", "best"]
const SUBSET = ["subset", "noLocation"]
const RED = ["fieldValues", "colour:red"]
const BLUE = ["fieldValues", "colour:blue"]
const PRINTED = ["fieldValues", "printed:true"]

test("Removing a chip keeps the album or the Triage subset and the other Field values", () => {
    const inAlbum = {
        query: "albumId=best&fieldValues=colour:red,colour:blue,printed:true&layout=map",
        chips: [ALBUM, RED, BLUE, PRINTED],
    }
    const inSubset = {
        query: "view=triage&subset=noLocation&fieldValues=colour:red",
        chips: [SUBSET, RED],
    }
    const cases = [
        [
            "colour:red",
            inAlbum,
            {
                view: "repository",
                albumId: "best",
                fieldValues: "colour:blue,printed:true",
                layout: "map",
            },
        ],
        [
            "best",
            inAlbum,
            {
                view: "repository",
                fieldValues: "colour:red,colour:blue,printed:true",
                layout: "map",
            },
        ],
        [
            "colour:red",
            {
                query: "albumId=best&fieldValues=colour:red",
                chips: [ALBUM, RED],
            },
            { view: "repository", albumId: "best" },
        ],
        ["colour:red", inSubset, { view: "triage", subset: "noLocation" }],
        ["noLocation", inSubset, { view: "triage", fieldValues: "colour:red" }],
    ]

    for (const [removed, results, expected] of cases) {
        remove(removed, results)
        assert.deepEqual(
            searches.pop(),
            expected,
            `${removed} of ${results.query}`,
        )
    }
})

test("Removing a chip drops a filter that has no chip, such as a deleted album or Field value", () => {
    remove("colour:blue", {
        query: "albumId=deleted&fieldValues=colour:deleted,colour:blue,printed:true",
        chips: [BLUE, PRINTED],
    })

    assert.deepEqual(searches, [
        { view: "repository", fieldValues: "printed:true" },
    ])
})
