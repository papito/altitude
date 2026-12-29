/**
 * Where a Batch op goes: on picked assets to its action, or to the request for the dialog its target is chosen in, or for a
 * purge and a restore for its confirmation dialog (`altitude/static/js/assets/batch-op.js`), as any op's after Select all, from
 * every event that starts one
 * (`altitude/static/js/listeners/assets.js`, `albums.js`, `locations.js` and, for a sort, `triage.js`,
 * behind its button, `altitude/static/js/alpine/components/sort-out-of-triage.js`), and what the user is told
 * once an action on picked assets is done (`altitude/static/js/assets/asset-actions.js`). The listeners are the
 * page's, on a stand-in for its body; the stores are Alpine's own. htmx and the actions note what they
 * are asked. The dialog against a page that changes meanwhile, and what follows an op it confirmed, are
 * `batch-op-dialog.test.mjs`'s. Run by `make test-js`.
 */
import { beforeEach, test } from "node:test"
import assert from "node:assert/strict"
import { standInForBrowser, turn } from "./stand-ins.mjs"

/** The requests htmx was asked for, each as its method, URL and options */
let asked = []
/** What the app was told to do, each as its name and its one argument */
let done = []
/** What the user was told, each as its type and its text */
let said = []
/** The action of each message, and the Undos sent */
let offered = []
let undone = []
/** What the server answers the picked assets' actions */
let answer = {}
/** The page's elements by ID, none unless a test puts them there */
let elements = {}
/** The assets with a cell in the grid, each with whether it is an External one */
let grid = {}

/** The folder tree: an External folder at the top level, with a folder in it, beside one of the Library's own */
const tree = {
    id: "root",
    numOfAssets: 0,
    children: [
        {
            id: "drive",
            name: "Drive",
            externalFolderId: "external",
            externalFolderStatus: "available",
            children: [
                {
                    id: "harbour",
                    name: "Harbour",
                    externalFolderId: "external",
                    children: [],
                },
            ],
        },
        { id: "trips", name: "Trips", children: [] },
    ],
}

const answering = async () => ({ data: answer })

standInForBrowser({
    page: {
        getElementById: (id) => elements[id] ?? null,
        querySelectorAll(selector) {
            const [, assetId] = selector.match(/\[data-asset-id="(.+)"]$/) ?? []
            return assetId in grid
                ? [
                      {
                          dataset: { assetId },
                          classList: { toggle() {} },
                          closest: () => ({ dataset: { ...grid[assetId] } }),
                      },
                  ]
                : []
        },
    },
    http: {
        get: async () => ({ data: tree }),
        put: answering,
        delete: answering,
        post: async (_url, { undo }) => {
            undone.push(undo)
            return { data: { isUndone: true, back: 1, left: 0 } }
        },
    },
})
globalThis.htmx = {
    ajax(method, url, options) {
        asked.push({ method, url, ...options })
        return Promise.resolve()
    },
    find: () => null,
}

const { Alpine } =
    await import("../../altitude/static/js/lib/alpine.esm.min.js")
const { Const } = await import("../../altitude/static/js/constants.js")
const { context } = await import("../../altitude/static/js/context.js")
const { createAssetActions } =
    await import("../../altitude/static/js/assets/asset-actions.js")
const { createUndoAction } =
    await import("../../altitude/static/js/assets/undo.js")
const { requestBatchOpDialog, requestPickedBatchOpDialog } =
    await import("../../altitude/static/js/assets/batch-op.js")
const { createSelectedAssetsStore } =
    await import("../../altitude/static/js/search-results/selection.js")
const { sortOutOfTriage } =
    await import("../../altitude/static/js/alpine/components/sort-out-of-triage.js")
const { createSearchParamsStore } =
    await import("../../altitude/static/js/stores/search-params.js")
const { registerAssetListeners } =
    await import("../../altitude/static/js/listeners/assets.js")
const { registerAlbumListeners } =
    await import("../../altitude/static/js/listeners/albums.js")
const { registerLocationListeners } =
    await import("../../altitude/static/js/listeners/locations.js")
