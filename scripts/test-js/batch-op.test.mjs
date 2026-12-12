/**
 * Where a Batch op goes: on picked assets to its action, or for a purge to the request for its confirmation
 * dialog (`altitude/static/js/assets/batch-op.js`), as any op's after Select all, from every event that starts one
 * (`altitude/static/js/listeners/assets.js`, `albums.js`, `locations.js` and, for a sort, `triage.js`,
 * behind its button, `altitude/static/js/alpine/components/sort-out-of-triage.js`),
 * and what follows its dialog: the message (`altitude/static/js/assets/asset-actions.js`), the search
 * run again (`altitude/static/js/search-results/search.js`) and the counts. The listeners are the
 * page's, on a stand-in for its body; the stores are Alpine's own. htmx and the actions note what they
 * are asked. The dialog against a page that changes meanwhile is `batch-op-dialog.test.mjs`'s. Run by
 * `make test-js`.
 */
import { beforeEach, test } from "node:test"
import assert from "node:assert/strict"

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

globalThis.window = globalThis
globalThis.Element = class {}
globalThis.MutationObserver = class {
    observe() {}
    disconnect() {}
    takeRecords() {
        return []
    }
}
globalThis.CSS = { escape: (text) => text }
globalThis.localStorage = { getItem: () => null, setItem() {} }
globalThis.axios = {
    create: () => ({
        defaults: {},
        interceptors: { response: { use() {} } },
        put: async () => ({ data: answer }),
        delete: async () => ({ data: answer }),
    }),
}
globalThis.document = {
    body: Object.assign(new EventTarget(), { dataset: {} }),
    addEventListener() {},
    createElement: () => ({}),
    getElementById: (id) => elements[id] ?? null,
    querySelector: () => null,
    querySelectorAll: () => [],
}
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
const { NONE } =
    await import("../../altitude/static/js/search-results/todo-refresh.js")
const { createSearchParamsStore } =
    await import("../../altitude/static/js/stores/search-params.js")
const { hydrateAddToAlbumFragment } =
    await import("../../altitude/static/js/fragments/add-to-album.js")
const { hydrateAddToLocationFragment } =
    await import("../../altitude/static/js/fragments/add-to-location.js")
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
        "restoreAssets",
        "assetsLeftView",
        "sortAssets",
        "addAssetsToAlbum",
        "removeAssetsFromAlbum",
        "addAssetsToLocation",
        "removeAssetsFromLocation",
        "reportAddedToAlbum",
        "reportAddedToLocation",
        "refreshCounts",
    ),
    ...noting(
        "reloadNav",
        "reloadFolderCounts",
        "reloadAlbumCounts",
        "reloadLocationCounts",
        "reloadTriage",
    ),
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

/** Lets what waits for a search, for an action, or for nothing, go on */
const turn = () => new Promise((resolve) => setTimeout(resolve))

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

    requestPickedBatchOpDialog({ op: batchOps.purge })

    assert.deepEqual(dialogAsked(), { op: "purge", assetIds: "B,A" })
})

test("A purge asks for its dialog on picked assets, on everything after Select all, and never on the search with none picked", () => {
    show("view=trashbin&folderId=trips")
    const search = { view: "trashbin", folderId: "trips" }

    pick("A", "B")
    app.dispatch(events.batchAssetsPurged)
    assert.deepEqual(dialogAsked(), { op: "purge", assetIds: "A,B" })

    asked = []
    selection().selectAll()
    selection().toggleExclusion("C")
    app.dispatch(events.batchAssetsPurged)
    assert.deepEqual(dialogAsked(), { op: "purge", ...search, exceptIds: "C" })

    // The button is hidden then; the server refuses a request that names neither assets nor a view
    asked = []
    selection().reset()
    app.dispatch(events.batchAssetsPurged)
    assert.deepEqual(dialogAsked(), { op: "purge" })
    assert.deepEqual(done, [])
})

