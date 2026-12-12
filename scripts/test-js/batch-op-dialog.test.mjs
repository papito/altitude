/**
 * A Batch op's dialog against the page it was asked from: no dialog confirms an op on other assets than
 * the page shows as selected, whatever changes while the server answers (`js/assets/batch-op.js`) or while
 * the dialog is open (`js/common/modal.js`), and what an answer that comes once the dialog is closed leaves
 * of the page (`js/listeners/`). The modules are the page's own, the dialogs' lifecycle among them
 * (`js/listeners/dialogs.js`), on stand-ins for the document and for the elements of the modal host; the
 * stores are Alpine's own. The stand-in for htmx holds every request until a test answers it, and tells of
 * it by htmx's own events. Run by `make test-js`.
 */
import { beforeEach, test } from "node:test"
import assert from "node:assert/strict"

/** The requests the server has not answered, oldest first, each `{ ctx, url, end }` */
let out = []
/** The dialogs that opened, as the elements `dialogFor` made */
let opened = []
/** What the app was told to do, each as its name and its argument */
let done = []
/** What the user was told, each as its type and its text */
let said = []
/** The picked assets the server no longer finds in the Trash, which it leaves out of a purge's dialog */
let leftTrash = []

globalThis.window = globalThis
globalThis.Element = class {}
globalThis.MutationObserver = class {
    observe() {}
    disconnect() {}
    takeRecords() {
        return []
    }
}
globalThis.CSS = { escape: (text) => text, supports: () => true }
globalThis.localStorage = { getItem: () => null, setItem() {} }
globalThis.getComputedStyle = () => ({ display: "grid" })
globalThis.axios = {
    create: () => ({
        defaults: {},
        interceptors: { response: { use() {} } },
    }),
}

/** A stand-in for an element: the classes, the attributes and the focus the modules touch */
function element(more = {}) {
    const classes = new Set()
    const attributes = new Map()
    return Object.assign(new EventTarget(), {
        isConnected: true,
        children: [],
        dataset: {},
        classList: {
            add: (name) => classes.add(name),
            remove: (name) => classes.delete(name),
            contains: (name) => classes.has(name),
        },
        getAttribute: (name) => attributes.get(name) ?? null,
        setAttribute: (name, value) => attributes.set(name, value),
        removeAttribute: (name) => attributes.delete(name),
        closest: () => null,
        contains: () => false,
        matches: () => false,
        getAnimations: () => [],
        querySelector: () => null,
        querySelectorAll: () => [],
        focus() {},
        ...more,
    })
}

const elements = {
    content: element(),
    modalContainer: element(),
    modalContent: element(),
    popoverDialog: element(),
    popoverContent: element(),
    batchOpRequests: element(),
}

globalThis.document = Object.assign(new EventTarget(), {
    body: Object.assign(new EventTarget(), { dataset: {} }),
    activeElement: null,
    fullscreenElement: null,
    createElement: () => element({ append() {} }),
    getElementById: (id) => elements[id] ?? null,
    querySelector: () => null,
    querySelectorAll: () => [],
})

const tellOf = (name, ctx) => {
    const event = new CustomEvent(name, { detail: { ctx }, cancelable: true })
    document.dispatchEvent(event)
    return !event.defaultPrevented
}

/** Sends a request as htmx does: it marks the source, tells of the request, and is done once `answer` ends it */
function send(ctx, url) {
    ctx.sourceElement.classList.add("htmx-request")
    return new Promise((resolve) => {
        const end = () => {
            tellOf("htmx:finally:request", ctx)
            ctx.sourceElement.classList.remove("htmx-request")
            out = out.filter((request) => request.ctx !== ctx)
            resolve()
        }
        if (tellOf("htmx:before:request", ctx)) {
            out.push({ ctx, url, end })
        } else {
            end()
        }
    })
}

globalThis.htmx = {
    ajax(method, url, { source, target, ...options }) {
        const id = (selector) => selector.slice(1)
        return send(
            {
                ...options,
                method,
                target: Object.assign(elements[id(target)], {
                    id: id(target),
                }),
                sourceElement: elements[id(source ?? target)],
                request: { action: url },
            },
            url,
        )
    },
}

/** Lets what waits for an answer, and the effects of a change, go on */
const turn = () => new Promise((resolve) => setTimeout(resolve))

