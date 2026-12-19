/**
 * What the page does once an External folder was changed (`js/listeners/external-folders.js`): it says what was done, reads the tree
 * again, and where assets left the Library or came back to it searches again, without a folder that went with them. And how the tree's reads keep
 * following it (`js/common/folder-tree.js`), also where one fails. The listener is the page's, on a
 * stand-in for its body; the stores are Alpine's own, and htmx notes what it is asked. Run by `make test-js`.
 */
import { afterEach, beforeEach, test } from "node:test"
import assert from "node:assert/strict"
import { StandInElement, standInForBrowser, turn } from "./stand-ins.mjs"

/** The searches htmx was asked for, what the app was told to do, and how many times the tree was read */
let searches = []
let done = []
let reads = 0
/** The folders the server lists, those of External folders among them */
let folders = []
/**
 * The reads that wait for the test to let them go on, in the order asked, where it `holds` them, whether the session has ended, and
 * whether the server fails the reads asked from now on
 */
let held = []
let holds = false
let isLoggedOut = false
let fails = false
/** Where the window was sent */
let sentTo = []
/** What the page does of a failed request (`js/http/client.js`) */
let onFailure

standInForBrowser({
    page: { createElement: () => new StandInElement() },
    http: {
        interceptors: {
            response: { use: (_onAnswer, fails) => (onFailure = fails) },
        },
        get: async (_url, config) => {
            reads++
            // As the folders are when it is asked, like the server's one statement
            const children = folders
            const isFailed = fails
            if (holds) await new Promise((resolve) => held.push(resolve))
            if (isFailed) {
                return onFailure(
                    Object.assign(new Error("500"), {
                        config,
                        response: { status: 500 },
                    }),
                )
            }
            if (isLoggedOut) {
                return onFailure(
                    Object.assign(new Error("401"), {
                        config,
                        response: { status: 401 },
                    }),
                )
            }
            return { data: { id: "root", children } }
        },
    },
})
globalThis.location = {
    pathname: "/r/library",
    search: "?view=triage",
    assign: (url) => sentTo.push(url),
}
document.body.hasAttribute = () => false
globalThis.htmx = {
    process() {},
    ajax(method, url) {
        searches.push(new URL(url, "http://page").searchParams)
        return Promise.resolve()
    },
}

const js = "../../altitude/static/js/"
const { Alpine } = await import(`${js}lib/alpine.esm.min.js`)
const { Const } = await import(`${js}constants.js`)
const { context } = await import(`${js}context.js`)
const { refreshFolderCounts, reloadFolderTree } = await import(
    `${js}common/folder-tree.js`
)
const { createSelectedAssetsStore } = await import(
    `${js}search-results/selection.js`
)
const { createSearchParamsStore } = await import(`${js}stores/search-params.js`)
const { NONE } = await import(`${js}search-results/todo-refresh.js`)
const { registerExternalFolderListeners } = await import(
    `${js}listeners/external-folders.js`
)

globalThis.ctx = context
Alpine.store(Const.context.repoId, "library")
Alpine.store(Const.state.searchParams, createSearchParamsStore())
Alpine.store(Const.state.selectedAssets, createSelectedAssetsStore())
registerExternalFolderListeners({
    context,
    assetActions: { refreshCounts: (asked) => done.push(asked) },
})

const external = (id, ...children) => ({
    id,
    externalFolderId: "external",
    children,
})
const own = { id: "trips", children: [] }

/** The page shows the results of a search in the folder, from a date on, with the folders listed */
async function view(folderId, ...listed) {
    folders = listed
    await refreshFolderCounts("library")
    const searchParams = Alpine.store(Const.state.searchParams)
    searchParams.replaceFilters({ folderId, takenFrom: "2019-01-01" })
    searchParams.resultsLanded(searchParams.toQueryString())
    reads = 0
}

async function change(detail) {
    document.body.dispatchEvent(
        new CustomEvent(Const.events.externalFoldersChanged, { detail }),
    )
    await turn()
}

/** The tree is read with the folders tab on show, from when on it is followed */
async function readInExplorer() {
    document.getElementById = (id) =>
        id === "rootFolderList" ? new StandInElement() : null
    await refreshFolderCounts("library")
    document.getElementById = () => null
}

/** The read that has waited longest goes on */
async function goOn() {
    held.shift()()
    await turn()
}

beforeEach(() => {
    searches = []
    done = []
    reads = 0
    held = []
    holds = false
    isLoggedOut = false
    fails = false
    sentTo = []
})

// With no External folder listed nothing is waiting to read the tree again, which would keep the run going
afterEach(async () => {
    folders = []
    holds = false
    isLoggedOut = false
    fails = false
    await readInExplorer()
})

test("A change that no asset left by reads the tree again, and leaves the results alone", async () => {
    await view("archive", external("archive"))
    await change({ message: "Archive paused", assetsLeft: false })
    assert.equal(reads, 1)
    assert.deepEqual(searches, [])
    assert.deepEqual(done, [])
})

test("Where assets left, the search on show runs again in the folder it is of, with every count", async () => {
    await view("archive", external("archive"))
    await change({ message: "2 assets removed", assetsLeft: true })
    assert.deepEqual(
        searches.map((params) => [
            params.get("folderId"),
            params.get("takenFrom"),
        ]),
        [["archive", "2019-01-01"]],
    )
    assert.deepEqual(done, [{ assetIds: NONE }])
})

