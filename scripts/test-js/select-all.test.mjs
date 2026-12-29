/**
 * The Select all key: what `altitude/static/js/global.js` takes Ctrl/Cmd+A for, and what the page does
 * with it (`altitude/static/js/listeners/assets.js`), on stand-ins for the document and for what can be
 * open over the page. A key the page takes is kept from the browser, whose own Select all highlights the
 * page's text. The button asks by the same event. In a Describe search the key only warns, and the server lists the strong matches
 * (`altitude/static/js/search-results/select-strong.js`). Run by `make test-js`.
 */
import { beforeEach, test } from "node:test"
import assert from "node:assert/strict"
import { standInForBrowser, turn } from "./stand-ins.mjs"

/** The document's listeners of a key down, as the page's own order has them */
const onKeyDown = []
/** The page's elements by ID. The account's keys, here Select all's default, have to be there as the modules load */
let elements = { shortcutKeys: { textContent: '{"select-all":["mod a"]}' } }
/** The popovers open, each by its one class */
let popovers = []
/** What a screen reader was told */
let announced = []
/** The matches asked of the server, each as its parameters, with what answers or refuses it */
let asked = []

// An announcement is taken out of its region seconds later, which no test waits for
const later = globalThis.setTimeout
globalThis.setTimeout = (...args) => later(...args).unref()

standInForBrowser({
    page: {
        addEventListener(type, listener) {
            if (type === "keydown") {
                onKeyDown.push(listener)
            }
        },
        createElement: () => ({ remove() {} }),
        getElementById: (id) => elements[id] ?? null,
        querySelector(selector) {
            const [, left] =
                selector.match(/^:popover-open:not\(#([\w-]+)\)$/) ?? []
            return popovers.find((name) => left && name !== left) ?? null
        },
        // The page's polite announcer, the one live region these tests reach
        querySelectorAll: (selector) =>
            selector === '[data-app-snackbar-announcer="polite"]'
                ? [
                      {
                          append: ({ textContent }) =>
                              announced.push(textContent),
                      },
                  ]
                : [],
    },
    http: {
        get: (_url, { params }) =>
            new Promise((answer, refuse) =>
                asked.push({ params, answer, refuse }),
            ),
    },
})

const { Alpine } =
    await import("../../altitude/static/js/lib/alpine.esm.min.js")
const { Const } = await import("../../altitude/static/js/constants.js")
const { createSelectedAssetsStore } =
    await import("../../altitude/static/js/search-results/selection.js")
const { createSearchParamsStore } =
    await import("../../altitude/static/js/stores/search-params.js")
const { registerAssetListeners } =
    await import("../../altitude/static/js/listeners/assets.js")
await import("../../altitude/static/js/global.js")

registerAssetListeners({})

const selection = () => Alpine.store(Const.state.selectedAssets)
const showResults = (query) =>
    Alpine.store(Const.state.searchParams).resultsLanded(query)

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
    asked = []
    setTotal(1234)
    Alpine.store(Const.state.searchParams, createSearchParamsStore())
    Alpine.store(Const.state.modal, { activeHost: null })
    Alpine.store(Const.state.selectedAssets, createSelectedAssetsStore())
})

for (const modifier of ["ctrlKey", "metaKey"]) {
    test(`${modifier}+A selects all search results and prevents the browser shortcut`, () => {
        selection().select("A")

        assert.equal(press({ [modifier]: true }), true)

        assert.equal(selection().isAll, true)
        assert.equal(selection().excludedCount, 0)
    })
}

test("Caps Lock does not change the Select all shortcut", () => {
    assert.equal(press({ key: "A", ctrlKey: true }), true)
    assert.equal(selection().isAll, true)
})

test("The Select all shortcut clears Exclusions", () => {
    selection().selectAll()
    selection().toggleExclusion("A")

    assert.equal(press({ ctrlKey: true }), true)

    assert.equal(selection().isAll, true)
    assert.equal(selection().excludedCount, 0)
})