const { Alpine } =
    await import("../../altitude/static/js/lib/alpine.esm.min.js")
const { Const } = await import("../../altitude/static/js/constants.js")
const { context } = await import("../../altitude/static/js/context.js")
const { createModalStore, getActiveModalHost, closeModal } =
    await import("../../altitude/static/js/common/modal.js")
const { createAssetActions } =
    await import("../../altitude/static/js/assets/asset-actions.js")
const { hydrateModalFragment } =
    await import("../../altitude/static/js/fragments/modal.js")
const { createSelectedAssetsStore } =
    await import("../../altitude/static/js/search-results/selection.js")
const { NONE } =
    await import("../../altitude/static/js/search-results/todo-refresh.js")
const { createSearchParamsStore } =
    await import("../../altitude/static/js/stores/search-params.js")
const { registerAlbumListeners } =
    await import("../../altitude/static/js/listeners/albums.js")
const { registerAssetListeners } =
    await import("../../altitude/static/js/listeners/assets.js")
const { registerDialogListeners } =
    await import("../../altitude/static/js/listeners/dialogs.js")
const { registerLocationListeners } =
    await import("../../altitude/static/js/listeners/locations.js")
const { registerTriageListeners } =
    await import("../../altitude/static/js/listeners/triage.js")

globalThis.ctx = context

const noting = (name) => (detail) => done.push([name, detail])
const counts = {
    reloadNav: noting("reloadNav"),
    reloadFolderCounts: noting("reloadFolderCounts"),
    reloadAlbumCounts: noting("reloadAlbumCounts"),
    reloadLocationCounts: noting("reloadLocationCounts"),
    reloadTriage: noting("reloadTriage"),
}
const app = {
    context,
    dispatch: (name, detail = {}) =>
        document.body.dispatchEvent(new CustomEvent(name, { detail })),
    assetActions: {
        ...createAssetActions({ context, ...counts }),
        refreshCounts: noting("refreshCounts"),
    },
    ...counts,
}

Alpine.store(Const.state.modal, createModalStore())
Alpine.store(Const.state.searchParams, createSearchParamsStore())
Alpine.store(Const.state.selectedAssets, createSelectedAssetsStore())

registerAlbumListeners(app)
registerAssetListeners(app)
registerDialogListeners(app)
registerLocationListeners(app)
registerTriageListeners(app)

const { batchOps, events } = Const
const selection = () => Alpine.store(Const.state.selectedAssets)
const searchParams = () => Alpine.store(Const.state.searchParams)
const isOpen = () => getActiveModalHost() !== null

/** The results of `query` land in the pane, as their hydrator says */
function land(query) {
    selection().reset()
    searchParams().resultsLanded(query)
}

/** What each dialog is: its form's kind and the event it announces */
const dialogs = {
    confirm: {
        kind: "batch-confirm",
        success: events.batchOpDone,
    },
    "add-to-album": {
        kind: "add-to-album",
        success: events.assetsAddedToAlbum,
    },
    "add-to-location": {
        kind: "add-to-location",
        success: events.assetsAddedToLocation,
    },
}

/**
 * The form the server answers a request for a dialog with. Of picked assets it has the field for their IDs,
 * which holds those of a purge's request that are still in the Trash. With none of them there it has no
 * field, and says that the results are to be searched for again
 */
function dialogFor({ values, url }) {
    const name = values?.op
        ? { addToAlbum: "add-to-album", addToLocation: "add-to-location" }[
              values.op
          ]
        : url.split("/").at(-1)
    const { kind, success } = dialogs[name ?? "confirm"]
    const inTrash = values?.assetIds
        ?.split(",")
        .filter((id) => !leftTrash.includes(id))
    const isOfNone = inTrash?.length === 0
    const isOfPicked = !values?.op || (Boolean(inTrash) && !isOfNone)
    const fields = {
        select: element({
            value: "lisbon",
            selectedOptions: [{ dataset: { name: "Lisbon" } }],
        }),
        "#newAlbum": element(),
        'input[name="assetIds"]': isOfPicked
            ? { value: inTrash?.join(",") ?? "" }
            : null,
    }
    const formEl = element({
        asked: values,
        fields,
        querySelector: (selector) => fields[selector] ?? null,
        dataset: {
            appFragment: "modal",
            appModalTitle: kind,
            appDialogKind: kind,
            appSuccessEvent: success,
            appSuccessDetail: JSON.stringify(
                kind === "batch-confirm" ? { op: values?.op } : {},
            ),
            ...(isOfNone ? { appDialogSearchAgain: "true" } : {}),
        },
    })
    formEl.closest = (selector) =>
        selector.includes('"modal"') ? formEl : null
    return formEl
}

