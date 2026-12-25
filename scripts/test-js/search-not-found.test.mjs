/**
 * A search that named a folder, an album or a Location which is no longer in the Library (`js/search-results/not-found.js`): the
 * server answers it with a 404 that names the parameter (`App-Not-Found`), and the page says why, searches on without it and reads
 * the explorer's list again. Any other failure is not that. The modules are the page's own, with Alpine's own stores; htmx notes
 * the searches, the HTTP client the reads of the lists. Run by `make test-js`.
 */
import { beforeEach, test } from "node:test"
import assert from "node:assert/strict"
import { standInForBrowser, turn } from "./stand-ins.mjs"

/** The searches htmx was asked for, what the user was told, and the lists of the explorer that were read */
let searches = []
let said = []
let reads = []

standInForBrowser({
    // The explorer has every list, though a page shows one at a time
    page: {
        getElementById: (id) =>
            ["albumList", "locationList"].includes(id) ? {} : null,
    },
    http: {
        // Never answered: what a list makes of its answer is not this suite's
        get: (url) => {
            reads.push(url)
            return new Promise(() => {})
        },
    },
})
globalThis.htmx = {
    ajax(_method, url) {
        searches.push(new URL(url, "http://page").searchParams)
        return Promise.resolve()
    },
}

const js = "../../altitude/static/js/"
const { Alpine } = await import(`${js}lib/alpine.esm.min.js`)
const { Const } = await import(`${js}constants.js`)
const { context } = await import(`${js}context.js`)
const { createSearchParamsStore } = await import(`${js}stores/search-params.js`)
const { searchWithoutWhatIsGone } = await import(
    `${js}search-results/not-found.js`
)

globalThis.ctx = context
Alpine.store(Const.context.repoId, "library")

const searchParams = () => Alpine.store(Const.state.searchParams)

/** The answer to a search for `query`, with its status, its text and its headers */
function answer(query, { status = 404, text = "", headers = {} } = {}) {
    return {
        detail: {
            ctx: {
                request: { action: `/htmx/search/r/library?${query}` },
                response: {
                    status,
                    headers: { get: (name) => headers[name] ?? null },
                },
                text,
            },
        },
    }
}

const GONE = "This is no longer in the Library"
const goneAnswer = (query, param = "folderId") =>
    answer(query, {
        text: GONE,
        headers: { [Const.http.notFoundHeader]: param },
    })

beforeEach(() => {
    Alpine.store(Const.state.searchParams, createSearchParamsStore())
    Alpine.store(Const.state.snackbar, {
        add: (type, message) => said.push([type, message]),
    })
    searches = []
    said = []
    reads = []
})

for (const [param, list] of [
    ["folderId", "/api/folder/r/library/tree"],
    ["albumId", "/api/album/r/library/list"],
    ["locationId", "/api/location/r/library/list"],
]) {
    test(`A search whose ${param} names nothing gives a notice, reads the list again and runs without it`, async () => {
        const query = `view=repository&${param}=gone&triaged=true`
        searchParams().seedFromLocation(`?${query}`)

        assert.equal(searchWithoutWhatIsGone(goneAnswer(query, param)), true)
        await turn()

        assert.deepEqual(said, [["warning", GONE]])
        assert.deepEqual(
            searches.map((params) => [
                params.get(param),
                params.get("triaged"),
            ]),
            [[null, "true"]],
        )
        assert.deepEqual(
            reads.map((url) => url.split("?")[0]),
            [list],
        )
    })
}

test("A missing-folder response is ignored when a newer search no longer uses that folder", async () => {
    searchParams().seedFromLocation("?view=repository&folderId=trips")

    const answered = goneAnswer("view=repository&folderId=gone")
    assert.equal(searchWithoutWhatIsGone(answered), true)
    await turn()
    assert.deepEqual([said, searches.length], [[], 0])
})

test("Other search failures are left for normal error reporting", () => {
    const query = "view=repository&folderId=gone"
    searchParams().seedFromLocation(`?${query}`)

    for (const other of [
        answer(query, { text: "Cannot find the album" }),
        answer(query, { status: 503, text: "The search took too long" }),
    ]) {
        assert.equal(searchWithoutWhatIsGone(other), false)
    }
    assert.deepEqual([said, searches.length], [[], 0])
})