/**
 * The events that start a Batch op on the Selection but a purge, which is confirmed on either form of it:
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
        event: events.batchAssetsRestored,
        action: ["restoreAssets", {}],
        asks: { op: "restore" },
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

for (const { event, op, picked } of [
    {
        event: events.batchAddToAlbumRequested,
        op: "addToAlbum",
        picked: "/htmx/album/r/library/dialogs/add-to-album",
    },
    {
        event: events.batchAddToLocationRequested,
        op: "addToLocation",
        picked: "/htmx/location/r/library/dialogs/add-to-location",
    },
]) {
    test(`${event} opens the dialog of picked assets, and after Select all the one over the search with no target`, () => {
        pick("A")
        app.dispatch(event)
        assert.deepEqual(
            asked.map(({ method, url }) => [method, url]),
            [["GET", picked]],
        )

        asked = []
        selection().selectAll()
        app.dispatch(event)
        assert.deepEqual(dialogAsked(), { op, view: "repository" })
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

test("An add confirmed over a whole search reports the server's number and clears the Selection", () => {
    selection().selectAll()
    const detail = {
        albumId: "best",
        name: "Best",
        added: 1231,
        search: searchParams().countedParams(),
    }
    app.dispatch(events.assetsAddedToAlbum, detail)

    assert.deepEqual(done[0], ["reportAddedToAlbum", detail])
    assert.equal(selection().isEmpty, true)
    assert.deepEqual(
        done.slice(1).map(([name]) => name),
        ["reloadAlbumCounts"],
    )
})

/**
 * The fragment of one of the two adds' dialogs, once `hydrate` is done with it, its select on Lisbon; with
 * `assetIds`, the form of picked assets
 */
function addDialog(hydrate, assetIds) {
    const fields = {
        select: {
            value: "lisbon",
            selectedOptions: [{ dataset: { name: "Lisbon" } }],
            addEventListener() {},
        },
        "#newAlbum": { querySelector: () => null },
        'input[name="assetIds"]':
            assetIds === undefined ? null : { value: assetIds },
    }
    const fragmentEl = {
        dataset: {},
        querySelector: (selector) => fields[selector],
    }
    hydrate({ fragmentEl })
    return { fields, detail: JSON.parse(fragmentEl.dataset.appSuccessDetail) }
}

test("The detail of an add's dialog says what is added: the picked assets its form holds, or the search on show", () => {
    show("view=repository&folderId=trips")

    for (const hydrate of [
        hydrateAddToAlbumFragment,
        hydrateAddToLocationFragment,
    ]) {
        selection().reset()
        pick("A", "B")
        const { fields, detail } = addDialog(hydrate, "")
        assert.equal(fields['input[name="assetIds"]'].value, "A,B")
        assert.deepEqual(detail.assetIds, ["A", "B"])
        assert.equal("search" in detail, false)

        selection().selectAll()
        const whole = addDialog(hydrate).detail
        assert.deepEqual(whole.search, {
            view: "repository",
            folderId: "trips",
        })
        assert.equal("assetIds" in whole, false)
    }
})

test("An add of picked assets to an album unpicks those alone", () => {
    pick("A", "B")
    const { detail } = addDialog(hydrateAddToAlbumFragment, "")

    // Picked once the dialog was submitted and closed, before the answer
    pick("C")
    app.dispatch(events.assetsAddedToAlbum, { ...detail, added: 2 })
    assert.deepEqual(selection().toArray(), ["C"])
})

