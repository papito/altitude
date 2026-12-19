/**
 * A Batch op's dialog against the page it was asked from: no dialog confirms an op on other assets than
 * the page shows as selected, whatever changes while the server answers (`js/assets/batch-op.js`) or while
 * the dialog is open (`js/common/modal.js`); and what follows an op it confirmed (`js/listeners/`): the
 * message (`js/assets/asset-actions.js`), the Selection, the search run again
 * (`js/search-results/search.js`), the counts, the announcement of a folder a move added and the Recent
 * destination a move makes (`js/assets/recent-destinations.js`), also where the answer comes once the dialog is
 * closed. The modules are the page's own, the dialogs' lifecycle among them (`js/listeners/dialogs.js`), on
 * stand-ins for the document, for the elements of the modal host, the grid and the explorer, and for the
 * browser's storage; the stores are Alpine's own. The stand-in for htmx holds every request until a test answers
 * it, and tells of it by htmx's own events. Run by `make test-js`.
 */
import { beforeEach, mock, test } from "node:test"
import assert from "node:assert/strict"
import {
    keepingStorage,
    refusingStorage,
    standInForBrowser,
    turn,
} from "./stand-ins.mjs"

// Whoever submits a dialog here has read it: each look at the clock is a second after the one before (`js/common/stray-press.js`)
let clock = 0
mock.method(performance, "now", () => (clock += 1000))

/** The requests the server has not answered, oldest first, each `{ ctx, url, end }` */
let out = []
/** The dialogs that opened, as the elements `dialogFor` made */
let opened = []
/** What the app was told to do, each as its name and its argument */
let done = []
/** What the user was told, each as its type and its text */
let said = []
/** The picked assets the server no longer finds in the Trash, which it leaves out of the dialog of a purge or a restore */
let leftTrash = []
/** Whether the server finds no asset for an op on everything the results hold */
let findsNone = false
/** Whether External assets are what it finds then, which a move and a recycle leave: those are no results to search for again */
let findsExternal = false
/** What the server calls the folder, album or Location of an op, none of one that names none */
let targetName = null
/** The assets with a cell in the grid, in its order */
let grid = []
/** The External assets, of which each cell says that it is one */
let external = []
/** The elements of the explorer's folder tree by ID, none while another of its tabs is open */
let explorer = {}
/** What fails each request for the folder tree, oldest first */
let failTree = []
/** The folders the Move to folder dialog's tree has as it opens, each as its path, the IDs from the root folder's down to it */
let treeHas = []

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
            toggle: (name, on) => classes[on ? "add" : "delete"](name),
            contains: (name) => classes.has(name),
        },
        getAttribute: (name) => attributes.get(name) ?? null,
        setAttribute: (name, value) => attributes.set(name, value),
        removeAttribute: (name) => attributes.delete(name),
        hasAttribute: (name) => attributes.has(name),
        closest: () => null,
        contains: () => false,
        matches: () => false,
        getAnimations: () => [],
        replaceChildren() {},
        querySelector: () => null,
        querySelectorAll: () => [],
        focus() {},
        ...more,
    })
}

/** The thumbnail box of the asset, whose cell leaves the grid as it is removed */
function thumbnailOf(assetId) {
    const remove = () => (grid = grid.filter((id) => id !== assetId))
    const dataset = external.includes(assetId) ? { isExternal: "true" } : {}
    return element({
        dataset: { assetId },
        closest: () => element({ remove, dataset }),
    })
}

const elements = {
    content: element(),
    assets: element(),
    // Its box takes the focus of a dialog that names no field
    modalContainer: element({
        querySelector: (selector) =>
            selector === "[data-app-dialog-box]" ? element() : null,
    }),
    modalContent: element(),
    popoverDialog: element(),
    popoverContent: element(),
    batchOpRequests: element(),
}

const elementOf = (id) => elements[id] ?? explorer[id] ?? null