/**
 * The server answers a request, the oldest one by default: a dialog is swapped in and hydrated unless the
 * page refused it, and what the answer says of a form goes to the page. `header` is the success detail
 */
async function answer(request = out[0], { status = 200, header = {} } = {}) {
    const { ctx } = request
    ctx.text = ""
    ctx.response = {
        status,
        headers: new Map([
            [Const.http.successDetailHeader, JSON.stringify(header)],
        ]),
    }
    const opens = ctx.target === elements.modalContent
    if (tellOf("htmx:after:request", ctx) && status < 400 && opens) {
        const formEl = dialogFor({ values: ctx.values, url: request.url })
        opened.push(formEl)
        hydrateModalFragment({ fragmentEl: formEl })
    }
    request.end()
    await turn()
}

/** The request the open dialog's action sends */
function submit(formEl = opened.at(-1)) {
    send(
        {
            target: formEl,
            sourceElement: formEl,
            request: { action: "/submit" },
        },
        "/submit",
    )
    return out.at(-1)
}

/** Presses Recycle after Select all */
const recycle = () => app.dispatch(events.batchAssetsRecycled)

/** The searches sent since, each by its query, answered or not */
const searches = () =>
    out
        .filter(({ url }) => url.startsWith("/htmx/search/"))
        .map(({ url }) => url.split("?")[1])

/** Every request out fails, the searches after an op among them */
const failAll = () => out.forEach(({ end }) => end())

/** The page shows the results of `query`, which is also the search last asked for */
function at(query) {
    searchParams().merge(Object.fromEntries(new URLSearchParams(query)))
    land(query)
}

beforeEach(async () => {
    closeModal()
    failAll()
    Alpine.store(Const.context.repoId, "library")
    Alpine.store(Const.state.resultsTotal, { count: 1234, isCapped: false })
    Alpine.store(Const.state.sequencesToCurate, { refresh() {} })
    Alpine.store(Const.state.currentView, {
        isTriageView: () => false,
        isTrashBinView: () => false,
    })
    Alpine.store(Const.state.snackbar, {
        add: (type, message) => said.push([type, message]),
    })
    searchParams().replaceFilters({})
    at("view=repository")
    leftTrash = []
    await turn()
    failAll()
    opened = []
    done = []
    said = []
})

test("With nothing changed the answer opens the dialog, also over a page of the grid that landed and a search that failed", async () => {
    selection().selectAll()
    selection().toggleExclusion("X")
    recycle()
    assert.equal(out.length, 1)

    selection().noteGridChange()
    elements.content.classList.add("htmx-request")
    elements.content.classList.remove("htmx-request")
    selection().toggleExclusion("A")
    selection().toggleExclusion("A")
    await answer()

    assert.equal(opened.length, 1)
    assert.equal(opened[0].asked.exceptIds, "X")
    assert.equal(isOpen(), true)
    assert.equal(out.length, 0)
})

for (const [what, change, exceptIds] of [
    ["an Exclusion is marked", () => selection().toggleExclusion("A"), "X,A"],
    [
        "an Exclusion is put back, by a click, a box or a group's checkbox",
        () => selection().select("X"),
        undefined,
    ],
    [
        "the Exclusions are cleared, by the button or the key",
        () => selection().selectAll(),
        undefined,
    ],
    [
        "an excluded asset leaves the results",
        () => selection().forget(["X"]),
        undefined,
    ],
]) {
    test(`While the dialog is on its way ${what}: it is asked for again, and only the one of what is selected opens`, async () => {
        selection().selectAll()
        selection().toggleExclusion("X")
        recycle()
        change()

        await answer()
        assert.deepEqual(opened, [])
        assert.equal(isOpen(), false)
        assert.equal(out.length, 1)
        assert.equal(out[0].ctx.values.op, "recycle")
        assert.equal(out[0].ctx.values.exceptIds, exceptIds)

        await answer()
        assert.equal(opened.length, 1)
        assert.equal(opened[0].asked.exceptIds, exceptIds)
        assert.deepEqual(out, [])
        assert.deepEqual(said, [])
    })
}

