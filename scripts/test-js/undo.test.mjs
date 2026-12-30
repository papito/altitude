/**
 * The Undo on the message of a change to the Library (`altitude/static/js/assets/undo.js`): the request it sends, what the user is
 * told, and what the page updates after it; that the messages of the deletes and of a folder's move offer it
 * (`altitude/static/js/listeners/albums.js`, `folders.js`, `locations.js`); and the shortcut that presses it
 * (`altitude/static/js/global.js`). The snackbar, the stores, the search and the album list are the page's, on stand-ins for the
 * results pane, for htmx, which notes each search, and for the server. Run by `make test-js`.
 */
import { afterEach, beforeEach, test } from "node:test"
import assert from "node:assert/strict"
import { HttpError } from "../../altitude/static/js/http/client.js"
import {
    EVERY_COUNT,
    notingReloads,
    StandInElement,
    standInForBrowser,
} from "./stand-ins.mjs"

/** The Undos sent, each as its URL and body, and the one that waits for its answer */
let sent = []
let out = null
/** The searches sent, and the reloads asked for */
let searches = []
let done = []
/** What the server answers to a folder's move */
let moveAnswer = {}
/** The albums the server lists, and the page's elements by ID. The account's keys have to be there as the modules load */
let albums = []
let elements = { shortcutKeys: { textContent: '{"undo-change":["mod z"]}' } }

standInForBrowser({
    page: {
        createElement: () => new StandInElement(),
        getElementById: (id) => elements[id] ?? null,
    },
    http: {
        post(url, body) {
            sent.push([url, body])
            out = Promise.withResolvers()
            return out.promise
        },
        get: async () => ({ data: albums }),
        async put() {
            // The rows of the explorer go, as the tree is built again
            elements = {}
            return { status: 200, data: moveAnswer }
        },
    },
})
globalThis.matchMedia = () => ({ matches: true })
globalThis.htmx = {
    process() {},
    find: (selector) => elements[selector.slice(1)] ?? null,
    ajax(_method, url) {
        searches.push(url)
        return Promise.resolve()
    },
}

const js = "../../altitude/static/js/"
const { Alpine } = await import(`${js}lib/alpine.esm.min.js`)
const { Const } = await import(`${js}constants.js`)
const { context } = await import(`${js}context.js`)
const { createAfterChange } = await import(`${js}assets/after-change.js`)
const { createUndoAction } = await import(`${js}assets/undo.js`)
const { refreshAlbumCounts, reloadAlbumList } = await import(
    `${js}common/album-list.js`
)
const { createSnackbarStore, showErrorSnackBar, showSuccessSnackBar } =
    await import(`${js}common/snackbar.js`)
const { createSelectedAssetsStore } = await import(
    `${js}search-results/selection.js`
)
const { createSearchParamsStore } = await import(`${js}stores/search-params.js`)
const { registerAlbumListeners } = await import(`${js}listeners/albums.js`)
const { registerFolderListeners } = await import(`${js}listeners/folders.js`)
const { registerLocationListeners } = await import(
    `${js}listeners/locations.js`
)
await import(`${js}global.js`)

globalThis.ctx = context
Alpine.store(Const.context.repoId, "library")
Alpine.store(Const.state.searchParams, createSearchParamsStore())
Alpine.store(Const.state.selectedAssets, createSelectedAssetsStore())

const { afterChange } = createAfterChange({
    removeFromGrid() {},
    reloads: {
        ...notingReloads((...asked) => done.push(asked)),
        albums: () => {
            done.push(["albums"])
            refreshAlbumCounts("library")
        },
    },
})
const undoAction = createUndoAction({ context, afterChange })

const app = { context, afterChange, undoAction }
registerAlbumListeners(app)
registerFolderListeners(app)
registerLocationListeners(app)

const snackbar = () => Alpine.store(Const.state.snackbar)
const messages = () =>
    snackbar().items.map(({ type, message }) => [type, message])
/** `setTimeout` can be mocked */
const turn = () => new Promise((resolve) => setImmediate(resolve))

/** A change's message shows, and its Undo is pressed */
function pressUndo(...callbacks) {
    showSuccessSnackBar("Asset moved", undoAction("change-1", ...callbacks))
    snackbar().act(snackbar().shown[0].id)
}

/** The message of the change `name`, with its Undo */
const showChange = (name) => showSuccessSnackBar(name, undoAction(name))

/** Presses Ctrl+Z, and answers whether it was kept from the browser */
function pressKeys({ target = document, repeat = false } = {}) {
    const event = new Event("keydown", { cancelable: true })
    const press = { key: "z", ctrlKey: true, repeat, target }
    for (const [name, value] of Object.entries(press)) {
        Object.defineProperty(event, name, { value })
    }
    document.dispatchEvent(event)
    return event.defaultPrevented
}

const undosSent = () => sent.map(([, { undo }]) => undo)