const { registerTriageListeners } =
    await import("../../altitude/static/js/listeners/triage.js")
const { refreshFolderCounts } =
    await import("../../altitude/static/js/common/folder-tree.js")

globalThis.ctx = context

/** Notes each of these calls in `done`, by name, with its argument */
const noting = (...names) =>
    Object.fromEntries(
        names.map((name) => [
            name,
            (detail) => {
                done.push([name, detail])
                return Promise.resolve()
            },
        ]),
    )

const app = {
    context,
    dispatch: (name, detail = {}) =>
        document.body.dispatchEvent(new CustomEvent(name, { detail })),
    assetActions: noting(
        "moveAssets",
        "recycleAssets",
        "sortAssets",
        "addAssetsToAlbum",
        "removeAssetsFromAlbum",
        "setAssetsLocation",
        "removeAssetsFromLocation",
        "giveFieldValue",
    ),
}

/** The page's own actions, which `app` only notes */
const actions = createAssetActions({
    context,
    afterChange() {},
    undoAction: createUndoAction({ context, afterChange() {} }),
})

registerAssetListeners(app)
registerAlbumListeners(app)
registerLocationListeners(app)
registerTriageListeners(app)

const { events, batchOps } = Const
const selection = () => Alpine.store(Const.state.selectedAssets)
const searchParams = () => Alpine.store(Const.state.searchParams)
const pick = (...ids) => ids.forEach((id) => selection().select(id))

/** The results of the search `query` asks for are on show */
const show = (query) => searchParams().resultsLanded(query)

/** The body of the one request made, which is one for a confirmation dialog, checked against the page as it lands */
function dialogAsked() {
    assert.equal(asked.length, 1)
    const { values, isStale, onStale, onOpen, ...request } = asked[0]
    assert.equal(isStale(), false)
    assert.equal(typeof onStale, "function")
    assert.equal(typeof onOpen, "function")
    assert.deepEqual(request, {
        method: "POST",
        url: "/htmx/batch/r/library/dialogs/confirm",
        source: "#batchOpRequests",
        target: "#modalContent",
        swap: "innerHTML",
    })
    return values
}

beforeEach(() => {
    asked = []
    done = []
    said = []
    answer = {}
    elements = {}
    grid = {}
    Alpine.store(Const.context.repoId, "library")
    Alpine.store(Const.state.resultsTotal, { count: 1234, isCapped: false })
    Alpine.store(Const.state.currentView, {
        view: "repository",
        isTriageView: () => false,
        isTrashBinView: () => false,
    })
    Alpine.store(Const.state.searchParams, createSearchParamsStore())
    Alpine.store(Const.state.selectedAssets, createSelectedAssetsStore())
    Alpine.store(Const.state.snackbar, {
        add(type, message, action) {
            said.push([type, message])
            offered.push(action)
        },
    })
    show("view=repository")
})

// requestBatchOpDialog passes the op through as a value, so one op stands for all; each op's own request is checked
// through its event
test("A Batch op dialog request includes the operation and the set parameters of the displayed search", () => {
    show("view=triage&q=harbor+%26+dusk&sort=filename0")

    requestBatchOpDialog({ op: batchOps.sort })

    assert.deepEqual(dialogAsked(), {
        op: batchOps.sort,
        view: "triage",
        q: "harbor & dusk",
        sort: "filename0",
    })
})

test("Exclusions are sent as a single string when present", () => {
    selection().selectAll()
    selection().toggleExclusion("B")
    selection().toggleExclusion("A")
    requestBatchOpDialog({ op: batchOps.recycle })
    assert.equal(dialogAsked().exceptIds, "B,A")

    asked = []
    selection().selectAll()
    requestBatchOpDialog({ op: batchOps.recycle })
    assert.equal("exceptIds" in dialogAsked(), false)
})

test("The target is separate from the search's folder, album and Location filters", () => {
    show("view=repository&folderId=trips&albumId=best&locationId=lisbon")

    requestBatchOpDialog({ op: batchOps.move, targetId: "summer" })

    assert.deepEqual(dialogAsked(), {
        op: "move",
        targetId: "summer",
        view: "repository",
        folderId: "trips",
        albumId: "best",
        locationId: "lisbon",
    })
})

