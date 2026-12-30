/**
 * Where the focus goes as a dialog closes (`js/common/modal.js`): back to the control that opened it, also where the page has
 * built that control again meanwhile, as a read of the folder tree that nobody asked for builds its rows again under a dialog
 * opened from one; and for a dialog that took another's place, to that one's opener. It returns with no ring where
 * a pointer asked for the dialog. The dialog, which names no field, opens with the focus on its box. The module is the
 * page's own, with Alpine's own store, on stand-ins for the dialog hosts, the general modal's box and the controls. Run by
 * `make test-js`.
 */
import { beforeEach, test } from "node:test"
import assert from "node:assert/strict"
import { standInForBrowser, turn } from "./stand-ins.mjs"

/** The page's elements by ID, the one that has the focus, and the options it was focused with */
let elements = {}
let focused = null
let focusOptions

/** A control of the page that takes the focus, by its ID where it has one */
function control(id) {
    const el = {
        id,
        isConnected: true,
        focus: (options) => {
            focused = el
            focusOptions = options
        },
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
const {
    ModalHost,
    closeModal,
    createModalStore,
    openModal,
    trackModalOpenRequest,
} = await import(`${js}common/modal.js`)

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

test("Returning focus shows no ring after a pointer opened the dialog", async () => {
    const opener = control("personName")
    elements[opener.id] = opener

    document.dispatchEvent(new Event("pointerdown"))
    await openFrom(opener)
    // Enter in the dialog's field
    document.dispatchEvent(new Event("keydown"))
    await close()
    assert.equal(focused, opener)
    assert.deepEqual(focusOptions, { focusVisible: false })

    document.dispatchEvent(new Event("keydown"))
    await openFrom(opener)
    // A click on the ×
    document.dispatchEvent(new Event("pointerdown"))
    await close()
    assert.equal(focused, opener)
    assert.equal(focusOptions?.focusVisible, undefined)
})

test("Focus returns to the replacement control with the same ID when the opener is rebuilt", async () => {
    const opener = control("folderMenuCtrl-trips")
    elements[opener.id] = opener

    await openFrom(opener)
    const again = buildAgain(opener)
    await close()
    assert.equal(focused, again)
})

test("A removed opener without an ID receives no focus", async () => {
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

test("A dialog opened from inside the general modal returns focus to the first dialog's opener", async () => {
    const opener = control("historyOpener-1")
    const restore = control("")
    elements[opener.id] = opener
    elements.modalContainer = {
        ...containerEl,
        contains: (el) => el === restore,
    }

    await openFrom(opener)
    focused = restore
    trackModalOpenRequest({
        detail: { ctx: { target: { id: "modalContent" } } },
    })
    openModal({ host: ModalHost.general, title: "Restore" })
    await turn()
    restore.isConnected = false

    await close()
    assert.equal(focused, opener)
})

test("A scripted dialog opened over a focused popover returns focus to the popover's opener", async () => {
    const opener = control("personName")
    const field = control("field-name")
    let popoverOpen = false
    elements = {
        ...elements,
        [opener.id]: opener,
        popoverContent: {
            querySelector: (selector) =>
                selector === `#${field.id}` ? field : null,
            children: [],
        },
        popoverDialog: {
            contains: (el) => el === field,
            matches: () => popoverOpen,
            showPopover: () => (popoverOpen = true),
            hidePopover: () => (popoverOpen = false),
            style: {},
            setAttribute() {},
            removeAttribute() {},
            getAnimations: () => [],
        },
    }
    const requestInto = (targetId) =>
        trackModalOpenRequest({
            detail: {
                ctx: {
                    target: { id: targetId },
                    sourceElement: { closest: () => null, dataset: {} },
                },
            },
        })

    focused = opener
    requestInto("popoverContent")
    openModal({ host: ModalHost.popover, focusSelector: `#${field.id}` })
    assert.equal(focused, field)

    // `htmx.ajax` issues the request from its target, outside the popover
    requestInto("modalContent")
    openModal({ host: ModalHost.general, title: "Merge people" })
    await Alpine.nextTick()
    await turn()
    field.isConnected = false

    await close()
    assert.equal(focused, opener)
})