test("An add to a Location reads the TODO rows of the assets its dialog named again, and over a whole search every row", () => {
    pick("A", "B")
    const { detail } = addDialog(hydrateAddToLocationFragment, "")

    // Picked once the dialog was submitted and closed, before the answer
    pick("C")
    app.dispatch(events.assetsAddedToLocation, { ...detail, added: 2 })
    assert.equal(done[0][0], "reportAddedToLocation")
    assert.equal(done[0][1].added, 2)
    assert.equal(done[0][1].name, "Lisbon")
    assert.deepEqual(done.slice(1), [
        ["reloadLocationCounts", { assetIds: ["A", "B"] }],
    ])
    assert.deepEqual(selection().toArray(), ["C"])

    done = []
    selection().selectAll()
    const whole = addDialog(hydrateAddToLocationFragment).detail
    app.dispatch(events.assetsAddedToLocation, { ...whole, added: 1231 })
    assert.equal(done[0][1].added, 1231)
    // None named, where an empty list would read no row
    assert.deepEqual(done.slice(1), [
        ["reloadLocationCounts", { assetIds: undefined }],
    ])
    assert.equal(selection().isEmpty, true)
})

/**
 * What the user is told of each op its one dialog confirms: of one asset, of 1231 and of none, and for
 * one that takes assets out of the Trash what it did not do to those left there
 */
const reports = [
    {
        op: batchOps.move,
        name: "Summer",
        one: 'Asset moved to folder "Summer"',
        many: '1231 assets moved to folder "Summer"',
        none: 'No assets moved to folder "Summer"',
        left: "not moved",
    },
    // The root folder, which the dialog calls that too, has no name in the detail
    {
        op: batchOps.move,
        one: "Asset moved to the root folder",
        many: "1231 assets moved to the root folder",
        none: "No assets moved to the root folder",
        left: "not moved",
    },
    {
        op: batchOps.recycle,
        one: "Asset moved to the trash bin",
        many: "1231 assets moved to the trash bin",
        none: "No assets moved to the trash bin",
    },
    {
        op: batchOps.restore,
        one: "Asset restored",
        many: "1231 assets restored",
        none: "No assets restored",
        left: "not restored",
    },
    {
        op: batchOps.purge,
        one: "Asset permanently deleted",
        many: "1231 assets permanently deleted",
        none: "No assets permanently deleted",
    },
    {
        op: batchOps.removeFromAlbum,
        name: `Ana's "best" <i>`,
        one: `Asset removed from album "Ana's "best" <i>"`,
        many: `1231 assets removed from album "Ana's "best" <i>"`,
        none: `No assets removed from album "Ana's "best" <i>"`,
    },
    {
        op: batchOps.removeFromLocation,
        name: "Zürich 東京",
        one: 'Asset removed from location "Zürich 東京"',
        many: '1231 assets removed from location "Zürich 東京"',
        none: 'No assets removed from location "Zürich 東京"',
    },
    {
        op: batchOps.sort,
        one: "Moved 1 asset out of Triage",
        many: "Moved 1231 assets out of Triage",
        none: "No assets moved out of Triage",
    },
]

test("Every Batch op but the two adds, whose dialogs announce their own events, is reported by the one listener", () => {
    const { addToAlbum, addToLocation, ...confirmed } = batchOps
    assert.deepEqual(
        new Set(reports.map(({ op }) => op)),
        new Set(Object.values(confirmed)),
    )
    assert.ok(addToAlbum && addToLocation)
})

/** The op's dialog was submitted, and the server took `taken` assets and left `duplicates` in the Trash */
const confirm = ({ op, name }, taken, duplicates = 0) =>
    app.dispatch(events.batchOpDone, {
        op,
        ...(name ? { name } : {}),
        search: searchParams().countedParams(),
        taken,
        duplicates,
    })

for (const report of reports) {
    const { op, name, one, many, none, left } = report
    const target = name ? ` (${name})` : ""

    test(`The server's numbers of ${op}${target} are reported once in its words, and none taken is no success`, () => {
        confirm(report, 1)
        confirm(report, 1231)
        confirm(report, 0)
        assert.deepEqual(said, [
            ["success", one],
            ["success", many],
            ["warning", none],
        ])

        if (!left) {
            return
        }

        // Nothing is said to be done where every asset stayed in the Trash
        said = []
        confirm(report, 1, 1)
        confirm(report, 1231, 12)
        confirm(report, 0, 12)
        const why = "an asset with the same content exists"
        assert.deepEqual(said, [
            ["warning", `${one}; 1 ${left}: ${why}`],
            ["warning", `${many}; 12 ${left}: ${why}`],
            ["warning", `12 ${left}: ${why}`],
        ])
    })
}

