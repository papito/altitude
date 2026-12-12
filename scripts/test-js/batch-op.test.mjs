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
/** What the server answers the picked assets' actions */
let answer = {}
/** The page's elements by ID, none unless a test puts them there */
let elements = {}

const answering = async () => ({ data: answer })

standInForBrowser({
    page: { getElementById: (id) => elements[id] ?? null },
    http: { put: answering, delete: answering },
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
        "addAssetsToLocation",
        "removeAssetsFromLocation",
    ),
    // What the Triage listeners reload once an action announces `peopleChanged`
    ...noting("reloadTriage"),
}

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
    const { values, isStale, onStale, ...request } = asked[0]
    assert.equal(isStale(), false)
    assert.equal(typeof onStale, "function")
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
        add: (type, message) => said.push([type, message]),
    })
    show("view=repository")
})

for (const op of Object.values(batchOps)) {
    test(`The dialog of ${op} is asked for with the op and the search on show, and nothing that is not set`, () => {
        show("view=triage&q=harbor+%26+dusk&sort=filename0")

        requestBatchOpDialog({ op })

        assert.deepEqual(dialogAsked(), {
            op,
            view: "triage",
            q: "harbor & dusk",
            sort: "filename0",
        })
    })
}

test("The Exclusions go along as one text, and only while there are any", () => {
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

test("A target is named apart from the search's own folder, album and Location", () => {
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

test("No parameter of the search takes the op's, the target's or the Exclusions' name, and one that did would not count", () => {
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

test("The dialog on picked assets is asked for with their IDs as one text, and nothing of the search", () => {
    show("view=trashbin&folderId=trips&triaged=true&sort=filename0")
    pick("B", "A")

    requestPickedBatchOpDialog(batchOps.purge)

    assert.deepEqual(dialogAsked(), { op: "purge", assetIds: "B,A" })
})

for (const [event, op] of [
    [events.batchAssetsPurged, "purge"],
    [events.batchAssetsRestored, "restore"],
]) {
    test(`A ${op} asks for its dialog on picked assets, on one alone too, on everything after Select all, and never on the search with none picked`, () => {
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
 * The events that start a Batch op on the Selection but a purge and a restore, confirmed on either form of it:
 * what each carries, the action it is on picked assets with what that takes beside their IDs, and after
 * Select all the op with its target
 */
const starts = [
    {
        event: events.batchAssetsMoved,
        detail: { folderId: "summer" },
        action: ["moveAssets", { folderId: "summer" }],
        asks: { op: "move", targetId: "summer" },
    },
    {
        event: events.batchAssetsRecycled,
        action: ["recycleAssets", {}],
        asks: { op: "recycle" },
    },
    {
        event: events.batchAssetsRemovedFromAlbum,
        results: { albumId: "best" },
        action: ["removeAssetsFromAlbum", { albumId: "best" }],
        asks: { op: "removeFromAlbum" },
    },
    {
        event: events.batchAssetsRemovedFromLocation,
        results: { locationId: "lisbon" },
        action: ["removeAssetsFromLocation", { locationId: "lisbon" }],
        asks: { op: "removeFromLocation" },
    },
    {
        event: events.batchAssetsAddedToAlbum,
        detail: { albumId: "new" },
        action: ["addAssetsToAlbum", { albumId: "new" }],
        asks: { op: "addToAlbum", targetId: "new" },
    },
    {
        event: events.batchAssetsAddedToLocation,
        detail: { locationId: "porto" },
        action: ["addAssetsToLocation", { locationId: "porto" }],
        asks: { op: "addToLocation", targetId: "porto" },
    },
]

for (const { event, detail, results = {}, action, asks } of starts) {
    const query = { view: "repository", ...results }

    test(`${event} acts on picked assets at once, and after Select all asks for the dialog of ${asks.op} alone`, () => {
        show(new URLSearchParams(query).toString())

        pick("A", "B")
        app.dispatch(event, detail)
        assert.deepEqual(done, [
            [action[0], { ...action[1], assetIds: ["A", "B"] }],
        ])
        assert.deepEqual(asked, [])

        done = []
        selection().selectAll()
        selection().toggleExclusion("C")
        app.dispatch(event, detail)
        assert.deepEqual(dialogAsked(), { ...query, ...asks, exceptIds: "C" })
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
        listsTriaged: true,
        saysView: true,
    },
    {
        event: events.batchAddToAlbumRequested,
        op: "addToAlbum",
        picked: "/htmx/album/r/library/dialogs/add-to-album",
        listsTriaged: false,
    },
    {
        event: events.batchAddToLocationRequested,
        op: "addToLocation",
        picked: "/htmx/location/r/library/dialogs/add-to-location",
        listsTriaged: true,
    },
]

for (const { event, op, picked, listsTriaged, saysView = false } of choices) {
    test(`${event} opens the dialog of picked assets, and after Select all the one over the search but the Exclusions, with no target`, () => {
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

    test(`${event} on picked assets asks for the triaged rows ${listsTriaged ? "in Triage and while triaged items are shown" : "nowhere"}, and ${saysView ? "says" : "does not say"} the view`, () => {
        const valuesAsked = () => {
            asked = []
            app.dispatch(event)
            return asked[0].values
        }
        const currentView = Alpine.store(Const.state.currentView)
        const triaged = listsTriaged ? { triaged: "true" } : {}
        const browse = saysView ? { view: "repository" } : {}
        pick("A")
        assert.deepEqual(valuesAsked(), browse)

        searchParams().merge({ triaged: "true" })
        assert.deepEqual(valuesAsked(), { ...browse, ...triaged })

        searchParams().merge({ triaged: "false" })
        assert.deepEqual(valuesAsked(), browse)

        currentView.view = "triage"
        currentView.isTriageView = () => true
        assert.deepEqual(valuesAsked(), {
            ...(saysView ? { view: "triage" } : {}),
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
        event: events.assetAddedToLocation,
        detail: { locationId: "lisbon" },
        action: "addAssetsToLocation",
        asks: { op: "addToLocation", targetId: "lisbon" },
    },
]) {
    test(`${event} of an asset of the Selection is the Selection's, and of any other that asset's alone, an excluded one's too`, () => {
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

test("A removal is from the album or the Location of the results on show, whatever was searched for since", () => {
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

test("Triage's button sorts picked assets at once, and asks for the sort's dialog with none picked and after Select all", async () => {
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

test("Triage's button does nothing more while a sort of picked assets is out, whatever is selected by then", async () => {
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

test("The later clicks of a double click on Triage's button and the repeats of a held key are dropped", async () => {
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

test("The actions on picked assets say what was done, with a number only where the server counts", async () => {
    elements = {
        "albumName-best": { textContent: "Best" },
        "locationName-lisbon": { textContent: "Lisbon" },
    }
    const nothing = () => {}
    const actions = createAssetActions({
        context,
        reloadNav: nothing,
        reloadFolderCounts: nothing,
        reloadAlbumCounts: nothing,
        reloadLocationCounts: nothing,
    })
    Alpine.store(Const.state.sequencesToCurate, { refresh: nothing })
    const why = "an asset with the same content exists"

    for (const [act, given, answered, one, two] of [
        [
            actions.moveAssets,
            { folderId: "Summer" },
            () => ({ restored: [], duplicates: [] }),
            'Asset moved to folder "Summer"',
            'Assets moved to folder "Summer"',
        ],
        [
            actions.recycleAssets,
            {},
            () => ({}),
            "Asset moved to the trash bin",
            "Assets moved to the trash bin",
        ],
        [
            actions.sortAssets,
            {},
            (ids) => ({ sorted: ids.length }),
            "Moved 1 asset out of Triage",
            "Moved 2 assets out of Triage",
        ],
        [
            actions.removeAssetsFromAlbum,
            { albumId: "best" },
            () => ({}),
            'Asset removed from album "Best"',
            'Assets removed from album "Best"',
        ],
        [
            actions.removeAssetsFromLocation,
            { locationId: "lisbon" },
            () => ({}),
            'Asset removed from location "Lisbon"',
            'Assets removed from location "Lisbon"',
        ],
    ]) {
        said = []
        for (const assetIds of [["A"], ["A", "B"]]) {
            answer = answered(assetIds)
            await act({ ...given, assetIds })
        }
        assert.deepEqual(said, [
            ["success", one],
            ["success", two],
        ])
    }

    // The root folder, whose row in the tree reads "/", is named as its dialog names it
    said = []
    const root = {
        dataset: { folderId: "root", isRoot: "true" },
        getAttribute: () => null,
    }
    elements["folder-root"] = root
    answer = { restored: [], duplicates: [] }
    await actions.moveAssets({ folderId: "root", assetIds: ["A", "B"] })
    assert.deepEqual(said, [["success", "Assets moved to the root folder"]])

    said = []
    answer = { restored: ["A"], duplicates: ["B", "C"] }
    await actions.moveAssets({
        folderId: "Summer",
        assetIds: ["A", "B", "C"],
    })
    assert.deepEqual(said, [
        ["warning", `Asset moved to folder "Summer"; 2 not moved: ${why}`],
    ])
})

test("What follows a move says the number its dialog's answer gives, a warning where nothing moved, and no number after a drop", () => {
    const { assetsMoved } = createAssetActions({
        context,
        ...noting(
            "reloadNav",
            "reloadFolderCounts",
            "reloadAlbumCounts",
            "reloadLocationCounts",
        ),
    })
    Alpine.store(Const.state.sequencesToCurate, { refresh() {} })
    const moved = {
        assetIds: ["A", "B", "C"],
        folderPath: ["root", "summer"],
        name: "Summer",
        duplicates: 0,
    }

    for (const taken of [3, 1, 0, undefined]) {
        assetsMoved({ ...moved, taken })
    }
    // The server names no root folder
    const { name, ...toRoot } = moved
    assetsMoved({ ...toRoot, folderPath: ["root"], taken: 2 })
    assert.deepEqual(said, [
        ["success", `3 assets moved to folder "${name}"`],
        ["success", `Asset moved to folder "${name}"`],
        ["warning", `No assets moved to folder "${name}"`],
        ["success", `Assets moved to folder "${name}"`],
        ["success", "2 assets moved to the root folder"],
    ])

    // Every count reloads after each, naming all that were picked, as any of them may have changed
    assert.deepEqual(
        done.filter(([action]) => action === "reloadNav"),
        Array(5).fill(["reloadNav", { assetIds: moved.assetIds }]),
    )
    for (const action of ["FolderCounts", "AlbumCounts", "LocationCounts"]) {
        const reloads = done.filter(([name]) => name === `reload${action}`)
        assert.equal(reloads.length, 5)
    }
})

test("An add that added nothing says why: the album holds the assets already, or the dialog has just created it, empty", () => {
    const nothing = () => {}
    const { reportAddedToAlbum } = createAssetActions({
        context,
        reloadNav: nothing,
        reloadFolderCounts: nothing,
        reloadAlbumCounts: nothing,
        reloadLocationCounts: nothing,
    })

    for (const [added, created] of [
        [0, false],
        [0, true],
        [1, true],
        [12, false],
    ]) {
        reportAddedToAlbum({ albumId: "new", name: "New", added, created })
    }
    assert.deepEqual(said, [
        ["warning", 'Already in album "New"'],
        ["warning", 'No assets added to album "New"'],
        ["success", 'Asset added to album "New"'],
        ["success", '12 assets added to album "New"'],
    ])
})