standInForBrowser({
    page: {
        activeElement: null,
        fullscreenElement: null,
        createElement: () =>
            element({
                append(...children) {
                    this.children.push(...children)
                },
            }),
        getElementById: elementOf,
        querySelectorAll(selector) {
            const [isThumbnail, assetId] =
                selector.match(/^#assets .*\[data-asset-id(?:="(.+)")?]$/) ?? []
            return isThumbnail
                ? grid.filter((id) => id === (assetId ?? id)).map(thumbnailOf)
                : []
        },
    },
    http: { get: () => new Promise((_, fail) => failTree.push(fail)) },
})
globalThis.Document = class {}
globalThis.HTMLTemplateElement = class {}
globalThis.getComputedStyle = () => ({ display: "grid" })

/** Tells of a request by an event on its source, which goes up to the document; answers whether nothing prevented it */
const tellOf = (name, ctx) =>
    [ctx.sourceElement, document]
        .map((el) =>
            el.dispatchEvent(
                new CustomEvent(name, { detail: { ctx }, cancelable: true }),
            ),
        )
        .every(Boolean)

/**
 * Sends a request as htmx does: it marks the source and disables the button that submits it, tells of the request, and is done
 * once `answer` ends it, when it enables the button, whatever that was before
 */
function send(ctx, url) {
    const submitEl = ctx.sourceElement.querySelector('[type="submit"]') ?? {}
    ctx.sourceElement.classList.add("htmx-request")
    submitEl.disabled = true
    return new Promise((resolve) => {
        const end = () => {
            tellOf("htmx:finally:request", ctx)
            ctx.sourceElement.classList.remove("htmx-request")
            submitEl.disabled = false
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
    process() {},
    find: (selector) => elementOf(selector.slice(1)),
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

const { Alpine } =
    await import("../../altitude/static/js/lib/alpine.esm.min.js")
const { Const } = await import("../../altitude/static/js/constants.js")
const { context } = await import("../../altitude/static/js/context.js")
const { createModalStore, getActiveModalHost, closeModal } =
    await import("../../altitude/static/js/common/modal.js")
const { createAssetActions } =
    await import("../../altitude/static/js/assets/asset-actions.js")
const { readRecentDestinations, recordRecentDestination } =
    await import("../../altitude/static/js/assets/recent-destinations.js")
const { bindDialogOpeners } =
    await import("../../altitude/static/js/fragments/dialog-openers.js")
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
const { registerFolderListeners } =
    await import("../../altitude/static/js/listeners/folders.js")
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
registerFolderListeners(app)
registerLocationListeners(app)
registerTriageListeners(app)

const { batchOps, events } = Const
// A folder announced is noted among what the app was told to do, whose order tells what came first
document.body.addEventListener(events.folderAdded, ({ detail }) =>
    done.push(["folderAdded", detail]),
)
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
    "move-to-folder": {
        kind: "move-to-folder",
        success: events.assetsMovedToFolder,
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

/** The dialog that answers a request to confirm `op`: an add, or a move that names no folder, has one its target is chosen in */
function dialogOf({ op, targetId }) {
    const ownDialogs = {
        ...(targetId ? {} : { move: "move-to-folder" }),
        addToAlbum: "add-to-album",
        addToLocation: "add-to-location",
    }
    return ownDialogs[op] ?? "confirm"
}

/**
 * The form the server answers a request for a dialog with. Of picked assets it has the field for their IDs,
 * which holds those of the request of a purge or a restore that are still in the Trash. Of no asset, picked or matched, it has
 * no field, and says that the results are to be searched for again, unless they hold External assets
 */
function dialogFor({ values, url }) {
    const { kind, success } =
        dialogs[values?.op ? dialogOf(values) : url.split("/").at(-1)]
    const inTrash = values?.assetIds
        ?.split(",")
        .filter((id) => !leftTrash.includes(id))
    const isOfNone = inTrash
        ? inTrash.length === 0
        : Boolean(values?.op) && findsNone
    const isOfPicked = !values?.op || (Boolean(inTrash) && !isOfNone)
    const fields = {
        select: isOfNone
            ? null
            : element({
                  value: "lisbon",
                  selectedOptions: [{ dataset: { name: "Lisbon" } }],
              }),
        "#newAlbum": element(),
        ...(kind === "move-to-folder" && !isOfNone
            ? {
                  '[role="radiogroup"]': element({
                      nodes: new Map(
                          treeHas.map((path) => [path.at(-1), nodeOf(path)]),
                      ),
                      querySelector(selector) {
                          const [, folderId] =
                              selector.match(/^\[data-folder-id="(.*)"]$/) ?? []
                          return (
                              (folderId
                                  ? this.nodes.get(folderId)
                                  : { ".pending": this.row }[selector]) ?? null
                          )
                      },
                  }),
                  '[type="search"]': element({
                      closest: () => ({
                          before: ({ children: [labelEl, listEl] }) =>
                              (formEl.recent = { labelEl, listEl }),
                      }),
                  }),
                  output: element({
                      replaceChildren(...nodes) {
                          this.says = nodes
                              .map((node) => node.textContent ?? node)
                              .join("")
                      },
                  }),
                  '[type="submit"]': element({ disabled: true }),
              }
            : {}),
        'input[name="assetIds"]': isOfPicked
            ? { value: inTrash?.join(",") ?? "" }
            : null,
    }
    const formEl = element({
        asked: values,
        fields,
        querySelector(selector) {
            const found = {
                ":checked": this.chosen,
                '.recents input[type="radio"]':
                    this.recent?.listEl.children[0].radioEl,
            }
            return fields[selector] ?? found[selector] ?? null
        },
        dataset: {
            appFragment: "modal",
            appModalTitle: kind,
            appDialogKind: kind,
            appSuccessEvent: success,
            appSuccessDetail: JSON.stringify(
                kind === "batch-confirm"
                    ? {
                          op: values?.op,
                          ...(targetName ? { name: targetName } : {}),
                          ...(values?.op === batchOps.move
                              ? { targetId: values.targetId }
                              : {}),
                      }
                    : {},
            ),
            ...(isOfNone && !findsExternal
                ? { appDialogSearchAgain: "true" }
                : {}),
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

/** The tree of the open Move to folder dialog */
const treeOpen = () => opened.at(-1).fields['[role="radiogroup"]']

/** The node the tree has of the folder `path` ends in, the IDs from the root folder's down to it. A folder is called by its ID */
function nodeOf(path) {
    return path.reduce(
        (parentEl, folderId) => ({
            dataset: { folderId },
            parentElement: { closest: () => parentEl },
            closest() {
                return this
            },
            hasAttribute: () => false,
            querySelector: (selector) =>
                ({
                    ".name": { textContent: folderId },
                    label: { cloneNode: () => chipOf(folderId) },
                })[selector],
        }),
        null,
    )
}

/** A copy of the label of the folder `folderId`, with its radio and its name, in which `says` is what comes to be written there */
function chipOf(folderId) {
    const nameEl = {
        dataset: {},
        textContent: folderId,
        before: (aboveEl) => (chipEl.aboveEl = aboveEl),
    }
    const chipEl = {
        radioEl: radioFor(folderId),
        querySelector: () => nameEl,
        get says() {
            return (this.aboveEl?.textContent ?? "") + nameEl.textContent
        },
    }
    return chipEl
}

/** A radio that submits the ID of the folder `folderId`: that of its name or its chip, or of the row `rowEl` of a new one in it */
function radioFor(folderId, rowEl = null) {
    return {
        value: folderId,
        closest: (selector) => (selector === ".pending" ? rowEl : null),
        matches: (selector) => selector === 'input[type="radio"]',
        get checked() {
            return opened.at(-1).chosen === this
        },
        set checked(_) {
            opened.at(-1).chosen = this
        },
        focus() {
            opened.at(-1).focused = this
        },
        click() {
            if (!this.checked) {
                this.checked = true
                tellForm("input", this)
            }
        },
    }
}

/** The radio of the folder `path` ends in, which the tree has from here on, or of the row `rowEl` of a new one there */
function radioOf(path, rowEl) {
    treeOpen().nodes.set(path.at(-1), nodeOf(path))
    return radioFor(path.at(-1), rowEl)
}

/** The Recent destinations the open dialog lists, as their chips */
const chips = () => opened.at(-1).recent?.listEl.children ?? []

/** An event that reaches the dialog's form from the element `target` in it; answers whether nothing prevented it */
function tellForm(name, target, more = {}) {
    const event = new Event(name, { cancelable: true })
    Object.defineProperty(event, "target", { value: target })
    return opened.at(-1).dispatchEvent(Object.assign(event, more))
}

/** Presses Enter on the element `target` of the form; answers whether the browser is left to submit the form */
const pressEnter = (target, more) =>
    tellForm("keydown", target, { key: "Enter", ...more })

/** Chooses the folder `path` ends in, by its name in the open Move to folder dialog's tree */
function choose(...path) {
    radioOf(path).click()
}

/** Puts the row of a new folder in the folder `path` ends in, and answers its radio, its name field and what types a name in that */
function newFolderIn(...path) {
    const rowEl = {
        querySelector: (selector) =>
            ({ '[type="radio"]': radioEl, '[type="text"]': nameEl })[
                selector
            ] ?? null,
    }
    const radioEl = radioOf(path, rowEl)
    const nameEl = element({ matches: () => true, closest: () => rowEl })
    const type = (name) => {
        nameEl.value = name
        tellForm("input", nameEl)
    }
    treeOpen().row = rowEl
    return { radioEl, nameEl, type }
}

/** Presses Recycle after Select all */
const recycle = () => app.dispatch(events.batchAssetsRecycled)

/**
 * The ops after Select all, each with the event that asks for its dialog and what that carries. The asset a drop is of, C, is
 * one no test excludes, so the drop is the whole Selection's
 */
const asks = [
    {
        op: batchOps.move,
        event: events.assetMoved,
        detail: { folderId: "summer", assetId: "C" },
    },
    { op: batchOps.move, event: events.batchMoveToFolderRequested },
    { op: batchOps.recycle, event: events.batchAssetsRecycled },
    { op: batchOps.restore, event: events.batchAssetsRestored },
    { op: batchOps.purge, event: events.batchAssetsPurged },
    { op: batchOps.removeFromAlbum, event: events.batchAssetsRemovedFromAlbum },
    {
        op: batchOps.removeFromLocation,
        event: events.batchAssetsRemovedFromLocation,
    },
    {
        op: batchOps.addToAlbum,
        event: events.assetAddedToAlbum,
        detail: { albumId: "best", assetId: "C" },
    },
    { op: batchOps.addToAlbum, event: events.batchAddToAlbumRequested },
    {
        op: batchOps.addToLocation,
        event: events.assetAddedToLocation,
        detail: { locationId: "lisbon", assetId: "C" },
    },
    { op: batchOps.addToLocation, event: events.batchAddToLocationRequested },
    { op: batchOps.sort, event: events.sortOutOfTriageRequested },
]

/** The dialog of `op`, open over everything the results hold but the Exclusions there are, with summer chosen where it has a tree */
async function openWhole(op, ask = asks.find((ask) => ask.op === op)) {
    if (!selection().isAll) {
        selection().selectAll()
    }
    app.dispatch(ask.event, ask.detail)
    await answer()
    assert.equal(isOpen(), true)
    if (ask.event === events.batchMoveToFolderRequested) {
        choose("root", "trips", "summer")
    }
    return opened.at(-1)
}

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
    globalThis.localStorage = keepingStorage()
    Alpine.store(Const.context.repoId, "library")
    Alpine.store(Const.state.resultsTotal, {
        count: 1234,
        isCapped: false,
        decrement() {},
    })
    Alpine.store(Const.state.sequencesToCurate, { refresh() {} })
    Alpine.store(Const.state.currentView, {
        isTriageView: () => false,
        isTrashBinView: () => false,
    })
    Alpine.store(Const.state.snackbar, {
        add: (type, message) => said.push([type, message]),
    })
    Object.assign(searchParams(), createSearchParamsStore())
    at("view=repository")
    leftTrash = []
    findsNone = false
    findsExternal = false
    targetName = null
    grid = []
    external = []
    explorer = {}
    failTree = []
    treeHas = []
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
    app.dispatch(events.assetMoved, { folderId: "summer", assetId: "C" })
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
    app.dispatch(events.assetAddedToAlbum, { albumId: "best", assetId: "C" })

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
    events.batchMoveToFolderRequested,
    events.batchAddToAlbumRequested,
    events.batchAddToLocationRequested,
    events.batchAssetsPurged,
    events.batchAssetsRestored,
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

/** Presses a button that opens a dialog the page holds, as Purge recycle bin does, with no request */
function pressPageHeld() {
    const template = new HTMLTemplateElement()
    const formEl = dialogFor({ values: { op: "ofThePage" } })
    template.content = { cloneNode: () => formEl }
    const buttonEl = Object.assign(new Element(), {
        dataset: { appOpenDialog: "#purgeRecycleBinDialog" },
        matches: () => true,
        querySelectorAll: () => [],
        addEventListener: (name, press) => press(),
    })
    document.querySelector = (selector) =>
        selector === "#purgeRecycleBinDialog" ? template : null
    bindDialogOpeners({
        root: buttonEl,
        hydrate: () => hydrateModalFragment({ fragmentEl: formEl }),
    })
    document.querySelector = () => null
}

test("A dialog the page holds opens over a request still out and stays, whatever that one was asked for", async () => {
    at("view=trashbin")
    for (const change of [() => {}, () => selection().reset()]) {
        selection().select("A")
        app.dispatch(events.batchAssetsPurged)
        change()

        pressPageHeld()
        await turn()
        assert.equal(isOpen(), true)

        // The answer it took the place of opens nothing, and is not asked for again
        await answer()
        selection().reset()
        await turn()
        assert.equal(isOpen(), true)
        assert.deepEqual(opened, [])
        assert.deepEqual(out, [])
        assert.deepEqual(said, [])
        closeModal()
    }
})

test("A dialog is marked busy while what it submitted is out, and no longer once that is refused or lost", async () => {
    const formEl = await openWhole(batchOps.recycle)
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

test("Every Batch op the shared dialog confirms, so any but the two adds, is reported by the one listener", () => {
    const { addToAlbum, addToLocation, ...confirmed } = batchOps
    assert.deepEqual(
        new Set(reports.map(({ op }) => op)),
        new Set(Object.values(confirmed)),
    )
    assert.ok(addToAlbum && addToLocation)
})

/** Each op with what asks for its dialog after Select all: a move is confirmed by two, a drop's and the one its folder is chosen in */
const confirmations = reports.flatMap((report) =>
    asks
        .filter(({ op }) => op === report.op)
        .map((ask) => ({ ...report, ask })),
)

for (const { op, ask, name, one, many, none, left } of confirmations) {
    const target = name ? ` (${name})` : ""

    test(`The server's numbers of ${op}${target} by ${ask.event} are reported once in its words, and none taken is no success`, async () => {
        targetName = name
        // A move's answer names its folder, but the root folder
        const named = op === batchOps.move && name ? { name } : {}
        const confirm = async (taken, duplicates = 0) => {
            await openWhole(op, ask)
            await answer(submit(), { header: { taken, duplicates, ...named } })
            failAll()
        }

        await confirm(1)
        await confirm(1231)
        await confirm(0)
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
        await confirm(1, 1)
        await confirm(1231, 12)
        await confirm(0, 12)
        const why = "an asset with the same content exists"
        assert.deepEqual(said, [
            ["warning", `${one}; 1 ${left}: ${why}`],
            ["warning", `${many}; 12 ${left}: ${why}`],
            ["warning", `12 ${left}: ${why}`],
        ])
    })
}

for (const ask of new Set(confirmations.map(({ ask }) => ask))) {
    const { op, event } = ask

    test(`After ${op} by ${event} the Selection is gone, its search runs again and every count reloads, reading no TODO row, also where none was taken`, async () => {
        const query = "view=triage&folderId=trips&sort=filename0"
        for (const taken of [1231, 0]) {
            at(query)
            selection().selectAll()
            selection().toggleExclusion("A")
            await openWhole(op, ask)
            await answer(submit(), { header: { taken, duplicates: 0 } })

            assert.equal(selection().isEmpty, true)
            assert.equal(selection().excludedCount, 0)
            assert.deepEqual(done, [["refreshCounts", { assetIds: NONE }]])
            assert.deepEqual(searches(), [query])
            done = []
            failAll()
        }
    })
}

test("After an op the results on show are searched for again, not a later search that failed", async () => {
    const query = "view=repository&folderId=trips&triaged=true"
    at(query)
    // A folder another account has deleted, say: asked for again, it would fail again and leave the old results
    searchParams().merge({ folderId: "gone" })

    await openWhole(batchOps.recycle)
    await answer(submit(), { header })
    assert.deepEqual(searches(), [query])

    // What the user does next starts from what they see
    assert.equal(searchParams().folderId, "trips")
})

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
        await openWhole(batchOps.recycle)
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
        await openWhole(batchOps.recycle)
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
    await openWhole(batchOps.recycle)
    const request = submit()
    closeModal()
    at("view=repository&folderId=trips")
    await answer(request, { header })
    assert.deepEqual(searches(), ["view=repository&folderId=trips"])

    failAll()
    at("view=repository")
    await openWhole(batchOps.recycle)
    const second = submit()
    closeModal()
    at("view=repository&folderId=trips")
    selection().select("A")
    // Its landing clears what is picked anyway, and it may have read the assets before the op took them
    searchParams().merge({ folderId: "summer" })
    elements.content.classList.add("htmx-request")
    done = []
    await answer(second, { header })
    assert.deepEqual(searches(), ["view=repository&folderId=summer"])
    assert.equal(searchParams().folderId, "summer")
    assert.deepEqual(done, [["refreshCounts", { assetIds: NONE }]])
})

test("The dialog a move's folder is chosen in, over the results on show, opens for what is selected by then and closes once that changes", async () => {
    const ask = () => app.dispatch(events.batchMoveToFolderRequested)
    selection().selectAll()
    ask()
    selection().toggleExclusion("X")
    await answer()
    assert.deepEqual(opened, [])
    await answer()
    assert.equal(isOpen(), true)
    assert.deepEqual(opened[0].asked, {
        op: "move",
        view: "repository",
        exceptIds: "X",
    })

    for (const change of [
        () => selection().toggleExclusion("X"),
        () => selection().reset(),
        () => land("view=repository&folderId=trips"),
    ]) {
        said = []
        await openWhole(batchOps.move, {
            event: events.batchMoveToFolderRequested,
        })
        change()
        await turn()
        assert.equal(isOpen(), false)
        assert.deepEqual(said, [CLOSED])

        // A press that reaches it once it has closed moves nothing
        submit()
        assert.deepEqual(out, [])
    }

    // With the results gone there is nothing to ask for again either
    opened = []
    selection().selectAll()
    ask()
    land("view=repository")
    await answer()
    assert.deepEqual(opened, [])
    assert.deepEqual(out, [])
})

test("The dialog a move's folder is chosen in has its action disabled until one is, and says where the assets go by its path", async () => {
    for (const select of [
        () => selection().select("A"),
        () => selection().selectAll(),
    ]) {
        select()
        app.dispatch(events.batchMoveToFolderRequested)
        await answer()
        const { '[type="submit"]': moveEl, output } = opened.at(-1).fields
        assert.equal(moveEl.disabled, true)

        choose("root", "trips", "summer")
        assert.equal(moveEl.disabled, false)
        assert.equal(output.says, "trips › summer")
        choose("root")
        assert.equal(output.says, "The root folder")

        // While a submit is out htmx has the button disabled, and another choice leaves it so
        submit()
        choose("root", "trips")
        assert.equal(moveEl.disabled, true)
        assert.equal(output.says, "trips")

        failAll()
        closeModal()
        selection().reset()
    }
})

test("Enter in the filter box of the dialog a move's folder is chosen in does not submit, also with a folder chosen", async () => {
    const formEl = await openWhole(batchOps.move, {
        event: events.batchMoveToFolderRequested,
    })
    assert.equal(formEl.fields['[type="submit"]'].disabled, false)

    const pressed = new Event("keydown", { cancelable: true })
    pressed.key = "Enter"
    formEl.fields['[type="search"]'].dispatchEvent(pressed)
    assert.equal(pressed.defaultPrevented, true)
})

test("Enter on a name of the dialog a move's folder is chosen in chooses it, and submits only on the one chosen, and a held key does neither", async () => {
    for (const select of [
        () => selection().select("A"),
        () => selection().selectAll(),
    ]) {
        select()
        app.dispatch(events.batchMoveToFolderRequested)
        await answer()
        const { '[type="submit"]': moveEl, output } = opened.at(-1).fields

        // With none chosen, then with another
        for (const [path, says] of [
            [["root", "summer"], "summer"],
            [["root", "trips", "kyoto"], "trips › kyoto"],
        ]) {
            const radioEl = radioOf(path)
            const before = output.says
            // Held since it was pressed on what gave the name the focus
            assert.equal(pressEnter(radioEl, { repeat: true }), false)
            assert.equal(radioEl.checked, false)
            assert.equal(output.says, before)

            assert.equal(pressEnter(radioEl), false)
            assert.equal(radioEl.checked, true)
            assert.equal(output.says, says)
            assert.equal(moveEl.disabled, false)
            const { folderPath } = JSON.parse(
                opened.at(-1).dataset.appSuccessDetail,
            )
            assert.deepEqual(folderPath, path)

            assert.equal(pressEnter(radioEl, { repeat: true }), false)
            assert.equal(radioEl.checked, true)
            assert.equal(pressEnter(radioEl), true)
        }

        const { radioEl, nameEl } = newFolderIn("root", "trips")
        nameEl.value = ""
        assert.equal(pressEnter(radioEl), false)
        assert.equal(radioEl.checked, true)
        assert.equal(output.says, "Name the new folder")
        assert.equal(moveEl.disabled, true)
        assert.equal(pressEnter(nameEl), false)

        assert.deepEqual(out, [])
        closeModal()
        selection().reset()
    }
})

test("The dialog a move's folder is chosen in has its action enabled for a new folder once that has a name, which is sent while its row is the choice", async () => {
    for (const select of [
        () => selection().select("A"),
        () => selection().selectAll(),
    ]) {
        select()
        app.dispatch(events.batchMoveToFolderRequested)
        await answer()
        const { '[type="submit"]': moveEl, output } = opened.at(-1).fields
        const folderPath = () =>
            JSON.parse(opened.at(-1).dataset.appSuccessDetail).folderPath
        const { nameEl, type } = newFolderIn("root", "trips")

        for (const blank of ["", "  "]) {
            type(blank)
            assert.equal(moveEl.disabled, true)
            assert.equal(output.says, "Name the new folder")
            assert.deepEqual(folderPath(), ["root", "trips"])
        }
        type(" Lisbon ")
        assert.equal(moveEl.disabled, false)
        assert.equal(output.says, "trips › Lisbon")
        assert.deepEqual(folderPath(), ["root", "trips"])
        assert.equal(nameEl.getAttribute("name"), "name")

        // Another folder is moved to whatever the row's name is, with no new one
        choose("root", "summer")
        assert.equal(moveEl.disabled, false)
        assert.equal(output.says, "summer")
        assert.deepEqual(folderPath(), ["root", "summer"])
        assert.equal(nameEl.hasAttribute("name"), false)

        // A name typed is the choice again
        type("")
        assert.equal(moveEl.disabled, true)
        assert.deepEqual(folderPath(), ["root", "trips"])
        assert.equal(nameEl.getAttribute("name"), "name")

        closeModal()
        selection().reset()
    }
})

/** Opens the dialog a move's folder is chosen in for each form of the Selection, and calls `check` with it open */
async function inEitherForm(check) {
    for (const select of [
        () => selection().select("A"),
        () => selection().selectAll(),
    ]) {
        select()
        app.dispatch(events.batchMoveToFolderRequested)
        await answer()
        await check(opened.at(-1))
        closeModal()
        selection().reset()
    }
}

test("The dialog a move's folder is chosen in lists the Recent destinations its tree has, the latest first, by their paths there, and nothing where it has none", async () => {
    for (const folderId of ["kyoto", "gone", "root", "summer"]) {
        recordRecentDestination("library", folderId)
    }
    recordRecentDestination("other", "trips")

    await inEitherForm((formEl) => assert.equal(formEl.recent, undefined))
    treeHas = [["root", "trips"]]
    await inEitherForm((formEl) => assert.equal(formEl.recent, undefined))

    treeHas = [
        ["root"],
        ["root", "trips"],
        ["root", "trips", "japan", "kyoto"],
        ["root", "summer"],
    ]
    await inEitherForm(({ recent, fields }) => {
        const paths = ["summer", "The root folder", "trips › japan › kyoto"]
        assert.equal(recent.labelEl.textContent, "Recent")
        assert.deepEqual(
            chips().map(({ says }) => says),
            paths,
        )
        assert.deepEqual(
            chips().map(({ title }) => title),
            paths,
        )
        // Listed, none of them is chosen
        assert.equal(fields['[type="submit"]'].disabled, true)
    })
    assert.equal(readRecentDestinations("library").length, 4)
})

test("A Recent destination is one choice with the names of the tree: where the assets go, and what a new folder's row is not sent beside", async () => {
    recordRecentDestination("library", "kyoto")
    treeHas = [["root", "trips", "kyoto"]]

    await inEitherForm(async ({ dataset, fields }) => {
        const { '[type="submit"]': moveEl, output } = fields
        const folderPath = () => JSON.parse(dataset.appSuccessDetail).folderPath
        const [{ radioEl }] = chips()

        radioEl.click()
        assert.equal(moveEl.disabled, false)
        assert.equal(output.says, "trips › kyoto")
        assert.deepEqual(folderPath(), ["root", "trips", "kyoto"])

        choose("root", "summer")
        assert.equal(radioEl.checked, false)
        assert.equal(output.says, "summer")
        assert.deepEqual(folderPath(), ["root", "summer"])

        const { nameEl, type } = newFolderIn("root", "summer")
        type("")
        assert.equal(moveEl.disabled, true)
        assert.equal(nameEl.getAttribute("name"), "name")
        radioEl.click()
        assert.equal(moveEl.disabled, false)
        assert.equal(output.says, "trips › kyoto")
        assert.equal(nameEl.hasAttribute("name"), false)
    })
})

test("The up key in the filter box goes to the latest Recent destination and chooses nothing: Enter on it then does, and submits only on the one chosen", async () => {
    const pressUp = ({ fields }) => {
        const pressed = new Event("keydown", { cancelable: true })
        pressed.key = "ArrowUp"
        fields['[type="search"]'].dispatchEvent(pressed)
        return pressed
    }
    // With none listed the key is the text's
    await inEitherForm((formEl) => {
        assert.equal(pressUp(formEl).defaultPrevented, false)
        assert.equal(formEl.focused, undefined)
    })

    recordRecentDestination("library", "trips")
    recordRecentDestination("library", "kyoto")
    treeHas = [
        ["root", "trips"],
        ["root", "trips", "kyoto"],
    ]
    await inEitherForm((formEl) => {
        const { output } = formEl.fields
        const [{ radioEl }] = chips()
        choose("root", "trips")
        assert.equal(pressUp(formEl).defaultPrevented, true)
        assert.equal(formEl.focused, radioEl)
        assert.equal(output.says, "trips")

        assert.equal(pressEnter(radioEl, { repeat: true }), false)
        assert.equal(output.says, "trips")
        assert.equal(pressEnter(radioEl), false)
        assert.equal(output.says, "trips › kyoto")
        assert.equal(pressEnter(radioEl, { repeat: true }), false)
        assert.equal(pressEnter(radioEl), true)
        assert.deepEqual(out, [])
    })
})

test("What is typed in the filter box of the dialog a move's folder is chosen in is no choice: none is made by it, and the one made is not said again", async () => {
    recordRecentDestination("library", "kyoto")
    treeHas = [["root", "trips", "kyoto"]]

    await inEitherForm(({ dataset, fields }) => {
        const {
            '[type="submit"]': moveEl,
            '[type="search"]': filterEl,
            output,
        } = fields
        const { appSuccessDetail } = dataset
        tellForm("input", filterEl)
        assert.equal(moveEl.disabled, true)
        assert.equal(output.says, undefined)
        assert.equal(dataset.appSuccessDetail, appSuccessDetail)

        const [{ radioEl }] = chips()
        radioEl.click()
        assert.equal(output.says, "trips › kyoto")
        // A screen reader reads the Destination out each time it is written
        output.says = "Nothing since"
        tellForm("input", filterEl)
        assert.equal(output.says, "Nothing since")
        assert.equal(radioEl.checked, true)
        assert.equal(moveEl.disabled, false)
    })
})

test("Once a move by its dialog is refused its action is enabled as the choice has it by then, not as htmx leaves it", async () => {
    selection().selectAll()
    app.dispatch(events.batchMoveToFolderRequested)
    await answer()
    const moveEl = opened.at(-1).fields['[type="submit"]']
    const { type } = newFolderIn("root")

    for (const [name, disabled] of [
        ["", true],
        ["Lisbon", false],
    ]) {
        type("Trips")
        assert.equal(moveEl.disabled, false)
        const request = submit()
        type(name)
        assert.equal(moveEl.disabled, true)

        await answer(request, { status: 409 })
        assert.equal(isOpen(), true)
        assert.equal(moveEl.disabled, disabled)
    }
})

/** The Move to folder dialog, open on picked A and B over the results of `query`, with summer, under trips, chosen */
async function openMoveOfPicked(query = "view=repository") {
    at(query)
    selection().select("A")
    selection().select("B")
    app.dispatch(events.batchMoveToFolderRequested)
    await answer()
    assert.equal(isOpen(), true)
    choose("root", "trips", "summer")
    return opened.at(-1)
}

/** What the server answers a move of `taken` assets to summer */
const toSummer = (taken, duplicates = 0) => ({
    header: { taken, duplicates, name: "Summer" },
})

test("A move of picked assets by its dialog sends nothing to carry it out until the dialog is submitted, and a refusal leaves them picked", async () => {
    const formEl = await openMoveOfPicked()
    assert.deepEqual(out, [])
    assert.deepEqual(done, [])
    assert.deepEqual(JSON.parse(formEl.dataset.appSuccessDetail), {
        assetIds: ["A", "B"],
        folderPath: ["root", "trips", "summer"],
    })

    await answer(submit(), { status: 403 })
    assert.equal(isOpen(), true)
    assert.deepEqual(selection().toArray(), ["A", "B"])
    assert.deepEqual(done, [])
})

test("The answer of a move of picked assets by its dialog says the server's number once and unpicks those alone, whatever was picked since, and searches for nothing", async () => {
    for (const {
        taken = 2,
        meanwhile = () => {},
        picked = [],
        isAll = false,
    } of [
        {},
        // One recycled since it was picked stays in the Trash
        { taken: 1 },
        { taken: 0 },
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
                at("view=repository&folderId=winter")
                selection().select("C")
            },
            picked: ["C"],
        },
        {
            meanwhile: () => {
                closeModal()
                selection().selectAll()
            },
            isAll: true,
        },
    ]) {
        await openMoveOfPicked()
        const request = submit()
        meanwhile()
        done = []
        said = []
        await answer(request, toSummer(taken))

        assert.equal(isOpen(), false)
        assert.deepEqual(selection().toArray(), picked)
        assert.equal(selection().isAll, isAll)
        assert.deepEqual(searches(), [])
        assert.deepEqual(said, [
            [
                ["warning", 'No assets moved to folder "Summer"'],
                ["success", 'Asset moved to folder "Summer"'],
                ["success", '2 assets moved to folder "Summer"'],
            ][taken],
        ])
        // The counts with no search beside them, so the assets are named
        assert.deepEqual(
            done.find(([name]) => name === "reloadNav"),
            ["reloadNav", { assetIds: ["A", "B"] }],
        )
    }
})

test("The cells of a move of picked assets by its dialog leave the results of a folder that is not on the path its tree gave", async () => {
    for (const [folderId, left] of [
        ["winter", ["C"]],
        ["trips", ["A", "B", "C"]],
        ["summer", ["A", "B", "C"]],
    ]) {
        grid = ["A", "B", "C"]
        await openMoveOfPicked(`view=repository&folderId=${folderId}`)
        await answer(submit(), toSummer(2))
        assert.deepEqual(grid, left, folderId)
    }
})

test("A move of picked assets by its dialog leaves the External ones picked and in the grid, as their cells say, and follows up the others alone", async () => {
    external = ["X", "folded"]
    grid = ["A", "X", "C"]
    at("view=repository&folderId=winter")
    for (const id of ["A", "X", "folded"]) selection().select(id)
    app.dispatch(events.batchMoveToFolderRequested)
    await answer()
    choose("root", "trips", "summer")
    const { header } = toSummer(1)
    await answer(submit(), { header: { ...header, external: 2 } })

    // The answer says how many it left and not which, so the one with no cell goes with the others
    assert.deepEqual(selection().toArray(), ["X"])
    assert.deepEqual(grid, ["X", "C"])
    assert.deepEqual(said, [
        [
            "warning",
            'Asset moved to folder "Summer"; 2 assets are in External folders and cannot be moved',
        ],
    ])
    assert.deepEqual(
        done.find(([name]) => name === "reloadNav"),
        ["reloadNav", { assetIds: ["A", "folded"] }],
    )
})

test("A move over a search by its dialog, answered late, keeps what was selected since on other results, with their grid", async () => {
    await openWhole(batchOps.move, {
        event: events.batchMoveToFolderRequested,
    })
    const request = submit()
    closeModal()
    at("view=repository&folderId=trips")
    selection().select("A")
    await answer(request, toSummer(1234))

    assert.deepEqual(selection().toArray(), ["A"])
    assert.deepEqual(searches(), [])
    assert.deepEqual(done, [["refreshCounts", undefined]])
    assert.deepEqual(said, [
        ["success", '1234 assets moved to folder "Summer"'],
    ])
})

/** The folders a move to Lisbon is said to have adopted */
const namesOf = (adopted) => (adopted ? ["Lisbon"] : [])

/** What the server answers a move of `taken` assets to Lisbon, a folder added with it, or a Triaged one `adopted` */
const toNewLisbon = (adopted = false, taken = 2) => ({
    header: {
        taken,
        duplicates: 0,
        name: "Lisbon",
        newFolder: { id: "lisbon", adoptedNames: namesOf(adopted) },
    },
})

/** The folders announced as added */
const announced = () =>
    done.filter(([name]) => name === "folderAdded").map(([, detail]) => detail)

for (const [form, openMove] of [
    ["picked assets", () => openMoveOfPicked()],
    [
        "a whole search",
        () =>
            openWhole(batchOps.move, {
                event: events.batchMoveToFolderRequested,
            }),
    ],
]) {
    /** The request of a move to Lisbon, a new folder in trips */
    const submitToNewLisbon = async () => {
        await openMove()
        newFolderIn("root", "trips").type("Lisbon")
        done = []
        said = []
        return submit()
    }

    test(`A folder added with a move of ${form} is announced once, in its parent and after the counts reload, and one that was there never`, async () => {
        for (const adopted of [false, true]) {
            await answer(await submitToNewLisbon(), toNewLisbon(adopted))

            assert.deepEqual(announced(), [
                { parentId: "trips", adoptedNames: namesOf(adopted) },
            ])
            // So the counts' refresh of the tree stands down for the reload the announcement starts
            assert.ok(done.length > 1)
            assert.equal(done.at(-1)[0], "folderAdded")
            failAll()
        }

        // Also where a new one was named first and another folder chosen then
        await submitToNewLisbon()
        failAll()
        choose("root", "trips", "summer")
        await answer(submit(), toSummer(2))
        assert.deepEqual(announced(), [])
        assert.ok(done.length > 0)
    })

    test(`A Triaged folder adopted with a move of ${form} is said after the move, under another explorer tab too, and a folder added is not`, async () => {
        const moved = ["success", '2 assets moved to folder "Lisbon"']
        for (const [adopted, expected] of [
            [false, [moved]],
            [
                true,
                [
                    moved,
                    [
                        "success",
                        'Triaged folder "Lisbon" already existed and is now in Browse',
                    ],
                ],
            ],
        ]) {
            await answer(await submitToNewLisbon(), toNewLisbon(adopted))
            assert.deepEqual(said, expected)
            failAll()
        }
    })

    test(`A folder added with a move of ${form} is announced also where its dialog has closed and other results landed, whose picks stay`, async () => {
        const request = await submitToNewLisbon()
        closeModal()
        at("view=repository&folderId=winter")
        selection().select("C")
        await answer(request, toNewLisbon())

        assert.deepEqual(announced(), [{ parentId: "trips", adoptedNames: [] }])
        assert.deepEqual(selection().toArray(), ["C"])
        assert.deepEqual(searches(), [])
    })

    test(`A folder added or adopted with a move of ${form} is a Recent destination, not its parent, and none where nothing moved`, async () => {
        for (const adopted of [false, true]) {
            globalThis.localStorage = keepingStorage()
            for (const [taken, expected] of [
                [0, []],
                [2, ["lisbon"]],
            ]) {
                await answer(
                    await submitToNewLisbon(),
                    toNewLisbon(adopted, taken),
                )
                assert.deepEqual(readRecentDestinations("library"), expected)
                failAll()
            }
        }
    })
}

test("Of everything done to a whole search a move alone makes a Recent destination, its folder, by either of its dialogs, where it took any asset", async () => {
    for (const ask of asks) {
        globalThis.localStorage = keepingStorage()
        const destinations = ask.op === batchOps.move ? ["summer"] : []
        for (const [count, expected] of [
            [0, []],
            [3, destinations],
        ]) {
            at("view=repository")
            await openWhole(ask.op, ask)
            await answer(submit(), {
                header: { taken: count, added: count, duplicates: 0 },
            })
            assert.deepEqual(
                readRecentDestinations("library"),
                expected,
                ask.event,
            )
            failAll()
        }
    }
})

/** The ways to move assets to a folder by a dialog, each opening it with the folder `path` ends in as the one moved to */
const movesByDialog = {
    "a drop after Select all": (...path) =>
        openWhole(batchOps.move, {
            event: events.assetMoved,
            detail: { folderId: path.at(-1), assetId: "C" },
        }),
    "the dialog of a whole search": async (...path) => {
        await openWhole(batchOps.move, {
            event: events.batchMoveToFolderRequested,
        })
        choose(...path)
    },
    "the dialog of picked assets": async (...path) => {
        await openMoveOfPicked()
        choose(...path)
    },
}

test("The folders moved to by any of the dialogs are their Library's Recent destinations, the last one first, the root folder as any other", async () => {
    const [byDrop, bySearch, byPicked] = Object.values(movesByDialog)
    for (const [open, path, expected] of [
        [byPicked, ["root", "trips"], ["trips"]],
        [byDrop, ["root", "summer"], ["summer", "trips"]],
        [bySearch, ["root"], ["root", "summer", "trips"]],
        [byPicked, ["root", "summer"], ["summer", "root", "trips"]],
        [byDrop, ["root"], ["root", "summer", "trips"]],
        [bySearch, ["root", "trips"], ["trips", "root", "summer"]],
        [byPicked, ["root"], ["root", "trips", "summer"]],
    ]) {
        await open(...path)
        await answer(submit(), { header: { taken: 1, duplicates: 0 } })
        assert.deepEqual(readRecentDestinations("library"), expected)
        failAll()
    }

    Alpine.store(Const.context.repoId, "other")
    await byDrop("root", "harbor")
    await answer(submit(), { header: { taken: 1, duplicates: 0 } })
    assert.deepEqual(readRecentDestinations("other"), ["harbor"])
    assert.deepEqual(readRecentDestinations("library"), [
        "root",
        "trips",
        "summer",
    ])
})

for (const [way, open] of Object.entries(movesByDialog)) {
    test(`A move by ${way} makes a Recent destination once it is done: not as its folder is chosen, nor where it is refused, and also where its dialog has closed`, async () => {
        await open("root", "summer")
        await answer(submit(), { status: 409 })
        assert.equal(isOpen(), true)
        assert.deepEqual(readRecentDestinations("library"), [])

        const request = submit()
        closeModal()
        assert.deepEqual(readRecentDestinations("library"), [])
        await answer(request, { header: { taken: 1, duplicates: 0 } })
        assert.deepEqual(readRecentDestinations("library"), ["summer"])
    })

    test(`What follows a move by ${way} goes on where the browser keeps no Recent destination`, async () => {
        await open("root", "summer")
        globalThis.localStorage = refusingStorage()
        done = []
        await answer(submit(), toSummer(1))

        assert.equal(isOpen(), false)
        assert.equal(selection().isEmpty, true)
        assert.deepEqual(said, [["success", 'Asset moved to folder "Summer"']])
        assert.ok(done.length > 0)
    })
}

test("The cells of a move of picked assets to a folder added with it stay in the results of that folder, which can be one adopted, and of those above it", async () => {
    for (const [folderId, left] of [
        ["lisbon", ["A", "B", "C"]],
        ["trips", ["A", "B", "C"]],
        ["winter", ["C"]],
    ]) {
        grid = ["A", "B", "C"]
        await openMoveOfPicked(`view=repository&folderId=${folderId}`)
        newFolderIn("root", "trips").type("Lisbon")
        await answer(submit(), toNewLisbon(true))
        assert.deepEqual(grid, left, folderId)
    }
})

test("A folder announced as added has every branch of the explorer down to it expanded, and no other", async () => {
    // With no list of them on the page nothing is fetched, so the tree stays the one given here, every branch collapsed
    const parents = {
        root: null,
        trips: "root",
        summer: "trips",
        winter: "root",
    }
    for (const [folderId, parentFolderId] of Object.entries(parents)) {
        const isRoot = String(parentFolderId === null)
        const folderEl = element({
            dataset: { folderId, parentFolderId, isRoot },
        })
        folderEl.setAttribute(Const.attributes.numOfChildren, "1")
        Object.assign(explorer, {
            [`folder-${folderId}`]: folderEl,
            [`folderName-${folderId}`]: element({ innerText: folderId }),
            [`folder-icon-${folderId}`]: element(),
            [`children-${folderId}`]: element({ style: { display: "none" } }),
        })
    }

    app.dispatch(events.folderAdded, { parentId: "summer", adoptedNames: [] })
    await turn()

    const isOnShow = (folderId) =>
        explorer[`children-${folderId}`].style.display !== "none"
    assert.deepEqual(Object.keys(parents).filter(isOnShow), ["trips", "summer"])
})

test("What follows a folder announced as added waits for the latest reload of the tree, where another supersedes its own", async () => {
    explorer = { rootFolderList: element() }
    app.dispatch(events.folderAdded, {
        parentId: "trips",
        adoptedNames: ["Lisbon"],
    })
    app.dispatch(events.folderRenamed)
    const [failFirst, failLatest] = failTree

    failFirst(new Error("superseded"))
    await turn()
    assert.deepEqual(said, [])

    failLatest(new Error("refused"))
    await turn()
    assert.deepEqual(said, [
        ["error", "Failed to load folder tree"],
        [
            "success",
            'Triaged folder "Lisbon" already existed and is now in Browse',
        ],
    ])
})

test("The Triaged folders an add adopted are said together, in one message", async () => {
    for (const [adoptedNames, expected] of [
        [[], []],
        [
            ["Trips"],
            ['Triaged folder "Trips" already existed and is now in Browse'],
        ],
        [
            ["Trips", "Work"],
            [
                'Triaged folders "Trips" and "Work" already existed and are now in Browse',
            ],
        ],
        [
            ["Trips", "Work", "Salt, pepper"],
            [
                'Triaged folders "Trips", "Work" and "Salt, pepper" already existed and are now in Browse',
            ],
        ],
    ]) {
        said = []
        app.dispatch(events.folderAdded, { parentId: "root", adoptedNames })
        await turn()
        assert.deepEqual(
            said,
            expected.map((message) => ["success", message]),
        )
    }
})

/** The ops confirmed on picked assets, each with its event and what is said of it over two assets, one and none */
const onPicked = [
    {
        op: "purge",
        event: events.batchAssetsPurged,
        two: "2 assets permanently deleted",
        one: "Asset permanently deleted",
        none: "No assets permanently deleted",
    },
    {
        op: "restore",
        event: events.batchAssetsRestored,
        two: "2 assets restored",
        one: "Asset restored",
        none: "No assets restored",
    },
]

/** The op of `event` on picked A and B asks for its dialog over the Trash, which opens */
async function openOnPicked(event) {
    at("view=trashbin")
    selection().select("A")
    selection().select("B")
    app.dispatch(event)
    await answer()
    assert.equal(isOpen(), true)
    return opened.at(-1)
}

for (const { op, event, two, one, none } of onPicked) {
    test(`A ${op} of picked assets sends nothing to carry it out until its dialog is submitted, and a refusal leaves them picked`, async () => {
        at("view=trashbin")
        selection().select("A")
        selection().select("B")
        app.dispatch(event)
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

    test(`A ${op}'s answer takes those its dialog named off the grid and the Selection, whatever was picked since, and searches for nothing`, async () => {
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
            await openOnPicked(event)
            const request = submit()
            meanwhile()
            done = []
            said = []
            await answer(request, { header: { taken: 2, duplicates: 0 } })

            assert.equal(isOpen(), false)
            assert.deepEqual(selection().toArray(), picked)
            assert.equal(selection().isAll, isAll)
            assert.deepEqual(searches(), [])
            assert.deepEqual(said, [["success", two]])
            // The counts with no search beside them, so the assets are named
            assert.deepEqual(
                done.find(([name]) => name === "reloadLocationCounts"),
                ["reloadLocationCounts", { assetIds: ["A", "B"] }],
            )
        }
    })

    test(`A ${op} whose dialog left an asset out sends the others alone, and its answer takes every picked one off the grid and the Selection`, async () => {
        leftTrash = ["A"]
        const formEl = await openOnPicked(event)
        const field = () => formEl.fields['input[name="assetIds"]'].value
        assert.equal(field(), "B")

        const request = submit()
        assert.equal(field(), "B")
        await answer(request, { header: { taken: 1, duplicates: 0 } })

        assert.equal(selection().isEmpty, true)
        assert.deepEqual(said, [["success", one]])
        assert.deepEqual(
            done.find(([name]) => name === "reloadLocationCounts"),
            ["reloadLocationCounts", { assetIds: ["A", "B"] }],
        )
        assert.deepEqual(searches(), [])
    })

    test(`A ${op} of picked assets that took one of them, or none, says the server's number, and every picked one leaves all the same`, async () => {
        for (const [taken, message] of [
            [1, ["success", one]],
            [0, ["warning", none]],
        ]) {
            said = []
            await openOnPicked(event)
            await answer(submit(), { header: { taken, duplicates: 0 } })

            assert.deepEqual(said, [message])
            assert.equal(selection().isEmpty, true)
            assert.deepEqual(searches(), [])
        }
    })

    test(`A ${op} with none of the picked assets in the Trash any more searches for its results again once its dialog closes, and not before`, async () => {
        leftTrash = ["A", "B"]
        // A later search that failed is not the one on show
        await openOnPicked(event)
        searchParams().merge({ folderId: "summer" })
        await turn()
        assert.deepEqual(searches(), [])

        closeModal()
        await turn()
        assert.deepEqual(searches(), ["view=trashbin"])
        assert.deepEqual(said, [])

        // The results land, and nothing is left to take: no other search follows
        failAll()
        land("view=trashbin")
        closeModal()
        await turn()
        assert.deepEqual(searches(), [])
    })
}

const STAYED = "1 not restored: an asset with the same content exists"

test("A restore of picked assets that left some in the Trash unpicks them and searches again, since the answer does not say which stayed", async () => {
    for (const [taken, message] of [
        [1, `Asset restored; ${STAYED}`],
        [0, STAYED],
    ]) {
        for (const meanwhile of [() => {}, () => closeModal()]) {
            said = []
            done = []
            failAll()
            await openOnPicked(events.batchAssetsRestored)
            const request = submit()
            meanwhile()
            await answer(request, { header: { taken, duplicates: 1 } })

            assert.equal(isOpen(), false)
            assert.equal(selection().isEmpty, true)
            assert.deepEqual(searches(), ["view=trashbin"])
            assert.deepEqual(said, [["warning", message]])
            // The search renders every cell anew, so no TODO row is read beside it
            assert.deepEqual(done, [["refreshCounts", { assetIds: NONE }]])
        }
    }
})

test("That restore's late answer keeps what was selected since, on the same results too, with the grid, and reloads the counts alone", async () => {
    for (const select of [
        () => selection().select("C"),
        () => selection().selectAll(),
        () => {
            at("view=repository")
            selection().select("C")
        },
    ]) {
        done = []
        await openOnPicked(events.batchAssetsRestored)
        const request = submit()
        closeModal()
        select()
        // Picked beside A and B on the same results, C alone is left
        const { isAll } = selection()
        await answer(request, { header: { taken: 1, duplicates: 1 } })

        assert.equal(selection().isAll, isAll)
        assert.deepEqual(selection().toArray(), isAll ? [] : ["C"])
        assert.deepEqual(searches(), [])
        assert.deepEqual(done, [["refreshCounts", undefined]])
    }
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
        await openOnPicked(events.batchAssetsPurged)
        meanwhile()
        await turn()
        assert.equal(isOpen(), false)
        assert.deepEqual(searches(), [])
        elements.content.classList.remove("htmx-request")
    }

    for (const left of [[], ["A"]]) {
        leftTrash = left
        await openOnPicked(events.batchAssetsPurged)
        closeModal()
        await turn()
        assert.deepEqual(searches(), [])
        assert.deepEqual(selection().toArray(), ["A", "B"])
    }
})

test("Any op over results that hold nothing for it any more searches for them again once its dialog closes", async () => {
    findsNone = true
    for (const { event, detail } of asks) {
        at("view=repository")
        selection().selectAll()
        app.dispatch(event, detail)
        await answer()
        assert.equal(isOpen(), true, event)
        assert.deepEqual(searches(), [], event)

        closeModal()
        await turn()
        assert.deepEqual(searches(), ["view=repository"], event)
        failAll()
    }
    assert.deepEqual(said, [])
})

test("Where External assets are all the results hold, the dialog of a move and of a recycle leaves the Selection and the results be", async () => {
    findsNone = true
    findsExternal = true
    for (const { op, event, detail } of asks) {
        if (op !== batchOps.move && op !== batchOps.recycle) continue
        at("view=repository")
        selection().selectAll()
        selection().toggleExclusion("A")
        app.dispatch(event, detail)
        await answer()
        assert.equal(isOpen(), true, event)

        closeModal()
        await turn()
        assert.deepEqual(searches(), [], event)
        assert.equal(selection().isAll, true)
        assert.deepEqual(selection().excludedIds(), ["A"])
    }
})

test("Where the Exclusions are all the results hold, a dialog of nothing leaves them and the results be", async () => {
    findsNone = true
    for (const [total, searchesAfter] of [
        [{ count: 2, isCapped: false }, []],
        // One more was there to take, and has gone, or more match than were counted
        [{ count: 3, isCapped: false }, ["view=repository"]],
        [{ count: 2, isCapped: true }, ["view=repository"]],
    ]) {
        at("view=repository")
        Alpine.store(Const.state.resultsTotal, total)
        selection().selectAll()
        selection().toggleExclusion("A")
        selection().toggleExclusion("B")
        recycle()
        await answer()
        assert.equal(isOpen(), true)

        closeModal()
        await turn()
        assert.deepEqual(searches(), searchesAfter)
        assert.deepEqual(selection().excludedIds(), ["A", "B"])
        failAll()
    }
})

test("Once the recycle bin is purged nothing is selected, since the results have left the page with it", () => {
    at("view=trashbin")
    for (const select of [
        () => selection().selectAll(),
        () => selection().select("A"),
    ]) {
        select()
        app.dispatch(events.trashPurged)
        assert.equal(selection().isEmpty, true)
    }
})

for (const { event, count, reloads, added } of [
    {
        event: events.batchAddToAlbumRequested,
        count: "reloadAlbumCounts",
        // An album membership changes no TODO row
        reloads: () => undefined,
        added: (what) => `${what} added to album "Lisbon"`,
    },
    {
        event: events.batchAddToLocationRequested,
        count: "reloadLocationCounts",
        // Over a whole search none is named, where an empty list would read no row
        reloads: (assetIds) => ({ assetIds }),
        added: (what) => `${what} added to location "Lisbon"`,
    },
]) {
    const openAdd = async () => {
        app.dispatch(event)
        await answer()
        assert.equal(isOpen(), true)
        return submit()
    }
    /** What the open dialog says it adds, for its answer */
    const detail = () => JSON.parse(opened.at(-1).dataset.appSuccessDetail)

    test(`An add by ${event} over a search reports the server's number, ends the all state it was made in, and leaves what was selected since`, async () => {
        at("view=repository&folderId=trips")
        selection().selectAll()
        const whole = await openAdd()
        assert.deepEqual(detail().search, {
            view: "repository",
            folderId: "trips",
        })
        assert.equal("assetIds" in detail(), false)
        await answer(whole, { header: { added: 1231 } })
        assert.equal(selection().isEmpty, true)
        assert.deepEqual(said, [["success", added("1231 assets")]])
        assert.deepEqual(done, [[count, reloads(undefined)]])
        assert.deepEqual(searches(), [])

        selection().selectAll()
        const late = await openAdd()
        closeModal()
        at("view=repository")
        selection().selectAll()
        await answer(late, { header: { added: 3 } })
        assert.equal(selection().isAll, true)

        const second = await openAdd()
        closeModal()
        selection().reset()
        selection().select("A")
        await answer(second, { header: { added: 3 } })
        assert.deepEqual(selection().toArray(), ["A"])
    })

    test(`An add by ${event} of picked assets names and unpicks those alone, and changes nothing after Select all`, async () => {
        selection().select("A")
        selection().select("B")
        const request = await openAdd()
        assert.deepEqual(detail().assetIds, ["A", "B"])
        assert.equal("search" in detail(), false)

        // Picked once the dialog was submitted and closed, before the answer
        closeModal()
        selection().select("C")
        await answer(request, { header: { added: 2 } })
        assert.deepEqual(selection().toArray(), ["C"])
        assert.deepEqual(said, [["success", added("2 assets")]])
        assert.deepEqual(done, [[count, reloads(["A", "B"])]])

        const late = await openAdd()
        closeModal()
        selection().selectAll()
        await answer(late, { header: { added: 1 } })
        assert.equal(selection().isAll, true)
    })
}

test("Every op's dialog is asked for through the one check, whatever asks", async () => {
    at("view=repository&albumId=best&locationId=lisbon")
    const ops = new Set()
    for (const { op, event, detail } of asks) {
        selection().selectAll()
        app.dispatch(event, detail)
        assert.equal(out[0].ctx.values.op, op)
        ops.add(op)
        selection().reset()
        await answer()
        assert.deepEqual(opened, [], event)
        assert.deepEqual(out, [], event)
    }
    assert.deepEqual(ops, new Set(Object.values(batchOps)))
})