test("Search parameters cannot override the operation, target or Exclusions", () => {
    for (const name of ["op", "targetId", "exceptIds"]) {
        assert.equal(name in createSearchParamsStore().snapshot(), false)
    }

    const stray = "view=repository&op=purge&targetId=winter&exceptIds=C"
    show(stray)
    selection().selectAll()
    selection().toggleExclusion("A")
    requestBatchOpDialog({ op: batchOps.move, targetId: "summer" })
    assert.deepEqual(dialogAsked(), {
        view: "repository",
        op: "move",
        targetId: "summer",
        exceptIds: "A",
    })

    // Nor where the op has no target and nothing is excluded
    asked = []
    selection().selectAll()
    requestBatchOpDialog({ op: batchOps.recycle })
    assert.deepEqual(dialogAsked(), { view: "repository", op: "recycle" })
})

test("A picked-assets dialog request sends the IDs as one string and omits search parameters", () => {
    show("view=trashbin&folderId=trips&triaged=true&sort=filename0")
    pick("B", "A")

    requestPickedBatchOpDialog(batchOps.purge)

    assert.deepEqual(dialogAsked(), { op: "purge", assetIds: "B,A" })
})

for (const [event, op] of [
    [events.batchAssetsPurged, "purge"],
    [events.batchAssetsRestored, "restore"],
]) {
    test(`A ${op} requests a dialog for one or more picked assets or for Select all, and skips an empty selection`, () => {
        show("view=trashbin&folderId=trips")
        const search = { view: "trashbin", folderId: "trips" }

        pick("A")
        app.dispatch(event)
        assert.deepEqual(dialogAsked(), { op, assetIds: "A" })

        asked = []
        pick("B")
        app.dispatch(event)
        assert.deepEqual(dialogAsked(), { op, assetIds: "A,B" })

        asked = []
        selection().selectAll()
        selection().toggleExclusion("C")
        app.dispatch(event)
        assert.deepEqual(dialogAsked(), { op, ...search, exceptIds: "C" })

        // The button is hidden then; the server refuses a request that names neither assets nor a view
        asked = []
        selection().reset()
        app.dispatch(event)
        assert.deepEqual(dialogAsked(), { op })
        assert.deepEqual(done, [])
    })
}

/**
 * The events of the Batch ops' buttons that act on picked assets at once: the album or the Location of the results the button
 * is offered over, the action with what it takes beside the assets' IDs, and the op, whose dialog is asked for after Select all
 */
const starts = [
    {
        event: events.batchAssetsRecycled,
        action: ["recycleAssets", {}],
        op: "recycle",
    },
    {
        event: events.batchAssetsRemovedFromAlbum,
        results: { albumId: "best" },
        action: ["removeAssetsFromAlbum", { albumId: "best" }],
        op: "removeFromAlbum",
    },
    {
        event: events.batchAssetsRemovedFromLocation,
        results: { locationId: "lisbon" },
        action: ["removeAssetsFromLocation", { locationId: "lisbon" }],
        op: "removeFromLocation",
    },
]

for (const { event, results = {}, action, op } of starts) {
    const query = { view: "repository", ...results }

    test(`${event} runs immediately on picked assets and requests only the ${op} dialog after Select all`, () => {
        show(new URLSearchParams(query).toString())

        pick("A", "B")
        app.dispatch(event)
        assert.deepEqual(done, [
            [action[0], { ...action[1], assetIds: ["A", "B"] }],
        ])
        assert.deepEqual(asked, [])

        done = []
        selection().selectAll()
        selection().toggleExclusion("C")
        app.dispatch(event)
        assert.deepEqual(dialogAsked(), { ...query, op, exceptIds: "C" })
        assert.deepEqual(done, [])
    })
}

/**
 * The events that open the dialog a target is chosen in: its route on picked assets, whether it lists triaged rows, and whether it
 * is told the view it is opened in, as one whose form can make a new folder is
 */