async function answer(data) {
    out.resolve({ data })
    await turn()
}

beforeEach(() => {
    sent = []
    searches = []
    done = []
    albums = []
    elements = {}
    Alpine.store(Const.state.modal, { activeHost: null })
    Alpine.store(Const.state.snackbar, createSnackbarStore())
})

// The snackbar's timer outlives a test
afterEach(() => snackbar().items.forEach(({ id }) => snackbar().dismiss(id)))

for (const [what, [isUndone, back, left], type, numbers] of [
    ["every asset came back", [true, 40, 0], "success", ["40"]],
    ["some were left", [true, 35, 5], "warning", ["35", "5"]],
    ["the folder alone went", [true, 0, 0], "success", []],
    [
        "the folder went, and the assets were left",
        [true, 0, 5],
        "warning",
        ["5"],
    ],
    ["the assets were left", [false, 0, 5], "warning", []],
    ["the folder alone was left", [false, 0, 0], "warning", []],
]) {
    test(`One press sends one Undo, says what became of the change and refreshes the page: ${what}`, async () => {
        pressUndo()
        await answer({ kind: "move", isUndone, back, left })

        assert.deepEqual(sent, [["/api/undo/r/library", { undo: "change-1" }]])
        assert.equal(messages().length, 1)
        const [[toldType, told]] = messages()
        assert.equal(toldType, type)
        assert.deepEqual(told.match(/\d+/g) ?? [], numbers)
        assert.equal(searches.length, 1)
        assert.deepEqual(
            done,
            EVERY_COUNT.map((count) => [count]),
        )
    })
}

test("An Undo says that it is under way only after a second, and only until its outcome or the reason of its refusal shows", async (t) => {
    t.mock.timers.enable({ apis: ["setTimeout"] })
    const undone = { kind: "move", isUndone: true, back: 1, left: 0 }
    const types = () => messages().map(([type]) => type)

    const reason = "Undo is no longer available."
    pressUndo()
    t.mock.timers.tick(1000)
    assert.deepEqual(types(), ["info"])
    out.reject(
        new HttpError("Refused", {
            response: { status: 410, data: { error: reason } },
        }),
    )
    await turn()
    assert.deepEqual(types(), ["error"])
    assert.ok(messages()[0][1].endsWith(reason))
    // Nothing changed, so the page reads nothing again
    assert.deepEqual([searches, done], [[], []])
    snackbar().dismiss(snackbar().shown[0].id)

    pressUndo()
    t.mock.timers.tick(999)
    await answer(undone)
    t.mock.timers.tick(1)
    assert.deepEqual(types(), ["success"])
    snackbar().dismiss(snackbar().shown[0].id)

    // Two more changes, whose Undos have to outlast this one's messages
    const others = ["First", "Second"].map((name) => ["success", name])
    others.forEach(([, name]) => showChange(name))
    pressUndo()
    t.mock.timers.tick(1000)
    assert.deepEqual(types(), ["success", "success", "info"])

    await answer(undone)
    assert.deepEqual(messages().slice(0, -1), others)
    assert.deepEqual(types(), ["success", "success", "success"])
})

for (const [what, outcome, isOffered, isRefused] of [
    [
        "the server refused it",
        { response: { status: 409, data: { error: "Not now" } } },
        true,
        true,
    ],
    ["the connection was lost", {}, true, false],
    [
        "the server no longer has it",
        { response: { status: 410, data: { error: "Gone" } } },
        false,
        true,
    ],
]) {
    test(`The message of a failed Undo offers it again, by the shortcut too, unless it is gone, and the page is told of a refusal: ${what}`, async (t) => {
        // The second Undo is never answered, and would say later that it is under way
        t.mock.timers.enable({ apis: ["setTimeout"] })
        const told = []
        pressUndo(
            () => told.push("undone"),
            () => told.push("refused"),
        )
        out.reject(new HttpError("Failed", outcome))
        await turn()

        assert.deepEqual(told, isRefused ? ["refused"] : [])

        assert.equal(snackbar().shown[0].type, "error")
        assert.equal(pressKeys(), isOffered)
        assert.deepEqual(
            undosSent(),
            isOffered ? ["change-1", "change-1"] : ["change-1"],
        )
    })
}

test("An Undo that took an album away takes its row off the explorer", async () => {
    const listEl = Object.assign(new StandInElement(), {
        replaceChildren(...rows) {
            this.children = rows
        },
    })
    elements = {
        albumList: listEl,
        albumActions: Object.assign(new StandInElement(), {
            childElementCount: 1,
        }),
        noAlbums: new StandInElement(),
        "album-count-trips": new StandInElement(),
    }
    const trips = { id: "trips", name: "Trips", numOfAssets: 2 }
    albums = [trips, { id: "pets", name: "Pets", numOfAssets: 1 }]
    await reloadAlbumList("library")
    assert.equal(listEl.children.length, 2)

    albums = [trips]
    pressUndo()
    await answer({ kind: "addToAlbum", isUndone: true, back: 1, left: 0 })

    assert.deepEqual(
        listEl.children.map(({ id }) => id),
        ["album-trips"],
    )
})

