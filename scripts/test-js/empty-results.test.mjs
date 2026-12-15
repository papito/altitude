/**
 * The empty state (`js/search-results/empty-results.js`): results that found nothing are searched again once a read of the folder
 * tree (`js/common/folder-tree.js`) says that there is something, and nothing else is. The modules are the page's own, with
 * Alpine's own stores. The trees are what the test answers each read with; htmx notes the searches. Run by `make test-js`.
 */
import { beforeEach, test } from "node:test"
import assert from "node:assert/strict"
import { standInForBrowser, turn } from "./stand-ins.mjs"

/** The page's elements by ID */
let elements = {}
/** The URLs of the searches */
let searched = []
/** What the server answers the next read of the tree */
let tree = null

standInForBrowser({
    page: { getElementById: (id) => elements[id] ?? null },
    http: { get: async () => ({ data: tree }) },
})
globalThis.htmx = {
    ajax(_method, url) {
        searched.push(url)
        return Promise.resolve()
    },
    find: () => null,
}

const js = "../../altitude/static/js/"
const { Alpine } = await import(`${js}lib/alpine.esm.min.js`)
const { Const } = await import(`${js}constants.js`)
const { context } = await import(`${js}context.js`)
const { refreshFolderCounts } = await import(`${js}common/folder-tree.js`)
const { createSelectedAssetsStore } = await import(
    `${js}search-results/selection.js`
)
const { createSearchParamsStore } = await import(`${js}stores/search-params.js`)

globalThis.ctx = context

const searchParams = () => Alpine.store(Const.state.searchParams)

/** The results of the search `query` asks for are on show, which found something or, with `isEmpty`, nothing */
function show(query, { isEmpty = true } = {}) {
    searchParams().seedFromLocation(`?${query}`)
    searchParams().resultsLanded(query)
    if (isEmpty) {
        elements.emptyResults = {}
    } else {
        delete elements.emptyResults
    }
}

/** The tree is read, with these counts of what each folder holds, with all below it */
async function read({ library, drive = 0, harbour = 0 }) {
    const folder = (id, numOfAssets, ...children) => ({
        id,
        name: id,
        numOfAssets,
        children,
    })
    tree = folder(
        "root",
        library,
        folder("drive", drive, folder("harbour", harbour)),
    )
    await refreshFolderCounts("library")
    await turn()
}

/** The searches since the last call */
function searches() {
    const since = searched.map((url) => new URL(url, "http://localhost").search)
    searched = []
    return since
}

beforeEach(async () => {
    Alpine.store(Const.context.repoId, "library")
    Alpine.store(Const.state.currentView, {
        isTrashBinView: () => false,
        isTriageView: () => false,
    })
    Alpine.store(Const.state.searchParams, createSearchParamsStore())
    Alpine.store(Const.state.selectedAssets, createSelectedAssetsStore())
    elements = {}
    // What was tried of an earlier test is forgotten with anything on show
    show("view=repository", { isEmpty: false })
    await read({ library: 0 })
    searched = []
})

test("An empty Library is searched again once the tree counts something in it, in the order and the groups chosen", async () => {
    show("view=repository&sort=filename0&groupBy=dateTaken")
    await read({ library: 0 })
    assert.deepEqual(searches(), [])

    await read({ library: 3, drive: 3 })
    assert.deepEqual(searches(), [
        "?view=repository&sort=filename0&groupBy=dateTaken",
    ])
})

test("An empty folder is searched again once it or one below it holds something, not for what came elsewhere", async () => {
    show("view=repository&folderId=drive")
    await read({ library: 5 })
    assert.deepEqual(searches(), [])
    await read({ library: 6, drive: 1, harbour: 1 })
    assert.deepEqual(searches(), ["?view=repository&folderId=drive"])

    // A folder that the tree does not list holds nothing that it knows of
    show("view=repository&folderId=gone")
    await read({ library: 6, drive: 1 })
    assert.deepEqual(searches(), [])
})

test("With anything on show nothing is searched, whatever comes", async () => {
    show("view=repository", { isEmpty: false })
    await read({ library: 3 })
    await read({ library: 30 })
    assert.deepEqual(searches(), [])
})

test("Empty results that the tree cannot speak for are left alone", async () => {
    for (const query of [
        "view=triage",
        "view=triage&folderId=drive",
        "view=repository&q=beach",
        "view=repository&folderId=drive&personId=ann",
        "view=repository&albumId=best",
        "view=repository&layout=map",
    ]) {
        show(query)
        await read({ library: 3, drive: 3 })
        assert.deepEqual(searches(), [], query)
    }
})

test("A search that finds nothing all the same is not run again for the same count, and is for the next", async () => {
    show("view=repository")
    await read({ library: 3 })
    assert.equal(searches().length, 1)

    show("view=repository")
    await read({ library: 3 })
    assert.equal(searches().length, 0)
    await read({ library: 4 })
    assert.equal(searches().length, 1)
})

test("While a search is out none is run, and the next tree runs it if it found nothing", async () => {
    show("view=repository")
    elements.content = {
        classList: { contains: (name) => name === "htmx-request" },
    }
    await read({ library: 3 })
    assert.deepEqual(searches(), [])

    delete elements.content
    await read({ library: 3 })
    assert.equal(searches().length, 1)
})

test("While a menu of the results is open, or the focus is on something that a search replaces, the search waits for the next tree", async () => {
    show("view=repository")
    // A control of the results' toolbar, which a search builds again, and the ⚙ View control, which it carries over
    const groupBtn = { closest: () => null }
    const viewBtn = { closest: (selector) => selector === "[hx-preserve]" }
    const groupMenu = { closest: () => null }
    let openMenus = []
    elements.content = {
        classList: { contains: () => false },
        contains: (el) => [groupBtn, viewBtn, groupMenu].includes(el),
        querySelectorAll: () => openMenus,
    }

    // The Group menu is open, with the focus on one of its choices
    openMenus = [groupMenu]
    document.activeElement = groupMenu
    await read({ library: 3 })
    assert.deepEqual(searches(), [])

    // It has closed, and the focus is back on its button
    openMenus = []
    document.activeElement = groupBtn
    await read({ library: 3 })
    assert.deepEqual(searches(), [])

    // The focus is on what the search leaves in place: the same count runs it, as it was put off and not tried
    document.activeElement = viewBtn
    await read({ library: 3 })
    assert.equal(searches().length, 1)
    document.activeElement = null
})