const choices = [
    {
        event: events.batchMoveToFolderRequested,
        op: "move",
        picked: "/htmx/folder/r/library/dialogs/move-to-folder",
        carriesView: true,
    },
    {
        event: events.batchAddToAlbumRequested,
        op: "addToAlbum",
        picked: "/htmx/album/r/library/dialogs/add-to-album",
        carriesView: false,
    },
    {
        event: events.batchSetLocationRequested,
        op: "setLocation",
        picked: "/htmx/location/r/library/dialogs/set-location",
        carriesView: true,
    },
]

for (const { event, op, picked, carriesView } of choices) {
    test(`${event} opens a dialog for picked assets or, after Select all, for search matches minus Exclusions and with no preset target`, () => {
        for (const ids of [["A"], ["A", "B"]]) {
            asked = []
            pick(...ids)
            app.dispatch(event)
            assert.deepEqual(
                asked.map(({ method, url }) => [method, url]),
                [["GET", picked]],
            )
        }

        asked = []
        selection().selectAll()
        app.dispatch(event)
        assert.deepEqual(dialogAsked(), { op, view: "repository" })

        asked = []
        selection().toggleExclusion("C")
        app.dispatch(event)
        assert.deepEqual(dialogAsked(), {
            op,
            view: "repository",
            exceptIds: "C",
        })
        assert.deepEqual(done, [])
    })

    test(`${event} on picked assets ${carriesView ? "includes the view, and triaged rows when visible" : "omits the view and triaged rows"}`, () => {
        const valuesAsked = () => {
            asked = []
            app.dispatch(event)
            return asked[0].values
        }
        const currentView = Alpine.store(Const.state.currentView)
        const triaged = carriesView ? { triaged: "true" } : {}
        const browse = carriesView ? { view: "repository" } : {}
        pick("A")
        assert.deepEqual(valuesAsked(), browse)

        searchParams().merge({ triaged: "true" })
        assert.deepEqual(valuesAsked(), { ...browse, ...triaged })

        searchParams().merge({ triaged: "false" })
        assert.deepEqual(valuesAsked(), browse)

        currentView.view = "triage"
        currentView.isTriageView = () => true
        assert.deepEqual(valuesAsked(), {
            ...(carriesView ? { view: "triage" } : {}),
            ...triaged,
        })
    })
}

for (const { event, detail, action, asks } of [
    {
        event: events.assetMoved,
        detail: { folderId: "summer" },
        action: "moveAssets",
        asks: { op: "move", targetId: "summer" },
    },
    {
        event: events.assetTrashed,
        detail: {},
        action: "recycleAssets",
        asks: { op: "recycle" },
    },
    {
        event: events.assetAddedToAlbum,
        detail: { albumId: "best" },
        action: "addAssetsToAlbum",
        asks: { op: "addToAlbum", targetId: "best" },
    },
    {
        event: events.assetSetToLocation,
        detail: { locationId: "lisbon" },
        action: "setAssetsLocation",
        asks: { op: "setLocation", targetId: "lisbon" },
    },
]) {
    test(`${event} applies to the Selection from a selected asset and only to that asset otherwise, including an excluded asset`, () => {
        const drop = (assetId) => app.dispatch(event, { ...detail, assetId })

        pick("A", "B")
        drop("A")
        drop("C")
        assert.deepEqual(done, [
            [action, { ...detail, assetIds: ["A", "B"] }],
            [action, { ...detail, assetIds: ["C"] }],
        ])
        assert.deepEqual(asked, [])

        done = []
        selection().selectAll()
        selection().toggleExclusion("C")
        drop("C")
        assert.deepEqual(done, [[action, { ...detail, assetIds: ["C"] }]])
        assert.deepEqual(asked, [])
        assert.equal(selection().isAll, true)

        done = []
        drop("A")
        assert.deepEqual(dialogAsked(), {
            view: "repository",
            ...asks,
            exceptIds: "C",
        })
        assert.deepEqual(done, [])
    })
}

const EXTERNAL = { isExternal: "true" }