test("Where assets came back, the search on show runs again with every count", async () => {
    await view("trips", external("archive"), own)
    await change({ message: "Archive restored", assetsCame: true })
    assert.deepEqual(
        searches.map((params) => params.get("folderId")),
        ["trips"],
    )
    assert.deepEqual(done, [{ assetIds: NONE }])
})

test("Where assets came back while some are selected, the results stay with the Selection, and the counts are read", async () => {
    await view("trips", external("archive"), own)
    const selection = Alpine.store(Const.state.selectedAssets)
    selection.select("picked")
    await change({ message: "Archive restored", assetsCame: true })
    // New results would clear it as they land, so none are asked for
    assert.deepEqual(searches, [])
    assert.deepEqual(done, [undefined])
    assert.deepEqual(selection.toArray(), ["picked"])

    // Where assets left, or the folder on show went, it is let go
    await change({ message: "Archive deleted", assetsLeft: true })
    assert.equal(searches.length, 1)
    assert.deepEqual(selection.toArray(), [])
})

test("A viewed folder that went with the change is dropped from the search, which goes on with its other filters", async () => {
    // A folder of the External folder's that a removal left empty, then the External folder itself
    await view("2019", external("archive", external("2019")))
    folders = [external("archive")]
    await change({ assetsLeft: true })

    await view("archive", external("archive"), own)
    folders = [own]
    await change({ assetsLeft: false })

    assert.deepEqual(
        searches.map((params) => [
            params.get("folderId"),
            params.get("takenFrom"),
        ]),
        [
            [null, "2019-01-01"],
            [null, "2019-01-01"],
        ],
    )
})

test("A folder of the Library's own stays in the search, whatever the tree lists of it", async () => {
    await view("trips", external("archive"), own)
    folders = []
    await change({ assetsLeft: true })
    assert.equal(searches[0].get("folderId"), "trips")
})

test("A read that nobody asked for is not sent while the one that follows a change is out, and does not overtake it", async () => {
    await view("archive", external("archive"))
    holds = true
    folders = []
    const changed = change({ assetsLeft: true })
    await refreshFolderCounts("library", { isUnasked: true })
    assert.equal(reads, 1)

    await goOn()
    await changed
    assert.deepEqual(
        searches.map((params) => params.get("folderId")),
        [null],
    )

    const next = refreshFolderCounts("library", { isUnasked: true })
    assert.equal(reads, 2)
    await goOn()
    await next
})

test("What follows a change goes by the latest tree, also where another read was asked for before its own was answered", async () => {
    await view("archive", external("archive"))
    holds = true
    folders = []
    const changed = change({ assetsLeft: true })
    // As a drop on an album has the counts read, meanwhile
    const other = refreshFolderCounts("library")
    await changed
    assert.equal(held.length, 2)

    // Its own read is answered first, and waits for the other, which is the latest
    await goOn()
    assert.deepEqual(searches, [])
    await goOn()
    await other
    assert.deepEqual(
        searches.map((params) => params.get("folderId")),
        [null],
    )
})

test("A read that nobody asked for leaves the page where it is once the session has ended, and is the last", async (t) => {
    t.mock.timers.enable({ apis: ["setTimeout"] })
    await view("archive", {
        ...external("archive"),
        externalFolderStatus: "available",
    })
    const soon = async (ms) => {
        t.mock.timers.tick(ms)
        await new Promise(setImmediate)
    }
    // It is followed from here on, by the clock of the test
    await readInExplorer()
    reads = 0

    isLoggedOut = true
    await soon(120_000)
    assert.equal(reads, 1)
    assert.deepEqual(sentTo, [])
    await soon(600_000)
    assert.equal(reads, 1)

    // What somebody does next leads to the login, and back to where they were
    await refreshFolderCounts("library")
    assert.deepEqual(sentTo, ["/login?redirect=%2Fr%2Flibrary%3Fview%3Dtriage"])
})

test("A read that somebody asked for and that failed, after it overtook one that nobody asked for, leaves the tree followed", async (t) => {
    t.mock.timers.enable({ apis: ["setTimeout"] })
    const available = {
        ...external("archive"),
        externalFolderStatus: "available",
    }
    await view("archive", available)
    const soon = async (ms) => {
        t.mock.timers.tick(ms)
        await new Promise(setImmediate)
    }
    // As `goOn`, on the clock of the test
    const letGo = async () => {
        held.shift()()
        await new Promise(setImmediate)
    }
    const asked = {
        // A reload, as of the explorer's folders tab, and a count refresh, as after a drop
        reload: () => reloadFolderTree("library"),
        counts: () => refreshFolderCounts("library"),
    }

    for (const [name, read] of Object.entries(asked)) {
        // It is followed from here on, by the clock of the test
        folders = [available]
        await readInExplorer()
        reads = 0

        // The read that nobody asked for is out when the one that somebody asked for is sent, and fails
        holds = true
        await soon(60_000)
        fails = true
        document.getElementById = (id) =>
            id === "rootFolderList" ? new StandInElement() : null
        const failed = read()
        assert.equal(reads, 2, name)
        holds = false
        fails = false
        await letGo()
        await letGo()
        await failed
        document.getElementById = () => null

        // The one that nobody asked for was overtaken: the tree is read again all the same
        reads = 0
        await soon(60_000)
        assert.equal(reads, 1, name)
    }
})