test("A dialog asked for again is held to the same: each change asks once more, and a move keeps its folder", async () => {
    selection().selectAll()
    app.dispatch(events.batchAssetsMoved, { folderId: "summer" })
    selection().toggleExclusion("A")
    await answer()
    selection().toggleExclusion("B")
    await answer()
    assert.deepEqual(opened, [])

    await answer()
    assert.equal(opened.length, 1)
    const { op, targetId, exceptIds } = opened[0].asked
    assert.deepEqual([op, targetId, exceptIds], ["move", "summer", "A,B"])
})

for (const [what, change] of [
    ["the Selection is cleared", () => selection().reset()],
    [
        "a check, or a group's checkbox, ends the all state",
        () => {
            selection().deselect(["A"])
            selection().select("B")
        },
    ],
    [
        "a plain box picks others",
        () => {
            selection().reset()
            selection().select("B")
        },
    ],
    ["a search is out", () => elements.content.classList.add("htmx-request")],
    ["other results land", () => land("view=repository&folderId=trips")],
    ["the same results land again", () => land("view=repository")],
    [
        "other results land and everything is selected again",
        () => {
            land("view=repository&folderId=trips")
            selection().selectAll()
        },
    ],
]) {
    test(`While the dialog is on its way ${what}: nothing opens, and nothing is asked for again`, async () => {
        selection().selectAll()
        recycle()
        change()

        await answer()
        elements.content.classList.remove("htmx-request")
        assert.deepEqual(opened, [])
        assert.equal(isOpen(), false)
        assert.deepEqual(out, [])
        assert.deepEqual(said, [])
    })
}

/** Triage's results, nothing selected, and a press of its button, which then offers everything */
function sortAll() {
    at("view=triage")
    app.dispatch(events.sortOutOfTriageRequested)
    assert.equal(out.length, 1)
}

for (const [what, change] of [
    ["an asset is picked", () => selection().select("A")],
    ["everything is selected", () => selection().selectAll()],
    ["other results land", () => land("view=triage&folderId=trips")],
]) {
    test(`While the sort's dialog, asked for with nothing selected, is on its way ${what}: nothing opens`, async () => {
        sortAll()
        change()

        await answer()
        assert.deepEqual(opened, [])
        assert.deepEqual(out, [])
    })
}

test("The sort's dialog, asked for with nothing selected, is asked for again once its own results land anew, so it counts those", async () => {
    sortAll()
    land("view=triage")

    await answer()
    assert.deepEqual(opened, [])
    await answer()
    assert.equal(opened.length, 1)
    assert.equal(opened[0].asked.op, "sort")
})

test("Of two ops asked for the last one's dialog opens, and the first is not asked for again whatever changed", async () => {
    selection().selectAll()
    recycle()
    const [first] = out
    selection().toggleExclusion("A")
    app.dispatch(events.batchAssetsAddedToAlbum, { albumId: "best" })

    await answer(first)
    assert.deepEqual(opened, [])
    assert.equal(out.length, 1)
    await answer()
    assert.equal(opened.length, 1)
    assert.equal(opened[0].asked.op, "addToAlbum")
    assert.equal(opened[0].asked.exceptIds, "A")
})

/** What opens a dialog on picked assets */
const pickedRequests = [
    events.batchAddToAlbumRequested,
    events.batchAddToLocationRequested,
    events.batchAssetsPurged,
]

for (const event of pickedRequests) {
    test(`${event} on picked assets opens no dialog once none is picked, or everything is selected, by the time it lands`, async () => {
        for (const change of [
            () => selection().selectAll(),
            () => selection().reset(),
            () => land("view=repository&folderId=trips"),
        ]) {
            land("view=repository")
            selection().select("A")
            selection().select("B")
            app.dispatch(event)
            change()

            await answer()
            assert.deepEqual(opened, [])
            assert.deepEqual(out, [])
        }
    })

    test(`${event} on picked assets is asked for again when others are picked, and its form holds the picked ones`, async () => {
        selection().select("A")
        app.dispatch(event)
        selection().select("B")

        await answer()
        assert.deepEqual(opened, [])
        await answer()
        assert.equal(opened.length, 1)
        const { value } = opened[0].fields['input[name="assetIds"]']
        assert.equal(value, "A,B")
    })
}

const CLOSED = ["warning", "The results changed, so the dialog closed"]

