/**
 * Where the focus goes as a dialog closes (`js/common/modal.js`): back to the control that opened it, also where the page has
 * built that control again meanwhile, as a read of the folder tree that nobody asked for builds its rows again under a dialog
 * opened from one. The dialog, which names no field, opens with the focus on its box. The module is the page's own, with
 * Alpine's own store, on stand-ins for the general modal's host, its box and the controls. Run by `make test-js`.
 */
import { beforeEach, test } from "node:test"
import assert from "node:assert/strict"
import { standInForBrowser, turn } from "./stand-ins.mjs"

/** The page's elements by ID, and the one that has the focus */
let elements = {}
let focused = null

/** A control of the page that takes the focus, by its ID where it has one */
function control(id) {
    const el = {
        id,
        isConnected: true,
        focus: () => (focused = el),
    }
    return el
}

const boxEl = control("")
const containerEl = {
    querySelector: (selector) =>
        selector === "[data-app-dialog-box]" ? boxEl : null,
    querySelectorAll: () => [],
    contains: () => false,
    getAnimations: () => [],
}

standInForBrowser({ page: { getElementById: (id) => elements[id] ?? null } })
Object.defineProperty(document, "activeElement", { get: () => focused })
globalThis.getComputedStyle = () => ({ display: "block" })

const js = "../../altitude/static/js/"
const { Alpine } = await import(`${js}lib/alpine.esm.min.js`)
const { Const } = await import(`${js}constants.js`)
const { ModalHost, closeModal, createModalStore, openModal } = await import(
    `${js}common/modal.js`
)

Alpine.store(Const.state.modal, createModalStore())

/** The dialog opens with the focus on `opener`, and shows with the focus on its box */
async function openFrom(opener) {
    focused = opener
    openModal({ host: ModalHost.general, title: "Add folder" })
    await turn()
    assert.equal(focused, boxEl)
}

/** The page builds the control again: the one that was on show has left it, and another of its ID is there */
function buildAgain(opener) {
    opener.isConnected = false
    const again = control(opener.id)
    if (opener.id) {
        elements[opener.id] = again
    }
    return again
}

/** The focus is put back on the tick after the close */
async function close() {
    closeModal()
    await Alpine.nextTick()
}

beforeEach(() => {
    elements = { modalContainer: containerEl, modalContent: containerEl }
    focused = null
})

test("A closing dialog gives the focus back to the control that opened it", async () => {
    const opener = control("folderMenuCtrl-trips")
    elements[opener.id] = opener

    await openFrom(opener)
    await close()
    assert.equal(focused, opener)
})

test("Where the page built the control again while the dialog was open, the focus goes to the one of its ID that is there now", async () => {
    const opener = control("folderMenuCtrl-trips")
    elements[opener.id] = opener

    await openFrom(opener)
    const again = buildAgain(opener)
    await close()
    assert.equal(focused, again)
})

test("A control with no ID that has left the page is given nothing, and the control that is gone takes no focus", async () => {
    const opener = control("")

    await openFrom(opener)
    buildAgain(opener)
    focused = null
    await close()
    assert.equal(focused, null)

    const gone = control("folderMenuCtrl-lisbon")
    elements[gone.id] = gone
    await openFrom(gone)
    gone.isConnected = false
    delete elements[gone.id]
    focused = null
    await close()
    assert.equal(focused, null)
})
