/**
 * A Batch op's dialog against the page it was asked from: no dialog confirms an op on other assets than
 * the page shows as selected, whatever changes while the server answers (`js/assets/batch-op.js`) or while
 * the dialog is open (`js/common/modal.js`); and what follows an op it confirmed (`js/listeners/`): the
 * message (`js/assets/asset-actions.js`), the Selection, the search run again and the rows read again
 * (`js/assets/after-change.js`), the announcement of a folder a move added and the Recent
 * destination a move makes (`js/assets/recent-destinations.js`), also where the answer comes once the dialog is
 * closed; and what `peopleChanged` reloads of Triage (`js/listeners/triage.js`). The modules are the page's own, the
 * dialogs' lifecycle among them (`js/listeners/dialogs.js`), on stand-ins for the document, for the elements of the
 * modal host, the grid and the explorer, and for the browser's storage; the stores are Alpine's own. The stand-in for
 * htmx holds every request until a test answers it, and tells of it by htmx's own events. Run by `make test-js`.
 */
import { beforeEach, mock, test } from "node:test"
import assert from "node:assert/strict"
import {
    EVERY_COUNT,
    keepingStorage,
    notingReloads,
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
/**
 * What the page was asked to reload, the folders announced and each read of the album or the Location list, in
 * order, each as its name and what it was asked for
 */
let done = []
/** The TODO rows read from the server, each as the assets asked for */
let todosRead = []
/** What the user was told, each as its type and its text */
let said = []
/** The action of each message, and the Undos sent */
let offered = []
let undone = []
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
/** Answers the matches of a Describe search asked of the server */
let list = null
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
    http: {
        get: (url) =>
            new Promise((land, fail) => {
                if (url.endsWith("/strong-matches")) {
                    list = (...ids) =>
                        land({
                            data: {
                                matches: ids.map((id) => ({ id, hidden: 0 })),
                            },
                        })
                    return
                }
                if (url.endsWith("/album/r/library/list")) {
                    done.push(["albumList"])
                }
                if (url.endsWith("/location/r/library/list")) {
                    done.push(["locationList"])
                }
                failTree.push(fail)
            }),
        // An Undo, or the TODO rows, answered with none
        post: async (url, { undo, assetIds }) => {
            if (url.startsWith("/api/undo/")) {
                undone.push(undo)
                return { data: { isUndone: true, back: 1, left: 0 } }
            }
            todosRead.push(assetIds)
            return { data: "" }
        },
    },
})
globalThis.Document = class {}
globalThis.HTMLTemplateElement = class {}
globalThis.DOMParser = class {
    parseFromString = () => ({ querySelectorAll: () => [] })
}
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
        // Each is named by the selector of its ID, or is the element itself
        const named = (ref) =>
            typeof ref === "string"
                ? Object.assign(elements[ref.slice(1)], { id: ref.slice(1) })
                : ref
        return send(
            {
                ...options,
                method,
                target: named(target),
                sourceElement: named(source ?? target),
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
const { createAfterChange } =
    await import("../../altitude/static/js/assets/after-change.js")
const { createAssetActions } =
    await import("../../altitude/static/js/assets/asset-actions.js")
const { createUndoAction } =
    await import("../../altitude/static/js/assets/undo.js")
const { readRecentDestinations, recordRecentDestination } =
    await import("../../altitude/static/js/assets/recent-destinations.js")
const { bindDialogOpeners } =
    await import("../../altitude/static/js/fragments/dialog-openers.js")
const { hydrateModalFragment } =
    await import("../../altitude/static/js/fragments/modal.js")
const { removeAssetsFromGrid } =
    await import("../../altitude/static/js/search-results/cell-removal.js")
const { createSelectedAssetsStore } =
    await import("../../altitude/static/js/search-results/selection.js")
const { TRIAGE_TODOS_FIELD } =
    await import("../../altitude/static/js/search-results/metadata-fields.js")
const { ALL } =
    await import("../../altitude/static/js/search-results/row-refresh.js")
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

const { afterChange, afterResultsReplaced } = createAfterChange({
    removeFromGrid: removeAssetsFromGrid,
    reloads: notingReloads((...asked) => done.push(asked)),
})
const undoAction = createUndoAction({ context, afterChange })
const app = {
    context,
    dispatch: (name, detail = {}) =>
        document.body.dispatchEvent(new CustomEvent(name, { detail })),
    afterChange,
    afterResultsReplaced,
    undoAction,
    assetActions: createAssetActions({ context, afterChange, undoAction }),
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
    "set-location": {
        kind: "set-location",
        success: events.assetsSetToLocation,
    },
    "shift-date": {
        kind: "shift-date",
        success: events.batchOpDone,
    },
    "edit-fields": {
        kind: "edit-fields",
        success: events.batchOpDone,
    },
    // It changes nothing, so it announces nothing
    export: { kind: "export" },
}

/**
 * The dialog that answers a request to confirm `op`: an add, a move with no folder, a date shift, a change of fields and an Export
 * have their own, and so has a set date, whose form the page treats as a confirmation
 */
function dialogOf({ op, targetId }) {
    const ownDialogs = {
        ...(targetId ? {} : { move: "move-to-folder" }),
        addToAlbum: "add-to-album",
        setLocation: "set-location",
        shiftDate: "shift-date",
        editFields: "edit-fields",
        export: "export",
    }
    return ownDialogs[op] ?? "confirm"
}

/** The row of a field in the dialog of a change of fields, set to take its values from the assets */
function clearedRow() {
    const partEl = element({
        dataset: { appEditPart: "clear" },
        querySelector: () => null,
        querySelectorAll: () => [],
    })
    return element({
        dataset: { appEditField: "rating" },
        querySelector: (selector) =>
            ({
                ".field .name": element({ textContent: "Rating" }),
                select: element(),
                "[data-app-edit-part]:not([hidden])": partEl,
            })[selector] ?? null,
        querySelectorAll: () => [partEl],
    })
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
        "#locationFields": element(),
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
                          before: ({ children: [, listEl] }) =>
                              (formEl.recent = { listEl }),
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
        ...(kind === "shift-date" && !isOfNone
            ? {
                  '[type="datetime-local"]': element({
                      defaultValue: "2024-02-28T23:30",
                      value: "2024-02-28T23:30",
                  }),
                  output: element(),
                  '[type="submit"]': element(),
              }
            : {}),
        ...(kind === "edit-fields" ? { '[type="submit"]': element() } : {}),
        'input[name="assetIds"]': isOfPicked
            ? { value: inTrash?.join(",") ?? "" }
            : null,
    }
    const formEl = element({
        asked: values,
        fields,
        ...(kind === "edit-fields"
            ? {
                  elements: {
                      changes: element(),
                      assetIds: fields['input[name="assetIds"]'],
                  },
                  querySelectorAll: () => (isOfNone ? [] : [clearedRow()]),
              }
            : {}),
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
                success === events.batchOpDone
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
        op: batchOps.setLocation,
        event: events.assetSetToLocation,
        detail: { locationId: "lisbon", assetId: "C" },
    },
    { op: batchOps.setLocation, event: events.batchSetLocationRequested },
    { op: batchOps.sort, event: events.sortOutOfTriageRequested },
    { op: batchOps.shiftDate, event: events.batchShiftDateRequested },
    { op: batchOps.setDate, event: events.batchSetDateRequested },
    { op: batchOps.editFields, event: events.batchEditFieldsRequested },
    { op: batchOps.export, event: events.batchExportRequested },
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

/** The rows the page was asked to read again, each as its kind and the assets */
const rowsRead = () => done.filter(([name]) => name.endsWith("Rows"))

/** The rows of every loaded cell, read again */
const EVERY_LOCATION_ROW = [
    ["todoRows", ALL],
    ["locationRows", ALL],
]
const EVERY_ROW = [...EVERY_LOCATION_ROW, ["dateRows", ALL]]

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
    Alpine.store(Const.state.currentView, {
        isTriageView: () => false,
        isTrashBinView: () => false,
    })
    Alpine.store(Const.state.snackbar, {
        add(type, message, action) {
            said.push([type, message])
            offered.push(action)
        },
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
    todosRead = []
    said = []
})

test("The requested dialog opens after a grid page load or failed search when the selection is unchanged", async () => {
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
    test(`Only the current selection's dialog opens when ${what} during loading`, async () => {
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

test("Each further selection change requests the dialog again and preserves the move destination", async () => {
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
    test(`The pending dialog is discarded without a retry when ${what}`, async () => {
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

const LISTED = [{ id: "A", hidden: 0 }]

for (const [what, before, after] of [
    [
        "picked assets become listed matches",
        () => selection().replaceWith(["B"]),
        () => selection().replaceWithMatches(LISTED),
    ],
    [
        "listed matches become picked assets",
        () => selection().replaceWithMatches(LISTED),
        () => selection().replaceWith(["A", "B"]),
    ],
]) {
    test(`If ${what} while a target dialog loads, it neither opens nor is requested again`, async () => {
        for (const event of [
            events.batchMoveToFolderRequested,
            events.batchAddToAlbumRequested,
            events.batchSetLocationRequested,
        ]) {
            before()
            app.dispatch(event)
            after()

            await answer()
            assert.deepEqual(opened, [], event)
            assert.deepEqual(out, [], event)
        }
    })
}

const pressStrong = () => app.dispatch(events.selectStrongRequested)
const askToMove = () => app.dispatch(events.batchMoveToFolderRequested)

for (const [what, presses] of [
    ["requested", [pressStrong, askToMove]],
    ["opened", [askToMove, pressStrong]],
]) {
    test(`A dialog on picked assets ${what} while the matches are being listed stays open, and the list is dropped`, async () => {
        at("view=repository&describe=a+cactus")
        selection().select("A")
        presses.forEach((press) => press())
        await answer()
        assert.equal(isOpen(), true)
        assert.equal(selection().isListing, false)

        list("A", "B")
        await turn()
        assert.equal(isOpen(), true)
        assert.deepEqual(selection().toArray(), ["A"])
        assert.deepEqual(said, [])
    })
}

test("A list that a dialog dropped does not replace a newer list when its answer arrives late", async () => {
    at("view=repository&describe=a+cactus")
    selection().select("C")
    pressStrong()
    const listFirst = list
    askToMove()
    await answer()
    closeModal()
    pressStrong()

    listFirst("A", "B")
    await turn()
    assert.deepEqual(selection().toArray(), ["C"])
    list("A")
    await turn()
    assert.deepEqual(selection().toArray(), ["A"])
})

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
    test(`The sort dialog for an empty selection is discarded when ${what} during loading`, async () => {
        sortAll()
        change()

        await answer()
        assert.deepEqual(opened, [])
        assert.deepEqual(out, [])
    })
}

test("The sort dialog for an empty selection is requested again when its results reload", async () => {
    sortAll()
    land("view=triage")

    await answer()
    assert.deepEqual(opened, [])
    await answer()
    assert.equal(opened.length, 1)
    assert.equal(opened[0].asked.op, "sort")
})

test("Only the latest operation's dialog opens, and the older one is never requested again", async () => {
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
    events.batchSetLocationRequested,
    events.batchAssetsPurged,
    events.batchAssetsRestored,
    events.batchShiftDateRequested,
    events.batchSetDateRequested,
    events.batchEditFieldsRequested,
    events.batchExportRequested,
]

for (const event of pickedRequests) {
    test(`${event} opens no picked-assets dialog if the selection becomes empty or Select all is used before it loads`, async () => {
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
}

for (const [event, detail] of [
    ...pickedRequests.map((event) => [event]),
    // A drop of a picked asset on a field whose values are typed
    [events.fieldValueDropped, { field: { id: "notes" }, assetId: "A" }],
]) {
    test(`${event} requests a new dialog when the picked assets change and fills its form with the current picks`, async () => {
        selection().select("A")
        app.dispatch(event, detail)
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
    test(`The open dialog closes with an explanation when ${what}, before submission is possible`, async () => {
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

test("Clicking a closed dialog before the browser finishes hiding it sends no request", async () => {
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

test("The sort dialog for an empty selection closes when its results reload", async () => {
    sortAll()
    await answer()
    assert.equal(isOpen(), true)

    land("view=triage")
    await turn()
    assert.equal(isOpen(), false)
})

test("A picked-assets dialog closes when the picked assets change", async () => {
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

test("Loading another grid page or starting another search leaves the dialog open", async () => {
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

test("A dialog opened outside the results stays open when results change", async () => {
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

/** Presses a button that opens a dialog the page holds, as Empty Trash does, with no request */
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

test("A dialog already on the page can open while another dialog request is pending and stays open when it returns", async () => {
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

test("The dialog is busy while its submission is pending and clears that state on rejection or failure", async () => {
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
 * Each op its one dialog confirms, with the name of its folder, album or Location where the server gives one, and
 * whether it takes assets out of the Trash, so it can leave some there
 */
const reports = [
    { op: batchOps.move, name: "Summer", left: true },
    // The root folder has no name in the detail
    { op: batchOps.move, left: true },
    { op: batchOps.recycle },
    { op: batchOps.restore, left: true },
    { op: batchOps.purge },
    { op: batchOps.removeFromAlbum, name: `Ana's "best" <i>` },
    { op: batchOps.removeFromLocation, name: "Zürich 東京" },
    { op: batchOps.sort },
    { op: batchOps.shiftDate },
    { op: batchOps.setDate },
    { op: batchOps.editFields },
]

/** Each op with what asks for its dialog after Select all: a move is confirmed by two, a drop's and the one its folder is chosen in */
const confirmations = reports.flatMap((report) =>
    asks
        .filter(({ op }) => op === report.op)
        .map((ask) => ({ ...report, ask })),
)

test("One listener reports every operation confirmed by the shared dialog", () => {
    // Nor does it report an Export, which changes nothing and has no success event
    const {
        addToAlbum,
        setLocation,
        export: exporting,
        ...confirmed
    } = batchOps
    const ops = new Set(Object.values(confirmed))
    assert.deepEqual(new Set(reports.map(({ op }) => op)), ops)
    assert.deepEqual(new Set(confirmations.map(({ op }) => op)), ops)
    assert.ok(addToAlbum && setLocation && exporting)
})

for (const { op, ask, name, left } of confirmations) {
    const target = name ? ` (${name})` : ""

    test(`${op}${target} via ${ask.event} reports the server count once and omits success when no assets changed`, async () => {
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
        assert.deepEqual(
            said.map(([type]) => type),
            ["success", "success", "warning"],
        )
        const [, [, many], [, none]] = said
        assert.ok(many.includes("1231 assets"), many)
        if (name) {
            for (const [, message] of said) {
                assert.ok(message.includes(`"${name}"`), message)
            }
        }

        if (!left) {
            return
        }

        // Nothing is said to be done where every asset stayed in the Trash
        said = []
        await confirm(1, 1)
        await confirm(1231, 12)
        await confirm(0, 12)
        assert.deepEqual(
            said.map(([type]) => type),
            ["warning", "warning", "warning"],
        )
        const [, [, manyLeft], [, noneLeft]] = said
        assert.ok(manyLeft.startsWith(many), manyLeft)
        assert.match(manyLeft.slice(many.length), /\b12\b/)
        assert.match(noneLeft, /\b12\b/)
        assert.ok(!noneLeft.includes(none), noneLeft)
    })
}

// A change of fields leaves its assets in the results
const leavesResults = confirmations.filter(
    ({ op }) => op !== batchOps.editFields,
)

for (const ask of new Set(leavesResults.map(({ ask }) => ask))) {
    const { op, event } = ask

    test(`${op} via ${event} clears the Selection and reruns the search without reading rows, even when no assets changed`, async () => {
        const query = "view=triage&folderId=trips&sort=filename0"
        for (const taken of [1231, 0]) {
            at(query)
            selection().selectAll()
            selection().toggleExclusion("A")
            await openWhole(op, ask)
            await answer(submit(), { header: { taken, duplicates: 0 } })

            assert.equal(selection().isEmpty, true)
            assert.equal(selection().excludedCount, 0)
            assert.deepEqual(rowsRead(), [])
            assert.deepEqual(searches(), [query])
            done = []
            failAll()
        }
    })
}

test("When the last displayed asset leaves the grid, the displayed search runs again even if a newer search failed", () => {
    const query = "view=repository&folderId=trips"
    at(query)
    grid = ["A"]
    Alpine.store(Const.state.resultsTotal, {
        count: 1,
        isCapped: false,
        decrement(by) {
            this.count -= by
        },
    })
    searchParams().merge({ folderId: "gone" })

    removeAssetsFromGrid(["A"])

    assert.deepEqual(grid, [])
    assert.deepEqual(searches(), [query])
    assert.equal(searchParams().folderId, "trips")
})

test("An operation clears its Selection and reruns the search whether its dialog is open or closed", async () => {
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
        assert.deepEqual(rowsRead(), [])
    }
})

test("An operation on every listed match of a Describe search clears its Selection and reruns the search", async () => {
    const query = "view=repository&describe=people"
    for (const [event, choice] of [
        [events.batchAssetsRecycled],
        [events.batchMoveToFolderRequested, ["root", "summer"]],
    ]) {
        done = []
        failAll()
        at(query)
        selection().replaceWithMatches([
            { id: "A", hidden: 0 },
            { id: "B", hidden: 0 },
        ])
        app.dispatch(event)
        await answer()
        if (choice) {
            choose(...choice)
        }
        await answer(submit(), { header })

        assert.equal(selection().isEmpty, true, event)
        assert.deepEqual(searches(), [query], event)
        assert.deepEqual(rowsRead(), [], event)
    }
})

test("A late operation response preserves the newer grid and selection and reloads their rows", async () => {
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
        assert.deepEqual(rowsRead(), EVERY_ROW)
        assert.deepEqual(said, [["success", "1234 assets moved to Trash"]])
    }
})

test("The Move to folder dialog opens for the current selection and closes if it changes", async () => {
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

test("The Move to folder dialog enables its action after selection and shows the destination path", async () => {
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

test("Enter in the Move to folder filter never submits, even when a folder is selected", async () => {
    const formEl = await openWhole(batchOps.move, {
        event: events.batchMoveToFolderRequested,
    })
    assert.equal(formEl.fields['[type="submit"]'].disabled, false)

    const pressed = new Event("keydown", { cancelable: true })
    pressed.key = "Enter"
    formEl.fields['[type="search"]'].dispatchEvent(pressed)
    assert.equal(pressed.defaultPrevented, true)
})

test("Enter selects a folder or submits the already selected folder, and key repeat does neither", async () => {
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
        assert.equal(moveEl.disabled, true)
        assert.equal(pressEnter(nameEl), false)

        assert.deepEqual(out, [])
        closeModal()
        selection().reset()
    }
})

test("Naming a new folder enables Move, and the selected new folder row supplies the submitted name", async () => {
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

test("The Move to folder dialog shows Recent destinations still in the tree, newest first with their paths", async () => {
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
    await inEitherForm(({ fields }) => {
        assert.deepEqual(
            chips().map(({ radioEl }) => radioEl.value),
            ["summer", "root", "kyoto"],
        )
        const [summer, , kyoto] = chips()
        for (const [chipEl, path] of [
            [summer, "summer"],
            [kyoto, "trips › japan › kyoto"],
        ]) {
            assert.equal(chipEl.says, path)
            assert.equal(chipEl.title, path)
        }
        // Listed, none of them is chosen
        assert.equal(fields['[type="submit"]'].disabled, true)
    })
    assert.equal(readRecentDestinations("library").length, 4)
})

test("A Recent destination is a single choice and submits its folder without a new folder name", async () => {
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

test("Up from the filter focuses the latest Recent destination, then Enter selects or submits it", async () => {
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

test("Typing a filter leaves the selected folder and its announcement alone", async () => {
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

test("A rejected move restores the action state for the current folder choice", async () => {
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

test("Moving picked assets waits for confirmation, and a rejection leaves them picked", async () => {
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

test("A move of picked assets reports its count once and deselects only those picks without rerunning the search", async () => {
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
        assert.equal(said.length, 1)
        const [[type, message]] = said
        assert.equal(type, taken ? "success" : "warning")
        assert.ok(message.includes('"Summer"'), message)
        if (taken > 1) {
            assert.ok(message.includes(`${taken} assets`), message)
        }
        // No Location changed, so the TODO rows alone
        assert.deepEqual(rowsRead(), [["todoRows", ["A", "B"]]])
    }
})

test("A move removes affected cells from folder results outside the destination's path", async () => {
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

test("A move keeps skipped External assets picked and visible and updates only the other assets", async () => {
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
    assert.deepEqual(rowsRead(), [["todoRows", ["A", "folded"]]])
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

    test(`A move of ${form} announces a newly created folder once in its parent after refreshing counts`, async () => {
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

    test(`A move of ${form} reports an adopted Triaged folder even on another explorer tab`, async () => {
        for (const [adopted, expected] of [
            [false, ["success"]],
            [true, ["success", "success"]],
        ]) {
            await answer(await submitToNewLisbon(), toNewLisbon(adopted))
            assert.deepEqual(
                said.map(([type]) => type),
                expected,
            )
            for (const [, message] of said) {
                assert.ok(message.includes("Lisbon"), message)
            }
            failAll()
        }
    })

    test(`A move of ${form} announces a new folder after the dialog closes and preserves the newer results' selection`, async () => {
        const request = await submitToNewLisbon()
        closeModal()
        at("view=repository&folderId=winter")
        selection().select("C")
        await answer(request, toNewLisbon())

        assert.deepEqual(announced(), [{ parentId: "trips", adoptedNames: [] }])
        assert.deepEqual(selection().toArray(), ["C"])
        assert.deepEqual(searches(), [])
    })

    test(`A move of ${form} records the new or adopted folder as a Recent destination only if assets moved`, async () => {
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

test("Only a move that affects search results records a Recent destination, from either dialog", async () => {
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

test("Move dialogs record Recent destinations by Library, newest first, including the root folder", async () => {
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

test("The message of a change confirmed in a dialog offers the Undo from the server's answer, if any", async () => {
    const openNewFolder = async () => {
        await openMoveOfPicked()
        newFolderIn("root", "trips").type("Lisbon")
    }

    for (const [open, header] of [
        ...Object.values(movesByDialog).map((openMove) => [
            () => openMove("root", "summer"),
            toSummer(1).header,
        ]),
        // One that took nothing has still added its folder
        [openNewFolder, toNewLisbon(false, 0).header],
        [() => openWhole(batchOps.recycle), { taken: 1 }],
        [() => openWhole(batchOps.recycle), { taken: 1, external: 1 }],
        [() => openWhole(batchOps.addToAlbum), { added: 1 }],
        // One that added nothing has still made its album
        [
            () => openWhole(batchOps.addToAlbum),
            { added: 0, created: true, albumId: "new", name: "New" },
        ],
        [() => openWhole(batchOps.setLocation), { set: 1, replaced: 0 }],
        [() => openWhole(batchOps.removeFromAlbum), { taken: 1 }],
        [() => openWhole(batchOps.removeFromLocation), { taken: 1 }],
        [() => openWhole(batchOps.sort), { taken: 1 }],
        [() => openWhole(batchOps.shiftDate), { taken: 1 }],
        [() => openWhole(batchOps.setDate), { taken: 1 }],
        [() => openWhole(batchOps.editFields), { taken: 1 }],
    ]) {
        for (const [undo, expected] of [
            ["change-1", ["change-1"]],
            [undefined, []],
        ]) {
            offered = []
            undone = []
            await open()
            await answer(submit(), { header: { ...header, undo } })

            assert.equal(offered.length, 1)
            await offered[0]?.run()
            assert.deepEqual(undone, expected)
            failAll()
        }
    }
})

for (const [way, open] of Object.entries(movesByDialog)) {
    test(`A successful move via ${way} records its destination even if the dialog closed before the response`, async () => {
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

    test(`Move follow-up via ${way} still runs when the browser cannot store Recent destinations`, async () => {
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

test("Moving picked assets into a new or adopted folder keeps their cells in that folder's results and its ancestors' results", async () => {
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

test("Announcing a new folder expands only its path in the explorer", async () => {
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

test("Follow-up for a new folder waits for the latest tree reload", async () => {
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
    assert.deepEqual(
        said.map(([type]) => type),
        ["error", "success"],
    )
    assert.ok(said[1][1].includes("Lisbon"), said[1][1])
})

test("A single message lists all Triaged folders adopted by an add", async () => {
    for (const [adoptedNames, expected] of [
        [[], []],
        [["Trips"], ["“Trips” is now available in Browse."]],
        [
            ["Trips", "Work"],
            ["“Trips” and “Work” are now available in Browse."],
        ],
        [
            ["Trips", "Work", "Salt, pepper"],
            ["“Trips”, “Work” and “Salt, pepper” are now available in Browse."],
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

/** The ops confirmed on picked assets, each with its event and what is said of it over two assets */
const onPicked = [
    {
        op: "purge",
        event: events.batchAssetsPurged,
        two: "2 assets permanently deleted",
    },
    {
        op: "restore",
        event: events.batchAssetsRestored,
        two: "2 assets restored",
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

for (const { op, event, two } of onPicked) {
    test(`A ${op} of picked assets waits for confirmation, and a rejection leaves them picked`, async () => {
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

    test(`A ${op} removes the assets named in its dialog from the grid and Selection without rerunning the search`, async () => {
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
            assert.deepEqual(rowsRead(), [["todoRows", ["A", "B"]]])
        }
    })

    test(`A ${op} submits only the assets included by its dialog and removes all original picks from the grid and Selection`, async () => {
        leftTrash = ["A"]
        const formEl = await openOnPicked(event)
        const field = () => formEl.fields['input[name="assetIds"]'].value
        assert.equal(field(), "B")

        const request = submit()
        assert.equal(field(), "B")
        await answer(request, { header: { taken: 1, duplicates: 0 } })

        assert.equal(selection().isEmpty, true)
        assert.deepEqual(
            said.map(([type]) => type),
            ["success"],
        )
        assert.deepEqual(rowsRead(), [["todoRows", ["A", "B"]]])
        assert.deepEqual(searches(), [])
    })

    test(`A ${op} shows the server's count and removes every original pick even when at most one asset was affected`, async () => {
        for (const [taken, type] of [
            [1, "success"],
            [0, "warning"],
        ]) {
            said = []
            await openOnPicked(event)
            await answer(submit(), { header: { taken, duplicates: 0 } })

            assert.deepEqual(
                said.map(([type]) => type),
                [type],
            )
            assert.equal(selection().isEmpty, true)
            assert.deepEqual(searches(), [])
        }
    })

    test(`A ${op} with no picked assets still in Trash reruns the search only after its dialog closes`, async () => {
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

const STAYED = "1 skipped because identical assets already exist"

test("A partial restore clears the picked assets and reruns the search when the response does not identify which stayed in Trash", async () => {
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
            assert.deepEqual(rowsRead(), [])
        }
    }
})

/** Sets the date of the open date shift dialog, which opened on 2024-02-28T23:30; answers its output and its OK */
function dateLeftAt(value) {
    const { fields } = opened.at(-1)
    const dateEl = fields['[type="datetime-local"]']
    dateEl.value = value
    dateEl.dispatchEvent(new Event("input"))
    return { outputEl: fields.output, okEl: fields['[type="submit"]'] }
}

test("The date shift dialog says how much the date changed and allows OK only for a change", async () => {
    selection().select("A")
    app.dispatch(events.batchShiftDateRequested)
    await answer()
    assert.equal(opened[0].fields['[type="submit"]'].disabled, true)

    for (const [value, shift] of [
        ["2024-03-01T03:30", "+1 day, 4 hours"],
        ["2024-02-28T23:31", "+1 minute"],
        ["2024-02-28T22:28", "−1 hour, 2 minutes"],
        ["2023-02-26T23:30", "−367 days"],
        ["2024-03-02T00:31", "+2 days, 1 hour, 1 minute"],
    ]) {
        const { outputEl, okEl } = dateLeftAt(value)
        assert.equal(outputEl.value, shift)
        assert.equal(okEl.disabled, false)
    }

    for (const value of ["2024-02-28T23:30", ""]) {
        assert.equal(dateLeftAt("2024-02-28T23:31").okEl.disabled, false)
        const { outputEl, okEl } = dateLeftAt(value)
        assert.doesNotMatch(outputEl.value, /\d|NaN/)
        assert.equal(okEl.disabled, true)
    }
})

test("A date shift of picked assets reports the shift, clears the picked assets and reruns the search", async () => {
    const query = "view=repository&takenFrom=2024-02-28"
    at(query)
    selection().select("A")
    selection().select("B")
    app.dispatch(events.batchShiftDateRequested)
    await answer()
    dateLeftAt("2024-03-01T03:30")
    await answer(submit(), { header: { taken: 2, duplicates: 0 } })

    assert.equal(isOpen(), false)
    assert.deepEqual(said, [["success", "2 assets shifted by +1 day, 4 hours"]])
    assert.equal(selection().isEmpty, true)
    assert.deepEqual(searches(), [query])
    assert.deepEqual(rowsRead(), [])
})

test("A set date of picked assets or of listed strong matches unpicks them and reruns the search", async () => {
    const query = "view=repository&groupBy=dateTaken"
    for (const pick of [
        () => {
            selection().select("A")
            selection().select("B")
        },
        async () => {
            app.dispatch(events.selectStrongRequested)
            list("A", "B")
            await turn()
        },
    ]) {
        at(query)
        await pick()
        app.dispatch(events.batchSetDateRequested)
        assert.deepEqual(out[0].ctx.values, { op: "setDate", assetIds: "A,B" })
        await answer()
        await answer(submit(), { header: { taken: 2, duplicates: 0 } })

        assert.equal(isOpen(), false)
        assert.equal(selection().isEmpty, true)
        assert.deepEqual(searches(), [query])
        assert.deepEqual(rowsRead(), [])
        done = []
        failAll()
    }
})

test("An Export is asked for by the picked IDs alone or by the displayed search, and keeps the Selection", async () => {
    at("view=triage&folderId=trips&sort=filename0")
    const ask = async () => {
        app.dispatch(events.batchExportRequested)
        assert.equal(out[0].url, "/htmx/export/r/library/dialog")
        await answer()
        closeModal()
        await turn()
        return opened.at(-1).asked
    }

    selection().select("A")
    selection().select("B")
    assert.deepEqual(await ask(), { op: "export", assetIds: "A,B" })
    assert.deepEqual(selection().toArray(), ["A", "B"])

    selection().selectAll()
    selection().toggleExclusion("X")
    assert.deepEqual(await ask(), {
        op: "export",
        view: "triage",
        folderId: "trips",
        sort: "filename0",
        exceptIds: "X",
    })
    assert.equal(selection().isAll, true)
    assert.deepEqual(selection().excludedIds(), ["X"])
    assert.deepEqual([out, said, done], [[], [], []])
})

test("The search refresh is skipped after a newer search starts or lands, and when the purge dialog has eligible assets", async () => {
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

test("An operation with no remaining eligible results reruns the search after its dialog closes", async () => {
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

test("Move and recycle dialogs leave results and selection alone when there are only External assets", async () => {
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

test("A dialog for a search with every result excluded leaves the exclusions and results alone", async () => {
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

test("Purging Trash clears the selection and removes its results from the page", () => {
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

test("A folder delete and Empty Trash refresh every count, a Location delete its own, and each delete every loaded cell's rows", () => {
    for (const [event, detail, counts, rows] of [
        [events.folderDeleted, { id: "trips" }, EVERY_COUNT, EVERY_ROW],
        [events.trashPurged, undefined, EVERY_COUNT, []],
        [
            events.locationDeleted,
            { id: "lisbon" },
            ["locations", "triage"],
            EVERY_LOCATION_ROW,
        ],
    ]) {
        done = []
        app.dispatch(event, detail)
        assert.deepEqual(
            done,
            [...counts.map((count) => [count]), ...rows],
            event,
        )
    }
})

test("An add that created its album reloads the album list after the follow-up", () => {
    app.dispatch(events.assetsAddedToAlbum, {
        assetIds: ["A"],
        added: 1,
        name: "Fresh",
        created: true,
    })
    // The count read stands down for a reload of the list that starts after it
    assert.deepEqual(done, [["albums"], ["albumList"]])
})

test("A set that created or adopted a Location reloads the Location list once, and says when an existing one kept its pin", () => {
    explorer = { locationList: element() }
    const inItaly = { categoryId: "italy" }
    for (const { of, reloads = 1, keeps, type = "success" } of [
        { of: { set: 1 }, reloads: 0 },
        { of: { set: 0 }, reloads: 0, type: "warning" },
        { of: { set: 2, replaced: 1, created: true, ...inItaly } },
        { of: { set: 0, created: true }, type: "warning" },
        {
            of: { set: 2, adopted: true, ...inItaly },
            keeps: "pin and Category",
        },
        { of: { set: 1, replaced: 1, adopted: true }, keeps: "pin." },
        { of: { set: 0, adopted: true }, keeps: "pin.", type: "warning" },
    ]) {
        done = []
        said = []
        offered = []
        const undo = of.set > 0 || reloads ? { undo: "change" } : {}
        app.dispatch(events.assetsSetToLocation, {
            assetIds: ["A", "B"],
            locationId: "rome",
            name: "Rome",
            replaced: 0,
            categoryId: null,
            created: false,
            adopted: false,
            ...of,
            ...undo,
        })

        const what = JSON.stringify(of)
        const lists = done.filter(([name]) => name === "locationList")
        assert.equal(lists.length, reloads, what)
        assert.equal(said.length, 1, what)
        const [[tone, message]] = said
        assert.equal(tone, type, message)
        assert.ok(message.includes(`"Rome"`), message)
        assert.equal(message.includes("keeps its own"), Boolean(keeps), message)
        assert.ok(message.includes(keeps ?? ""), message)
        assert.equal(offered[0]?.label, undo.undo && "Undo", message)
    }
})

test("peopleChanged reloads the Triage summary and every loaded cell's TODO rows, unless it carries countsOnly", async () => {
    Alpine.store(Const.state.currentView, {
        isTriageView: () => true,
        isTrashBinView: () => false,
    })
    Alpine.store(
        Const.context.gridMetadataFields,
        new Set([TRIAGE_TODOS_FIELD]),
    )
    // The summary's host, found by its ID as the explorer's elements are
    explorer = { triageSummary: element() }
    explorer.triageSummary.setAttribute("hx-get", "/htmx/triage/summary")
    grid = ["A", "B"]
    const summaryReads = () =>
        out.filter(({ url }) => url === "/htmx/triage/summary").length

    app.dispatch(events.peopleChanged, { countsOnly: true })
    await turn()
    assert.equal(summaryReads(), 0)
    assert.deepEqual(todosRead, [])

    app.dispatch(events.peopleChanged)
    await turn()
    assert.equal(summaryReads(), 1)
    assert.deepEqual(todosRead, [["A", "B"]])
})

for (const { event, rows, answered, added } of [
    {
        event: events.batchAddToAlbumRequested,
        // An album membership changes no row
        rows: () => [],
        answered: (count) => ({ added: count }),
        added: (what) => `${what} added to album "Lisbon"`,
    },
    {
        event: events.batchSetLocationRequested,
        rows: (assetIds) => [
            ["todoRows", assetIds],
            ["locationRows", assetIds],
        ],
        answered: (count) => ({ set: count, replaced: 1 }),
        added: (what) =>
            `${what} set to Location "Lisbon". 1 had another Location.`,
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

    test(`An add via ${event} reports the count and clears the original Select all state while preserving newer selections`, async () => {
        at("view=repository&folderId=trips")
        selection().selectAll()
        const whole = await openAdd()
        assert.deepEqual(detail().search, {
            view: "repository",
            folderId: "trips",
        })
        assert.equal("assetIds" in detail(), false)
        await answer(whole, { header: answered(1231) })
        assert.equal(selection().isEmpty, true)
        assert.deepEqual(said, [["success", added("1231 assets")]])
        // Over a whole search no asset is named
        assert.deepEqual(rowsRead(), rows(ALL))
        assert.deepEqual(searches(), [])

        selection().selectAll()
        const late = await openAdd()
        closeModal()
        at("view=repository")
        selection().selectAll()
        await answer(late, { header: answered(3) })
        assert.equal(selection().isAll, true)

        const second = await openAdd()
        closeModal()
        selection().reset()
        selection().select("A")
        await answer(second, { header: answered(3) })
        assert.deepEqual(selection().toArray(), ["A"])
    })

    test(`An add via ${event} reports and clears its original picks and preserves a newer Select all state`, async () => {
        selection().select("A")
        selection().select("B")
        const request = await openAdd()
        assert.deepEqual(detail().assetIds, ["A", "B"])
        assert.equal("search" in detail(), false)

        // Picked once the dialog was submitted and closed, before the answer
        closeModal()
        selection().select("C")
        await answer(request, { header: answered(2) })
        assert.deepEqual(selection().toArray(), ["C"])
        assert.deepEqual(said, [["success", added("2 assets")]])
        assert.deepEqual(rowsRead(), rows(["A", "B"]))

        const late = await openAdd()
        closeModal()
        selection().selectAll()
        await answer(late, { header: answered(1) })
        assert.equal(selection().isAll, true)
    })
}

for (const [what, select] of [
    ["picked assets", () => selection().select("A")],
    ["a whole search", () => selection().selectAll()],
]) {
    test(`Results grouped by Location are searched again after a set of ${what}`, async () => {
        at("view=repository&groupBy=location")
        select()
        app.dispatch(events.batchSetLocationRequested)
        await answer()
        await answer(submit(), { header: { set: 1, replaced: 0 } })

        assert.equal(searches().length, 1)
    })
}

test("Every request for an operation dialog uses the same check", async () => {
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