for (const [what, change] of [
    ["other results land", () => land("view=repository&folderId=trips")],
    ["the same results land again", () => land("view=repository")],
    ["an excluded asset leaves", () => selection().forget(["X"])],
]) {
    test(`Under the open dialog ${what}: it closes and says why, before anything can be pressed`, async () => {
        selection().selectAll()
        selection().toggleExclusion("X")
        recycle()
        await answer()
        assert.equal(isOpen(), true)

        change()
        // Only what runs before the next press or key
        for (let i = 0; i < 5; i++) {
            await Promise.resolve()
        }
        assert.equal(isOpen(), false)
        assert.deepEqual(said, [CLOSED])

        await turn()
        assert.deepEqual(said, [CLOSED])
        assert.deepEqual(out, [])
    })
}

test("A press that reaches the dialog while the browser still draws it, once it has closed, sends nothing", async () => {
    selection().selectAll()
    recycle()
    await answer()
    land("view=repository&folderId=trips")
    await turn()
    submit()
    assert.deepEqual(out, [])
    assert.equal(opened[0].getAttribute("aria-busy"), null)

    land("view=repository")
    selection().selectAll()
    recycle()
    await answer()
    closeModal()
    submit()
    assert.deepEqual(out, [])
})

test("The sort's dialog, open with nothing selected, closes as its own results land anew", async () => {
    sortAll()
    await answer()
    assert.equal(isOpen(), true)

    land("view=triage")
    await turn()
    assert.equal(isOpen(), false)
})

test("The dialog of picked assets closes once those it names are no longer the picked ones", async () => {
    for (const event of pickedRequests) {
        said = []
        selection().select("A")
        selection().select("B")
        app.dispatch(event)
        await answer()
        assert.equal(isOpen(), true)

        // An earlier action on one of them settles
        selection().deselect(["A"])
        await turn()
        assert.equal(isOpen(), false)
        assert.deepEqual(said, [CLOSED])
    }
})

test("A page of the grid landing, and a search going out, leave the open dialog be", async () => {
    selection().selectAll()
    recycle()
    await answer()

    selection().noteGridChange()
    elements.content.classList.add("htmx-request")
    await turn()
    elements.content.classList.remove("htmx-request")
    assert.equal(isOpen(), true)
    assert.deepEqual(said, [])
})

test("A dialog asked for from anywhere else stays open whatever lands under it", async () => {
    selection().selectAll()
    htmx.ajax("GET", "/htmx/people/dialogs/confirm", {
        target: "#modalContent",
    })
    land("view=repository&folderId=trips")
    await answer()
    land("view=repository")
    await turn()
    assert.equal(isOpen(), true)
    assert.deepEqual(said, [])
})

/** The dialog of Recycle, open over everything the results hold */
async function openRecycle() {
    selection().selectAll()
    recycle()
    await answer()
    assert.equal(isOpen(), true)
    return opened.at(-1)
}

test("A dialog is marked busy while what it submitted is out, and no longer once that is refused or lost", async () => {
    const formEl = await openRecycle()
    for (const ends of [
        (request) => answer(request, { status: 403 }),
        (request) => request.end(),
    ]) {
        const request = submit(formEl)
        assert.equal(formEl.getAttribute("aria-busy"), "true")

        await ends(request)
        assert.equal(formEl.getAttribute("aria-busy"), null)
        assert.equal(isOpen(), true)
        assert.equal(selection().isAll, true)
    }
})

const header = { taken: 1234, duplicates: 0 }

test("An op's answer clears the Selection it took and searches again, its dialog open or closed meanwhile", async () => {
    for (const meanwhile of [
        () => {},
        () => closeModal(),
        () => {
            // On the same results: most of their cells are no longer there
            closeModal()
            selection().reset()
            selection().select("A")
        },
    ]) {
        done = []
        failAll()
        await openRecycle()
        const request = submit()
        meanwhile()
        await answer(request, { header })

        assert.equal(isOpen(), false)
        assert.equal(selection().isEmpty, true)
        assert.deepEqual(searches(), ["view=repository"])
        assert.deepEqual(done, [["refreshCounts", { assetIds: NONE }]])
    }
})