for (const [what, event] of [
    ["an album", Const.events.albumDeleted],
    ["a folder", Const.events.folderDeleted],
    ["a Location or a Category", Const.events.locationDeleted],
]) {
    test(`The message that ${what} was deleted offers the Undo from the server's answer`, async () => {
        const detail = { id: "trips", undo: "change-1" }
        document.body.dispatchEvent(new CustomEvent(event, { detail }))
        await turn()

        snackbar().act(snackbar().shown[0].id)
        await answer({ isUndone: true, back: 0, left: 0 })

        assert.deepEqual(undosSent(), ["change-1"])
    })
}

/** Drops a folder of the explorer on another, and answers the message that shows */
async function dropFolder(movedFolderId, newParentId) {
    elements = {}
    for (const [folderId, innerText, parentFolderId] of [
        ["root", "/"],
        ["trips", "Trips", "root"],
        ["work", "Work", "root"],
        ["beach", "Beach", "trips"],
    ]) {
        const isRoot = String(!parentFolderId)
        elements[`folder-${folderId}`] = {
            dataset: { folderId, parentFolderId, isRoot },
        }
        elements[`folderName-${folderId}`] = { innerText }
    }

    const detail = { movedFolderId, newParentId }
    document.body.dispatchEvent(
        new CustomEvent(Const.events.folderMoved, { detail }),
    )
    await turn()
    return snackbar().shown[0]
}

/** The folders a message names, in order */
const foldersIn = ({ message }) => message.match(/"[^"]+"|the root folder/g)

for (const [what, dropped, names] of [
    [
        "from one folder into another",
        ["beach", "work"],
        ['"Beach"', '"Trips"', '"Work"'],
    ],
    [
        "into the root folder",
        ["beach", "root"],
        ['"Beach"', '"Trips"', "the root folder"],
    ],
    [
        "out of the root folder",
        ["work", "trips"],
        ['"Work"', "the root folder", '"Trips"'],
    ],
]) {
    test(`The message of a folder's move says where the folder was and is, and offers the Undo: ${what}`, async () => {
        moveAnswer = { undo: "change-1" }
        const message = await dropFolder(...dropped)
        assert.deepEqual(foldersIn(message), names)

        snackbar().act(message.id)
        await answer({ isUndone: true, back: 0, left: 0 })
        assert.deepEqual(undosSent(), ["change-1"])
    })
}

test("A folder dropped on the folder it is already in gives a warning, with no Undo", async () => {
    moveAnswer = {}
    const message = await dropFolder("beach", "trips")

    assert.equal(message.type, "warning")
    assert.deepEqual(foldersIn(message), ['"Beach"', '"Trips"'])
    assert.equal(message.action, null)
})

test("The shortcut presses the Undo on show, which alone names its keys, once however long it is held", (t) => {
    // No Undo is answered here, and each would say later that it is under way
    t.mock.timers.enable({ apis: ["setTimeout"] })
    // Beside a panel too, which leaves the message in reach
    elements = { mapPanel: { hidden: false } }
    showChange("older")
    showChange("newer")
    const [shown, waiting] = snackbar().listed.map((item) =>
        snackbar().actionTitleOf(item),
    )
    assert.ok(shown.includes("Ctrl/Cmd+Z"))
    assert.equal(waiting, null)

    assert.equal(pressKeys(), true)
    assert.equal(pressKeys({ repeat: true }), true)
    assert.deepEqual(undosSent(), ["newer"])

    assert.equal(pressKeys(), true)
    assert.deepEqual(undosSent(), ["newer", "older"])
})

const field = { closest: () => field }

/** An action that is no Undo, so its button does not name the keys either */
function showOpen() {
    const open = { label: "Open", run: () => assert.fail("opened") }
    showSuccessSnackBar("Library created", open)
    assert.equal(snackbar().actionTitleOf(snackbar().shown[0]), null)
}

for (const [what, prepare, press] of [
    ["in a text field", () => {}, { target: field }],
    ...["general", "popover", "assetDetail", "curation"].map((activeHost) => [
        `with the ${activeHost} dialog host open`,
        () => Alpine.store(Const.state.modal, { activeHost }),
    ]),
    ["with an Open on show", showOpen],
    ["while an error shows before the Undo", () => showErrorSnackBar("Failed")],
    [
        "once the Undo is dismissed",
        () => snackbar().dismiss(snackbar().shown[0].id),
    ],
]) {
    test(`The shortcut undoes nothing and is left to the browser ${what}`, () => {
        showChange("change")
        prepare()

        assert.equal(pressKeys(press), false)
        assert.equal(pressKeys({ ...press, repeat: true }), false)
        assert.deepEqual(sent, [])
    })
}