/** Each way to start an op that needs no confirmation on seen assets, with what its dialog is asked for beside the IDs */
const unconfirmed = [
    { event: events.batchAssetsRecycled, asks: { op: "recycle" } },
    { event: events.assetTrashed, asks: { op: "recycle" } },
    {
        event: events.assetMoved,
        detail: { folderId: "summer" },
        asks: {
            op: "move",
            targetId: "summer",
            view: "repository",
            triaged: "true",
        },
    },
    {
        event: events.batchMoveToFolderRequested,
        asks: { op: "move", view: "repository", triaged: "true" },
    },
    {
        event: events.assetAddedToAlbum,
        detail: { albumId: "best" },
        asks: { op: "addToAlbum", targetId: "best" },
    },
    { event: events.batchAddToAlbumRequested, asks: { op: "addToAlbum" } },
    {
        event: events.assetSetToLocation,
        detail: { locationId: "porto" },
        asks: {
            op: "setLocation",
            targetId: "porto",
            view: "repository",
            triaged: "true",
        },
    },
    {
        event: events.batchSetLocationRequested,
        asks: { op: "setLocation", view: "repository", triaged: "true" },
    },
    {
        event: events.batchAssetsRemovedFromLocation,
        asks: { op: "removeFromLocation", targetId: "lisbon" },
    },
    {
        event: events.fieldValueDropped,
        detail: { field: { id: "rating" }, value: { value: "5" } },
        asks: { op: "editFields", fieldId: "rating", value: "5" },
    },
    { event: events.sortOutOfTriageRequested, asks: { op: "sort" } },
]

for (const { event, detail = {}, asks } of unconfirmed) {
    test(`${event} for ${asks.op} asks for its dialog on the listed matches of a Describe search, and not on the visible assets`, () => {
        show(
            "view=repository&describe=a+cactus&locationId=lisbon&triaged=true",
        )
        searchParams().merge({ triaged: "true" })
        const start = () => app.dispatch(event, { ...detail, assetId: "A" })

        // Even if every loaded asset is External, the unloaded ones may not be
        grid = { A: EXTERNAL, B: EXTERNAL }
        selection().replaceWithMatches([
            { id: "A", hidden: 0 },
            { id: "B", hidden: 2 },
            { id: "unloaded", hidden: 0 },
        ])
        start()
        assert.deepEqual(dialogAsked(), { ...asks, assetIds: "A,B,unloaded" })
        assert.deepEqual([done, said], [[], []])

        asked = []
        grid = { A: {}, B: {} }
        selection().replaceWith(["A", "B"])
        start()
        assert.equal(done.length + asked.length, 1)
        assert.equal(
            asked.some(({ method }) => method === "POST"),
            false,
        )
    })
}

test("Dropping an asset that is not among the listed matches affects only that asset, without asking", () => {
    selection().replaceWithMatches([{ id: "A", hidden: 0 }])

    app.dispatch(events.assetTrashed, { assetId: "C" })

    assert.deepEqual(done, [["recycleAssets", { assetIds: ["C"] }]])
    assert.deepEqual(asked, [])
})

/** What moves or recycles the Selection: the buttons, and a drop of one of its thumbnails, here X's, on a folder */
const taking = [
    [
        "move to Trash",
        "The Trash button",
        () => app.dispatch(events.batchAssetsRecycled),
    ],
    [
        "move",
        "Move to folder in the Actions menu",
        () => app.dispatch(events.batchMoveToFolderRequested),
    ],
    [
        "move",
        "A drop",
        () =>
            app.dispatch(events.assetMoved, {
                assetId: "X",
                folderId: "summer",
            }),
    ],
]