test("An op's late answer keeps what was selected since on other results, with their grid, and reads their TODO rows again", async () => {
    for (const select of [
        () => selection().select("A"),
        () => selection().selectAll(),
    ]) {
        done = []
        said = []
        at("view=repository")
        await openRecycle()
        const request = submit()
        closeModal()
        at("view=repository&folderId=trips")
        select()
        const { label } = selection()
        await answer(request, { header })

        assert.equal(selection().label, label)
        assert.deepEqual(searches(), [])
        assert.deepEqual(done, [["refreshCounts", undefined]])
        assert.deepEqual(said, [
            ["success", "1234 assets moved to the trash bin"],
        ])
    }
})

test("An op's late answer searches again on other results where nothing is selected, and behind a search that is out", async () => {
    await openRecycle()
    const request = submit()
    closeModal()
    at("view=repository&folderId=trips")
    await answer(request, { header })
    assert.deepEqual(searches(), ["view=repository&folderId=trips"])

    failAll()
    at("view=repository")
    await openRecycle()
    const second = submit()
    closeModal()
    at("view=repository&folderId=trips")
    selection().select("A")
    // Its landing clears what is picked anyway, and it may have read the assets before the op took them
    searchParams().merge({ folderId: "summer" })
    elements.content.classList.add("htmx-request")
    await answer(second, { header })
    assert.deepEqual(searches(), ["view=repository&folderId=summer"])
})

test("A purge of picked assets sends nothing to delete them until its dialog is submitted, and a refusal leaves them picked", async () => {
    at("view=trashbin")
    selection().select("A")
    selection().select("B")
    app.dispatch(events.batchAssetsPurged)
    assert.deepEqual(
        out.map(({ url }) => url),
        ["/htmx/batch/r/library/dialogs/confirm"],
    )

    await answer()
    assert.equal(isOpen(), true)
    assert.equal(opened[0].asked.assetIds, "A,B")
    assert.deepEqual(out, [])
    assert.deepEqual(done, [])

    await answer(submit(), { status: 403 })
    assert.equal(isOpen(), true)
    assert.deepEqual(selection().toArray(), ["A", "B"])
    assert.deepEqual(done, [])
})

test("A purge's answer takes those its dialog named off the grid and the Selection, whatever was picked since, and searches for nothing", async () => {
    for (const { meanwhile, picked, isAll = false } of [
        { meanwhile: () => {}, picked: [] },
        {
            meanwhile: () => {
                closeModal()
                selection().select("C")
            },
            picked: ["C"],
        },
        {
            meanwhile: () => {
                closeModal()
                at("view=repository")
                selection().select("C")
                selection().select("D")
            },
            picked: ["C", "D"],
        },
        {
            meanwhile: () => {
                closeModal()
                selection().selectAll()
            },
            picked: [],
            isAll: true,
        },
    ]) {
        at("view=trashbin")
        selection().select("A")
        selection().select("B")
        app.dispatch(events.batchAssetsPurged)
        await answer()
        const request = submit()
        meanwhile()
        done = []
        said = []
        await answer(request, { header: { taken: 2, duplicates: 0 } })

        assert.equal(isOpen(), false)
        assert.deepEqual(selection().toArray(), picked)
        assert.equal(selection().isAll, isAll)
        assert.deepEqual(searches(), [])
        assert.deepEqual(said, [["success", "2 assets permanently deleted"]])
        // The counts with no search beside them, so the assets are named
        assert.deepEqual(
            done.find(([name]) => name === "reloadLocationCounts"),
            ["reloadLocationCounts", { assetIds: ["A", "B"] }],
        )
    }
})

/** A purge of picked A and B asks for its dialog over the Trash, which opens */
async function openPurge() {
    at("view=trashbin")
    selection().select("A")
    selection().select("B")
    app.dispatch(events.batchAssetsPurged)
    await answer()
    assert.equal(isOpen(), true)
    return opened.at(-1)
}

test("A purge whose dialog left an asset out sends the others alone, and its answer takes every picked one off the grid and the Selection", async () => {
    leftTrash = ["A"]
    const formEl = await openPurge()
    const field = () => formEl.fields['input[name="assetIds"]'].value
    assert.equal(field(), "B")

    const request = submit()
    assert.equal(field(), "B")
    await answer(request, { header: { taken: 1, duplicates: 0 } })

    assert.equal(selection().isEmpty, true)
    assert.deepEqual(said, [["success", "Asset permanently deleted"]])
    assert.deepEqual(
        done.find(([name]) => name === "reloadLocationCounts"),
        ["reloadLocationCounts", { assetIds: ["A", "B"] }],
    )
    assert.deepEqual(searches(), [])
})

