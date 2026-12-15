/**
 * A search that named a folder which is no longer in the Library (`js/search-results/not-found.js`): the server answers it with a
 * 404 that names the parameter (`App-Not-Found`), and the page says why, searches on without the folder and reads the tree again.
 * Any other failure is not that. The modules are the page's own, with Alpine's own stores; htmx notes the searches, the axios
 * client the reads of the tree. Run by `make test-js`.
 */
import { beforeEach, test } from "node:test"
import assert from "node:assert/strict"
import { standInForBrowser, turn } from "./stand-ins.mjs"

/** The searches htmx was asked for, what the user was told, and how many times the tree was read */
let searches = []
let said = []
let reads = 0

standInForBrowser({
    http: {
        get: async () => {
            reads++
            return { data: { id: "root", children: [] } }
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

const GONE = "This folder is no longer in the Library"
const goneAnswer = (query) =>
    answer(query, {
        text: GONE,
        headers: { [Const.http.notFoundHeader]: "folderId" },
    })

beforeEach(() => {
    Alpine.store(Const.state.searchParams, createSearchParamsStore())
    Alpine.store(Const.state.snackbar, {
        add: (type, message) => said.push([type, message]),
    })
    searches = []
    said = []
    reads = 0
})

test("A search in a folder that is gone says so, and runs again without the folder, with its other filters, and the tree is read", async () => {
    const query = "view=repository&folderId=gone&takenFrom=2019-01-01"
    searchParams().seedFromLocation(`?${query}`)

    assert.equal(searchWithoutWhatIsGone(goneAnswer(query)), true)
    await turn()

    assert.deepEqual(said, [["warning", GONE]])
    assert.deepEqual(
        searches.map((params) => [
            params.get("folderId"),
            params.get("takenFrom"),
        ]),
        [[null, "2019-01-01"]],
    )
    assert.equal(reads, 1)
})

test("Where a newer search no longer names the folder, nothing is said or searched: that search is the one to show", async () => {
    searchParams().seedFromLocation("?view=repository&folderId=trips")

    const answered = goneAnswer("view=repository&folderId=gone")
    assert.equal(searchWithoutWhatIsGone(answered), true)
    await turn()
    assert.deepEqual([said, searches.length], [[], 0])
})

test("Any other failure of a search is not one of a folder that is gone, and is left to be reported", () => {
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
