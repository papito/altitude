/**
 * The Select all key: what `altitude/static/js/global.js` takes Ctrl/Cmd+A for, and what the page does
 * with it (`altitude/static/js/listeners/assets.js`), on stand-ins for the document and for what can be
 * open over the page. A key the page takes is kept from the browser, whose own Select all highlights the
 * page's text. The button asks by the same event. Run by `make test-js`.
 */
import { beforeEach, test } from "node:test"
import assert from "node:assert/strict"

/** The document's listeners of a key down, as the page's own order has them */
const onKeyDown = []
/** The page's elements by ID */
let elements = {}
/** The popovers open, each by its one class */
let popovers = []
/** What a screen reader was told */
let announced = []

// An announcement is taken out of its region seconds later, which no test waits for
const later = globalThis.setTimeout
globalThis.setTimeout = (...args) => later(...args).unref()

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
globalThis.axios = {
    create: () => ({
        defaults: {},
        interceptors: { response: { use() {} } },
    }),
}
globalThis.document = {
    body: Object.assign(new EventTarget(), { dataset: {} }),
    addEventListener(type, listener) {
        if (type === "keydown") {
            onKeyDown.push(listener)
        }
    },
    createElement: () => ({ remove() {} }),
    getElementById: (id) => elements[id] ?? null,
    querySelector(selector) {
        const [, left] =
            selector.match(/^:popover-open:not\(\.([\w-]+)\)$/) ?? []
        return popovers.find((name) => left && name !== left) ?? null
    },
    // The page's polite announcer, the one live region these tests reach
    querySelectorAll: (selector) =>
        selector === '[data-app-snackbar-announcer="polite"]'
            ? [{ append: ({ textContent }) => announced.push(textContent) }]
            : [],
}

const { Alpine } =
    await import("../../altitude/static/js/lib/alpine.esm.min.js")
const { Const } = await import("../../altitude/static/js/constants.js")
const { createSelectedAssetsStore } =
    await import("../../altitude/static/js/search-results/selection.js")
const { registerAssetListeners } =
    await import("../../altitude/static/js/listeners/assets.js")
await import("../../altitude/static/js/global.js")

registerAssetListeners({})

const selection = () => Alpine.store(Const.state.selectedAssets)

const pageText = { closest: () => null }
const field = {
    closest: (selector) => (selector.startsWith("input") ? field : null),
}

/** Presses the key, and answers whether it was kept from the browser */
function press({ target = pageText, ...keys } = {}) {
    let kept = false
    onKeyDown.forEach((listener) =>
        listener({
            key: "a",
            ctrlKey: false,
            metaKey: false,
            shiftKey: false,
            altKey: false,
            repeat: false,
            target,
            preventDefault: () => (kept = true),
            ...keys,
        }),
    )
    return kept
}

const setTotal = (count) =>
    Alpine.store(Const.state.resultsTotal, {
        count,
        isCapped: false,
        label: `${count}`,
    })

beforeEach(() => {
    elements = { selectAll: {} }
    popovers = []
    announced = []
    setTotal(1234)
    Alpine.store(Const.state.modal, { activeHost: null })
    Alpine.store(Const.state.selectedAssets, createSelectedAssetsStore())
})

for (const modifier of ["ctrlKey", "metaKey"]) {
    test(`${modifier} and A selects everything the results hold, and the browser does not get the key`, () => {
        selection().select("A")

        assert.equal(press({ [modifier]: true }), true)

        assert.equal(selection().isAll, true)
        assert.equal(selection().excludedCount, 0)
    })
}

test("With Caps Lock on it is the same key", () => {
    assert.equal(press({ key: "A", ctrlKey: true }), true)
    assert.equal(selection().isAll, true)
})

test("With Exclusions the key clears them", () => {
    selection().selectAll()
    selection().toggleExclusion("A")

    assert.equal(press({ ctrlKey: true }), true)

    assert.equal(selection().isAll, true)
    assert.equal(selection().excludedCount, 0)
})

test("Once everything is selected the key does nothing, and the browser still does not get it", () => {
    selection().selectAll()
    selection().selectAll = () => assert.fail("selected again")

    assert.equal(press({ ctrlKey: true }), true)
    assert.equal(selection().isAll, true)
})

test("The repeats of a held key select nothing, and the browser does not get them either", () => {
    assert.equal(press({ ctrlKey: true, repeat: true }), true)
    assert.equal(selection().isEmpty, true)
})

for (const [what, keys] of [
    ["A alone", {}],
    ["with Shift", { ctrlKey: true, shiftKey: true }],
    ["with Alt", { ctrlKey: true, altKey: true }],
    ["another letter", { key: "b", ctrlKey: true }],
    ["in a text field", { ctrlKey: true, target: field }],
]) {
    test(`The browser keeps the key: ${what}`, () => {
        assert.equal(press(keys), false)
        assert.equal(selection().isEmpty, true)
    })
}

for (const [what, open] of [
    ...["general", "popover", "assetDetail", "curation"].map((activeHost) => [
        `the ${activeHost} dialog host`,
        () => Alpine.store(Const.state.modal, { activeHost }),
    ]),
    ["a menu or a panel", () => (popovers = ["context-menu"])],
    [
        "a menu under a message",
        () => (popovers = ["snackbar-stack", "context-menu"]),
    ],
    [
        "the map's crowded-pin panel",
        () => (elements.mapPanel = { hidden: false }),
    ],
]) {
    test(`The browser keeps the key while ${what} is open`, () => {
        open()

        assert.equal(press({ ctrlKey: true }), false)
        assert.equal(selection().isEmpty, true)
    })
}

test("A message on show and the map with its panel closed leave the key to the page", () => {
    popovers = ["snackbar-stack"]
    elements.mapPanel = { hidden: true }

    assert.equal(press({ ctrlKey: true }), true)
    assert.equal(selection().isAll, true)
})

for (const [what, without] of [
    [
        "the page has no Select all (a Permission, a description, no grid)",
        () => (elements = {}),
    ],
    ["the results hold nothing", () => setTotal(0)],
]) {
    test(`The browser keeps the key where ${what}`, () => {
        without()

        assert.equal(press({ ctrlKey: true }), false)
        assert.equal(selection().isEmpty, true)
    })
}

test("On a page where nothing listens for it the browser keeps the key", () => {
    const { body } = document
    document.body = new EventTarget()

    try {
        assert.equal(press({ ctrlKey: true }), false)
    } finally {
        document.body = body
    }
})

/** The button's click, as Alpine's $dispatch announces it */
const click = () =>
    document.body.dispatchEvent(
        new CustomEvent(Const.events.selectAllRequested, {
            detail: {},
            bubbles: true,
            cancelable: true,
        }),
    )

test("The button's click selects everything", () => {
    click()

    assert.equal(selection().isAll, true)
})

for (const [what, ask] of [
    ["the key", () => press({ ctrlKey: true })],
    ["the button", click],
]) {
    test(`A screen reader is told what ${what} selected, once, and nothing where it selected nothing`, () => {
        ask()
        assert.deepEqual(announced, ["All 1234 selected"])

        // With Exclusions it clears them, and everything is selected again
        ask()
        selection().toggleExclusion("A")
        ask()
        assert.deepEqual(announced, ["All 1234 selected", "All 1234 selected"])

        announced = []
        setTotal(0)
        selection().reset()
        ask()
        assert.deepEqual(announced, [])
    })
}