for (const [op, by, start] of taking) {
    test(`${by} on External assets alone reports that they stay in place and sends no request`, async () => {
        // The words of the op's dialog for `count` External assets it cannot take
        const stayOf = (count) => {
            const verb = op === "move to Trash" ? "moved to Trash" : "moved"
            return count === "1"
                ? `This asset cannot be ${verb} because it belongs to an External folder.`
                : `These ${count} assets cannot be ${verb} because they belong to External folders.`
        }
        const nothingToTake = (count) => {
            start()
            assert.deepEqual([asked, done], [[], []])
            assert.deepEqual(said, [["warning", stayOf(count)]])
            said = []
        }
        const somethingToTake = () => {
            start()
            assert.equal(asked.length + done.length, 1)
            assert.deepEqual(said, [])
            asked = []
            done = []
        }
        grid = { X: EXTERNAL, Y: EXTERNAL, A: {} }

        // Picked, by their cells
        pick("X")
        nothingToTake("1")
        pick("Y")
        nothingToTake("2")
        assert.deepEqual(selection().toArray(), ["X", "Y"])
        pick("A")
        somethingToTake()

        // One with no cell is not known to be one
        selection().reset()
        pick("X", "folded")
        somethingToTake()

        // After Select all, by the folder whose results are on show
        await refreshFolderCounts("library")
        for (const folderId of ["drive", "harbour"]) {
            show(`view=repository&folderId=${folderId}`)
            selection().selectAll()
            nothingToTake("1234")
            assert.equal(selection().isAll, true)
        }
        for (const search of ["", "&folderId=trips", "&folderId=root"]) {
            show(`view=repository${search}`)
            selection().selectAll()
            somethingToTake()
        }
    })
}

test("Other Batch ops treat External assets like any other assets", () => {
    grid = { X: EXTERNAL }
    pick("X")
    app.dispatch(events.batchAssetsPurged)
    assert.deepEqual(dialogAsked(), { op: "purge", assetIds: "X" })
    assert.deepEqual(said, [])
})

test("Removal uses the album or Location of the displayed results even after a newer search starts", () => {
    show("view=repository&albumId=best")
    searchParams().merge({ locationId: "porto" })
    assert.equal(searchParams().shownAlbumId(), "best")
    assert.equal(searchParams().shownLocationId(), null)
    pick("A")
    app.dispatch(events.batchAssetsRemovedFromAlbum)

    show("view=repository&locationId=lisbon")
    searchParams().merge({ albumId: "best" })
    assert.equal(searchParams().shownAlbumId(), null)
    assert.equal(searchParams().shownLocationId(), "lisbon")
    app.dispatch(events.batchAssetsRemovedFromLocation)

    assert.deepEqual(done, [
        ["removeAssetsFromAlbum", { albumId: "best", assetIds: ["A"] }],
        ["removeAssetsFromLocation", { locationId: "lisbon", assetIds: ["A"] }],
    ])

    // Results of several Locations are of none in particular
    show("view=repository&locationId=lisbon%2Cporto")
    assert.equal(searchParams().shownLocationId(), null)
})

/** A press of Triage's button: the only or the first click of it, or a key's, which counts no clicks */
function pressSort(clicks = 1) {
    const button = sortOutOfTriage()
    button.$dispatch = (name) => app.dispatch(name)
    button.request({ detail: clicks })
}

test("The Triage button sorts picked assets immediately and opens a dialog for an empty selection or Select all", async () => {
    show("view=triage&folderId=trips")
    const search = { op: "sort", view: "triage", folderId: "trips" }

    pressSort()
    assert.deepEqual(dialogAsked(), search)

    asked = []
    selection().selectAll()
    pressSort()
    assert.deepEqual(dialogAsked(), search)

    asked = []
    selection().toggleExclusion("A")
    selection().toggleExclusion("B")
    pressSort()
    assert.deepEqual(dialogAsked(), { ...search, exceptIds: "A,B" })
    assert.deepEqual(done, [])

    asked = []
    selection().reset()
    pick("A", "B")
    pressSort()
    assert.deepEqual(done, [["sortAssets", { assetIds: ["A", "B"] }]])
    assert.deepEqual(asked, [])
    await turn()
})

test("The Triage button ignores further clicks while a sort is pending even if the selection changes", async () => {
    show("view=triage")
    pick("A")
    pressSort()

    pressSort()
    selection().reset()
    pressSort()
    selection().selectAll()
    pressSort()
    assert.deepEqual(done, [["sortAssets", { assetIds: ["A"] }]])
    assert.deepEqual(asked, [])

    await turn()
    pressSort()
    assert.deepEqual(dialogAsked(), { op: "sort", view: "triage" })
})