test("The actions on picked assets say the same of them, without the number but where the server counts", async () => {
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
            actions.restoreAssets,
            {},
            (ids) => ({ restored: ids, duplicates: [] }),
            "Asset restored",
            "2 assets restored",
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
    await actions.restoreAssets({ assetIds: ["A", "B", "C"] })
    await actions.moveAssets({
        folderId: "Summer",
        assetIds: ["A", "B", "C"],
    })
    assert.deepEqual(said, [
        ["warning", `Asset restored; 2 not restored: ${why}`],
        ["warning", `Asset moved to folder "Summer"; 2 not moved: ${why}`],
    ])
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

/** The queries of the searches asked for since, all into the results pane */
function searched() {
    const searches = asked.map(({ method, url, target }) => {
        const [path, query] = url.split("?")
        assert.deepEqual(
            [method, path, target],
            ["get", "/htmx/search/r/library", "#content"],
        )
        return query
    })
    asked = []
    return searches
}

/** The page at the results of `query`, which is also the search last asked for */
function at(query) {
    Alpine.store(Const.state.searchParams, createSearchParamsStore())
    searchParams().merge(Object.fromEntries(new URLSearchParams(query)))
    show(query)
}

for (const op of new Set(reports.map((report) => report.op))) {
    test(`After ${op} the Selection is gone at once, its search runs again and every count reloads, reading no TODO row`, () => {
        const query = "view=triage&folderId=trips&sort=filename0"
        at(query)
        selection().selectAll()
        selection().toggleExclusion("A")

        for (const taken of [1231, 0]) {
            confirm({ op, name: "Summer" }, taken)
            assert.equal(selection().isEmpty, true)
            assert.equal(selection().excludedCount, 0)
            assert.deepEqual(done, [["refreshCounts", { assetIds: NONE }]])
            assert.deepEqual(searched(), [query])
            done = []
        }
    })
}

test("After a purge of picked assets their cells leave the grid where it is, with the server's number and no search", () => {
    at("view=trashbin&folderId=trips")
    const assetIds = ["A", "B", "C"]

    // One of them had left the Trash by the time the server read them, or all had
    for (const [taken, type, message] of [
        [3, "success", "3 assets permanently deleted"],
        [1, "success", "Asset permanently deleted"],
        [0, "warning", "No assets permanently deleted"],
    ]) {
        said = []
        done = []
        app.dispatch(events.batchOpDone, {
            op: batchOps.purge,
            assetIds,
            taken,
            duplicates: 0,
        })
        assert.deepEqual(said, [[type, message]])
        assert.deepEqual(done, [["assetsLeftView", assetIds]])
        assert.deepEqual(searched(), [])
    }
})

const recycled = () => confirm({ op: batchOps.recycle }, 12)

test("After an op the results on show are searched for again, not a later search that failed", () => {
    at("view=repository&folderId=trips&triaged=true")
    // A folder another account has deleted, say: asked for again, it would fail again and leave the old results
    searchParams().merge({ folderId: "gone" })

    recycled()
    assert.deepEqual(searched(), [
        "view=repository&folderId=trips&triaged=true",
    ])

    // What the user does next starts from what they see
    assert.equal(searchParams().folderId, "trips")
})

test("After an op a search still out runs again behind itself, since it may have been read before the op was done", () => {
    at("view=repository&folderId=trips")
    searchParams().merge({ folderId: "summer" })
    // As htmx marks the source of a request that is out, and it sends the next one of that source after it
    elements = {
        content: {
            classList: { contains: (name) => name === "htmx-request" },
        },
    }

    recycled()
    assert.deepEqual(searched(), ["view=repository&folderId=summer"])
    assert.deepEqual(done, [["refreshCounts", { assetIds: NONE }]])
    assert.equal(searchParams().folderId, "summer")
})