test("The shortcut still prevents the browser action when everything is already selected", () => {
    selection().selectAll()
    selection().selectAll = () => assert.fail("selected again")

    assert.equal(press({ ctrlKey: true }), true)
    assert.equal(selection().isAll, true)
})

test("Holding the shortcut neither changes the Selection again nor triggers the browser action", () => {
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
        () => (popovers = ["snackbar", "context-menu"]),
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

test("A message or the map with its panel closed lets the page handle Select all", () => {
    popovers = ["snackbar"]
    elements.mapPanel = { hidden: true }

    assert.equal(press({ ctrlKey: true }), true)
    assert.equal(selection().isAll, true)
})

for (const [what, without] of [
    [
        "the page has no Select all (a Permission, no grid)",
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

test("The browser handles Select all when the page has no listener", () => {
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

for (const [what, ask] of [
    ["the key", () => press({ ctrlKey: true })],
    ["the button", click],
]) {
    test(`A screen reader announces a nonempty selection made with ${what} once`, () => {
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

const DESCRIBED = "view=repository&describe=a+cactus"

const showDescribed = () => {
    elements = { selectStrong: {} }
    showResults(DESCRIBED)
}

const pressStrong = () =>
    document.body.dispatchEvent(
        new CustomEvent(Const.events.selectStrongRequested),
    )

/** The kinds of message the page showed */
const listenToSnackbar = () => {
    const said = []
    Alpine.store(Const.state.snackbar, { add: (type) => said.push(type) })
    return said
}

test("In a Describe search the key selects nothing and warns once, however long it is held", () => {
    showDescribed()
    const said = listenToSnackbar()
    selection().select("C")

    assert.equal(press({ ctrlKey: true }), true)
    assert.equal(press({ ctrlKey: true, repeat: true }), true)

    assert.deepEqual(said, ["warning"])
    assert.deepEqual(selection().toArray(), ["C"])
    assert.deepEqual(asked, [])
})

test("Strong matches only asks the server once and selects the matches it lists", async () => {
    showDescribed()
    selection().select("C")

    pressStrong()
    pressStrong()

    assert.equal(asked.length, 1)
    assert.deepEqual(asked[0].params, {
        view: "repository",
        describe: "a cactus",
    })
    assert.deepEqual(selection().toArray(), ["C"])
    assert.equal(selection().isListing, true)

    asked[0].answer({
        data: {
            matches: [
                { id: "A", hidden: 0 },
                { id: "B", hidden: 0 },
            ],
        },
    })
    await turn()
    assert.deepEqual(selection().toArray(), ["A", "B"])
    assert.equal(selection().mayIncludeUnseen, true)
    assert.equal(selection().isListing, false)
    assert.deepEqual(announced, ["Selected: 2"])
})

for (const [what, change, picked] of [
    ["other results landed", () => showResults(DESCRIBED), ["C"]],
    [
        "another search is out",
        () => (elements.content = { classList: { contains: () => true } }),
        ["C"],
    ],
    ["an asset was picked by hand", () => selection().select("D"), ["C", "D"]],
]) {
    test(`The list of matches is dropped if ${what} meanwhile`, async () => {
        showDescribed()
        selection().select("C")
        pressStrong()

        change()
        asked[0].answer({ data: { matches: [{ id: "A", hidden: 0 }] } })
        await turn()

        assert.deepEqual(selection().toArray(), picked)
        assert.deepEqual(announced, [])
    })
}

test("If the matches cannot be listed, the Selection stays and the next press asks again", async () => {
    showDescribed()
    const said = listenToSnackbar()
    selection().select("C")
    pressStrong()

    asked[0].refuse(new Error("No answer"))
    await turn()

    assert.deepEqual(selection().toArray(), ["C"])
    assert.deepEqual(said, ["error"])
    pressStrong()
    assert.equal(asked.length, 2)
})