test("The Triage button ignores subsequent double-clicks and key repeats", async () => {
    show("view=triage")
    selection().selectAll()
    pressSort(1)
    pressSort(2)
    pressSort(3)
    assert.equal(asked.length, 1)

    // A key press on the button counts no clicks
    pressSort(0)
    assert.equal(asked.length, 2)

    const cancelled = []
    for (const repeat of [false, true]) {
        sortOutOfTriage().dropRepeat({
            repeat,
            preventDefault: () => cancelled.push(repeat),
        })
    }
    assert.deepEqual(cancelled, [true])
})

test("Picked-asset actions report the outcome with the server's count", async () => {
    elements = {
        "albumName-best": { textContent: "Best" },
        "locationName-lisbon": { textContent: "Lisbon" },
    }
    const types = () => said.map(([type]) => type)

    for (const [act, given, answered, name] of [
        [
            actions.moveAssets,
            { folderId: "Summer" },
            (ids) => ({
                moved: ids.length,
                restored: [],
                duplicates: [],
                external: [],
            }),
            "Summer",
        ],
        [
            actions.recycleAssets,
            {},
            (ids) => ({ recycled: ids.length, external: [] }),
        ],
        [actions.sortAssets, {}, (ids) => ({ sorted: ids.length })],
        [
            actions.removeAssetsFromAlbum,
            { albumId: "best" },
            (ids) => ({ removed: ids.length }),
            "Best",
        ],
        [
            actions.removeAssetsFromLocation,
            { locationId: "lisbon" },
            (ids) => ({ removed: ids.length }),
            "Lisbon",
        ],
    ]) {
        said = []
        for (const assetIds of [["A"], ["A", "B"]]) {
            answer = answered(assetIds)
            await act({ ...given, assetIds })
        }
        assert.deepEqual(types(), ["success", "success"])
        for (const [, message] of said) {
            assert.equal(message.includes(`"${name}"`), Boolean(name), message)
        }
        const [, [, two]] = said
        assert.ok(two.includes("2 assets"), two)
    }

    // The root folder is named neither by its ID nor as its row in the tree reads, "/"
    said = []
    elements["folder-root"] = {
        dataset: { folderId: "root", isRoot: "true" },
        getAttribute: () => null,
    }
    answer = { moved: 2, restored: [], duplicates: [], external: [] }
    await actions.moveAssets({ folderId: "root", assetIds: ["A", "B"] })
    assert.deepEqual(types(), ["success"])
    const [[, toRoot]] = said
    assert.ok(toRoot.includes("2 assets"), toRoot)
    assert.ok(!toRoot.includes('"root"') && !toRoot.includes('"/"'), toRoot)

    // Of External assets the server takes none, which is no success, and a move and a recycle say so differently
    said = []
    for (const external of [["A", "B"], ["A"]]) {
        answer = { moved: 0, restored: [], duplicates: [], external }
        await actions.moveAssets({ folderId: "Summer", assetIds: external })
        answer = { recycled: 0, external }
        await actions.recycleAssets({ assetIds: external })
    }
    assert.deepEqual(types(), Array(4).fill("warning"))
    const [[, moveTwo], [, recycleTwo], [, moveOne], [, recycleOne]] = said
    assert.ok(moveTwo.includes("2 assets") && recycleTwo.includes("2 assets"))
    assert.notEqual(moveTwo, recycleTwo)
    assert.notEqual(moveOne, recycleOne)

    // Beside others they are what stays, and stays picked; a move that took none says only what it left
    said = []
    answer = { moved: 2, restored: [], duplicates: [], external: ["X"] }
    await actions.moveAssets({
        folderId: "Summer",
        assetIds: ["A", "B", "X"],
    })
    answer = { recycled: 1, external: ["X", "Y"] }
    await actions.recycleAssets({ assetIds: ["A", "X", "Y"] })
    answer = { moved: 1, restored: [], duplicates: ["B"], external: ["X"] }
    await actions.moveAssets({
        folderId: "Summer",
        assetIds: ["A", "B", "X"],
    })
    answer = { moved: 0, restored: [], duplicates: ["B"], external: ["X"] }
    await actions.moveAssets({ folderId: "Summer", assetIds: ["B", "X"] })
    answer = {
        moved: 1,
        restored: ["A"],
        duplicates: ["B", "C"],
        external: [],
    }
    await actions.moveAssets({
        folderId: "Summer",
        assetIds: ["A", "B", "C"],
    })
    assert.deepEqual(types(), Array(5).fill("warning"))
    const [
        [, movedBeside],
        [, recycledBeside],
        [, movedWithBoth],
        [, movedNone],
        [, movedWithDuplicates],
    ] = said
    assert.ok(
        movedBeside.includes("2 assets") && movedBeside.includes('"Summer"'),
        movedBeside,
    )
    assert.ok(recycledBeside.includes("2 assets"), recycledBeside)
    assert.ok(movedWithBoth.includes('"Summer"'), movedWithBoth)
    assert.ok(!movedNone.includes('"Summer"'), movedNone)
    assert.match(movedWithDuplicates, /\b2\b/)
})