test("A purge with none of the picked assets in the Trash any more searches for its results again once its dialog closes, and not before", async () => {
    leftTrash = ["A", "B"]
    // A later search that failed is not the one on show
    await openPurge()
    searchParams().merge({ folderId: "summer" })
    await turn()
    assert.deepEqual(searches(), [])

    closeModal()
    await turn()
    assert.deepEqual(searches(), ["view=trashbin"])
    assert.deepEqual(said, [])

    // The results land, and nothing is left to purge: no other search follows
    failAll()
    land("view=trashbin")
    closeModal()
    await turn()
    assert.deepEqual(searches(), [])
})

test("That search does not follow where other results landed or are on their way, and after no dialog that has something to purge", async () => {
    leftTrash = ["A", "B"]
    for (const meanwhile of [
        () => land("view=trashbin&folderId=trips"),
        () => land("view=trashbin"),
        () => {
            elements.content.classList.add("htmx-request")
            closeModal()
        },
    ]) {
        await openPurge()
        meanwhile()
        await turn()
        assert.equal(isOpen(), false)
        assert.deepEqual(searches(), [])
        elements.content.classList.remove("htmx-request")
    }

    for (const left of [[], ["A"]]) {
        leftTrash = left
        await openPurge()
        closeModal()
        await turn()
        assert.deepEqual(searches(), [])
        assert.deepEqual(selection().toArray(), ["A", "B"])
    }
})

for (const [event, loses] of [
    [events.batchAddToAlbumRequested, "reloadAlbumCounts"],
    [events.batchAddToLocationRequested, "reloadLocationCounts"],
]) {
    const openAdd = async () => {
        app.dispatch(event)
        await answer()
        assert.equal(isOpen(), true)
        return submit()
    }

    test(`An add by ${event} over a search ends the all state it was made in, and leaves what was selected since`, async () => {
        selection().selectAll()
        const whole = await openAdd()
        await answer(whole, { header: { added: 3 } })
        assert.equal(selection().isEmpty, true)
        assert.ok(done.some(([name]) => name === loses))
        assert.deepEqual(searches(), [])

        selection().selectAll()
        const late = await openAdd()
        closeModal()
        at("view=repository&folderId=trips")
        selection().selectAll()
        await answer(late, { header: { added: 3 } })
        assert.equal(selection().isAll, true)

        at("view=repository")
        selection().selectAll()
        const second = await openAdd()
        closeModal()
        selection().reset()
        selection().select("A")
        await answer(second, { header: { added: 3 } })
        assert.deepEqual(selection().toArray(), ["A"])
    })

    test(`An add by ${event} of picked assets unpicks those alone, and changes nothing after Select all`, async () => {
        selection().select("A")
        selection().select("B")
        const request = await openAdd()
        closeModal()
        selection().select("C")
        await answer(request, { header: { added: 2 } })
        assert.deepEqual(selection().toArray(), ["C"])

        const late = await openAdd()
        closeModal()
        selection().selectAll()
        await answer(late, { header: { added: 1 } })
        assert.equal(selection().isAll, true)
    })
}

test("Every op's dialog is asked for through the one check, whatever asks", async () => {
    at("view=repository&albumId=best&locationId=lisbon")
    const asks = [
        [events.batchAssetsMoved, { folderId: "summer" }],
        [events.batchAssetsRecycled],
        [events.batchAssetsRestored],
        [events.batchAssetsPurged],
        [events.batchAssetsRemovedFromAlbum],
        [events.batchAssetsRemovedFromLocation],
        [events.batchAssetsAddedToAlbum, { albumId: "best" }],
        [events.batchAssetsAddedToLocation, { locationId: "lisbon" }],
        [events.batchAddToAlbumRequested],
        [events.batchAddToLocationRequested],
        [events.sortOutOfTriageRequested],
    ]
    const ops = new Set()
    for (const [event, detail] of asks) {
        selection().selectAll()
        app.dispatch(event, detail)
        ops.add(out[0].ctx.values.op)
        selection().reset()
        await answer()
        assert.deepEqual(opened, [], event)
        assert.deepEqual(out, [], event)
    }
    assert.deepEqual(ops, new Set(Object.values(batchOps)))
})