test("The message of a change to picked assets offers the Undo from the server's answer, if any", async () => {
    const move = (assetIds) =>
        actions.moveAssets({ folderId: "Summer", assetIds })
    const recycle = (assetIds) => actions.recycleAssets({ assetIds })
    const of = (name) => (assetIds) => actions[name]({ assetIds })
    const moved = { moved: 1, restored: [], duplicates: [] }

    for (const [act, answered, type] of [
        [move, { ...moved, external: [] }, "success"],
        [move, { ...moved, external: ["X"] }, "warning"],
        [recycle, { recycled: 1, external: [] }, "success"],
        [recycle, { recycled: 1, external: ["X"] }, "warning"],
        [of("sortAssets"), { sorted: 1 }, "success"],
        [of("addAssetsToAlbum"), { added: 1 }, "success"],
        [of("removeAssetsFromAlbum"), { removed: 1 }, "success"],
        [of("setAssetsLocation"), { set: 1, replaced: 0 }, "success"],
        [of("removeAssetsFromLocation"), { removed: 1 }, "success"],
    ]) {
        for (const [undo, expected] of [
            ["change-1", ["change-1"]],
            [undefined, []],
        ]) {
            said = []
            offered = []
            undone = []
            answer = { ...answered, undo }
            await act(["A", "X"])

            assert.deepEqual(
                said.map(([told]) => told),
                [type],
            )
            await offered[0]?.run()
            assert.deepEqual(undone, expected)
        }
    }
})

test("Move reports the server's count and warns when nothing moved", () => {
    const moved = {
        assetIds: ["A", "B", "C"],
        folderPath: ["root", "summer"],
        name: "Summer",
        duplicates: 0,
        external: 0,
    }

    for (const taken of [3, 1, 0]) {
        actions.assetsMoved({ ...moved, taken })
    }
    // The server names no root folder
    const { name, ...toRoot } = moved
    actions.assetsMoved({ ...toRoot, folderPath: ["root"], taken: 2 })
    assert.deepEqual(
        said.map(([type]) => type),
        ["success", "success", "warning", "success"],
    )
    assert.match(said[0][1], /^3 assets\b/)
    assert.match(said[3][1], /^2 assets\b/)
    for (const [, message] of said.slice(0, 3)) {
        assert.ok(message.includes(`"${name}"`))
    }
})

test("An add with no additions explains whether the album already held the assets or was just created empty", () => {
    for (const [added, created] of [
        [0, false],
        [0, true],
        [1, true],
        [12, false],
    ]) {
        actions.assetsAddedToAlbum({
            albumId: "new",
            name: "New",
            assetIds: [],
            added,
            created,
        })
    }
    assert.deepEqual(
        said.map(([type]) => type),
        ["warning", "warning", "success", "success"],
    )
    const [[, alreadyHeld], [, createdEmpty], , [, twelve]] = said
    assert.notEqual(alreadyHeld, createdEmpty)
    assert.ok(twelve.includes("12 assets"), twelve)
    for (const [, message] of said) {
        assert.ok(message.includes('"New"'), message)
    }
})
