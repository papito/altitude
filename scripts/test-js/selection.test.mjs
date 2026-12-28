/**
 * The Selection (`createSelectedAssetsStore` and the grid's click listener in
 * `altitude/static/js/search-results/selection.js`), picked assets and Select all's all state with
 * its Exclusions, what a box over the grid does to it
 * (`altitude/static/js/search-results/box-selection.js`), a group header's checkbox over it
 * (`altitude/static/js/alpine/components/date-group-selectable.js`), what Triage's button offers of it
 * (`altitude/static/js/alpine/components/sort-out-of-triage.js`) and what the asset actions leave of it,
 * and a move of the grid and of the Recent destinations (`altitude/static/js/assets/asset-actions.js`), on
 * stand-ins for the grid's elements, the explorer's folders, the server and the browser's storage. The stores
 * are the page's: Alpine's own, so what reads them reacts as it does there. Its bundle and the actions'
 * modules load behind the few globals they touch as they load, and `constants.js` sets `window.Const`. Run by
 * `make test-js`.
 */
import { beforeEach, test } from "node:test"
import assert from "node:assert/strict"
import {
    EVERY_COUNT,
    keepingStorage,
    notingReloads,
    refusingStorage,
    standInForBrowser,
    turn,
} from "./stand-ins.mjs"

/** What the grid holds, in order: headers and cells */
let gridEls = []
/** How many times the grid was searched for thumbnails */
let thumbnailQueries = 0
/** The actions' requests that wait for an answer, each with its `resolve` */
let requests = []
/** The folders the explorer lists, each ID with its parent's: none while another of its tabs is open */
let explorer = {}
/** The assets whose TODO rows the actions read again, a list each time, and the counts they asked for */
let rowsRead = []
let countsAsked = []

const request = () =>
    new Promise((resolve) => {
        requests.push(resolve)
    })

/** The explorer's element of the folder `#folder-<id>`, or null where it does not list it */
function folderEl(id) {
    const folderId = id.replace("folder-", "")
    return folderId in explorer
        ? {
              dataset: {
                  folderId,
                  parentFolderId: explorer[folderId],
                  isRoot: String(explorer[folderId] === null),
              },
          }
        : null
}

globalThis.htmx = { find: () => ({ innerText: "A folder" }) }
standInForBrowser({
    page: {
        getElementById: (id) =>
            id === "assets"
                ? { children: gridEls, lastElementChild: gridEls.at(-1) }
                : folderEl(id),
        querySelectorAll(selector) {
            thumbnailQueries++
            const assetId = selector.match(/="(.+)"/)?.[1]
            return gridEls
                .map((el) => el.thumbnailEl)
                .filter(
                    (el) => el && (!assetId || el.dataset.assetId === assetId),
                )
        },
    },
    http: { put: request, delete: request, post: request },
})

const { Alpine } =
    await import("../../altitude/static/js/lib/alpine.esm.min.js")
const { Const } = await import("../../altitude/static/js/constants.js")
const { totalLabel } =
    await import("../../altitude/static/js/common/total-label.js")
const { removeAssetsFromGrid } =
    await import("../../altitude/static/js/search-results/cell-removal.js")
const { bindAssetSelection, createSelectedAssetsStore } =
    await import("../../altitude/static/js/search-results/selection.js")
const { boxModeOf, commitBox } =
    await import("../../altitude/static/js/search-results/box-selection.js")
const { initDateGroupSelectable } =
    await import("../../altitude/static/js/alpine/components/date-group-selectable.js")
const { sortOutOfTriage } =
    await import("../../altitude/static/js/alpine/components/sort-out-of-triage.js")
const { createAfterChange } =
    await import("../../altitude/static/js/assets/after-change.js")
const { createAssetActions } =
    await import("../../altitude/static/js/assets/asset-actions.js")
const { readRecentDestinations } =
    await import("../../altitude/static/js/assets/recent-destinations.js")
const { createSearchParamsStore } =
    await import("../../altitude/static/js/stores/search-params.js")

function classList(...names) {
    const classes = new Set(names)
    return {
        contains: (name) => classes.has(name),
        toggle: (name, on) => classes[on ? "add" : "delete"](name),
        toString: () => [...classes].join(" "),
    }
}

const cell = (assetId) => {
    const badge = { hidden: true, querySelector: () => badge, textContent: "" }
    const thumbnailEl = {
        badge,
        dataset: { assetId },
        classList: classList(),
        querySelector: () => badge,
    }
    const cellEl = {
        thumbnailEl,
        dataset: {},
        classList: classList("cell"),
        querySelector: () => thumbnailEl,
        remove: () => show(...gridEls.filter((el) => el !== cellEl)),
    }
    thumbnailEl.closest = () => cellEl
    return cellEl
}

/** A group's header, with the group's match count across every page */
const header = (count) => ({
    dataset: {},
    classList: classList("result-group"),
    querySelector: () => ({ dataset: { count } }),
})

/** Puts these in the grid: an asset's ID is its cell */
function show(...items) {
    gridEls = items.map((item) =>
        typeof item === "string" ? cell(item) : item,
    )
    gridEls.forEach((el, index) => {
        el.nextElementSibling = gridEls[index + 1] ?? null
    })
}

/** Each cell in grid order, with the classes its thumbnail wears */
const painted = () =>
    gridEls
        .map((el) => el.thumbnailEl)
        .filter(Boolean)
        .map((el) => `${el.dataset.assetId} ${el.classList}`.trim())

const setTotal = (count, isCapped = false) =>
    Alpine.store(Const.state.resultsTotal, {
        count,
        isCapped,
        get label() {
            return totalLabel(this.count, this.isCapped)
        },
        decrement(n) {
            this.count -= n
        },
    })

const selection = () => Alpine.store(Const.state.selectedAssets)

/**
 * A click in the asset's cell with the keys `held`, as the grid's one listener is given it: on the
 * thumbnail's `image`, on its `badge` (the check of a selected cell, the minus of an excluded one), on
 * the `marker` that says Triage, or on the `metadata`, outside the thumbnail's box
 */
function click(assetId, on, ...held) {
    let onClick = null
    bindAssetSelection({
        assetsElement: {
            dataset: {},
            addEventListener: (_type, listener) => (onClick = listener),
        },
    })

    const boxEl = { dataset: { assetId } }
    const target = new Element()
    target.closest = (selector) => {
        if (selector === ".checkmark") {
            return on === "badge" ? target : null
        }
        return on === "metadata" ? null : boxEl
    }
    target.matches = (selector) => selector === "img" && on === "image"
    onClick({
        target,
        shiftKey: held.includes("Shift"),
        ctrlKey: held.includes("Ctrl"),
        metaKey: held.includes("Cmd"),
    })
}

const clickBadge = (assetId) => click(assetId, "badge")

/** The checkbox of the group `headerEl` opens */
function checkboxOf(headerEl) {
    const component = initDateGroupSelectable()
    component.$root = headerEl
    return component
}

function stateOf(component) {
    const checkboxEl = {}
    component.paint(checkboxEl)
    return checkboxEl.indeterminate
        ? "indeterminate"
        : checkboxEl.checked
          ? "checked"
          : "unchecked"
}

beforeEach(() => {
    globalThis.localStorage = keepingStorage()
    requests = []
    rowsRead = []
    countsAsked = []
    show("A", "B", "C", "D")
    setTotal(1234)
    explorer = {}
    Alpine.store(Const.state.selectedAssets, createSelectedAssetsStore())
    Alpine.store(Const.state.searchParams, createSearchParamsStore())
    thumbnailQueries = 0
})

test("Picks use asset IDs, mark every cell of each picked asset and toggle off on a checkbox click", () => {
    // An asset that changed its group between two pages has a cell in each
    show("A", "B", "A")
    assert.equal(selection().isEmpty, true)

    selection().select("A")
    selection().select("A")
    selection().toggle("B")
    assert.deepEqual(selection().toArray(), ["A", "B"])
    assert.equal(selection().isEmpty, false)
    assert.equal(selection().isAll, false)
    assert.equal(selection().size, 2)
    assert.equal(selection().contains("A"), true)
    assert.equal(selection().contains("C"), false)
    assert.deepEqual(painted(), ["A selected", "B selected", "A selected"])

    clickBadge("A")
    selection().deselect(["C"])
    assert.deepEqual(selection().toArray(), ["B"])
    assert.deepEqual(painted(), ["A", "B selected", "A"])

    selection().reset()
    assert.equal(selection().isEmpty, true)
    assert.deepEqual(painted(), ["A", "B", "A"])
})

test("Select all includes unloaded assets, clears individual picks and marks loaded cells in one pass", () => {
    selection().select("A")
    thumbnailQueries = 0

    selection().selectAll()

    assert.equal(selection().isAll, true)
    assert.equal(selection().isEmpty, false)
    assert.equal(selection().contains("B"), true)
    assert.equal(selection().contains("on a page not loaded"), true)
    // Only picked assets have IDs to send, and a number
    assert.deepEqual(selection().toArray(), [])
    assert.equal(selection().size, 0)
    assert.deepEqual(painted(), [
        "A selected",
        "B selected",
        "C selected",
        "D selected",
    ])
    assert.equal(thumbnailQueries, 1)

    // Nothing to add to it
    selection().select("B")
    assert.equal(selection().isAll, true)
    assert.deepEqual(selection().toArray(), [])
})

for (const [state, enter] of [
    [
        "picked assets",
        () => {
            selection().select("A")
            selection().select("B")
        },
    ],
    [
        "the all state and its Exclusions",
        () => {
            selection().selectAll()
            selection().toggleExclusion("B")
            selection().toggleExclusion("C")
        },
    ],
]) {
    test(`A list of assets replaces ${state} and paints the grid once`, () => {
        enter()
        thumbnailQueries = 0

        selection().replaceWith(["B", "D", "on a page not loaded"])

        assert.equal(selection().isAll, false)
        assert.deepEqual(selection().toArray(), [
            "B",
            "D",
            "on a page not loaded",
        ])
        assert.deepEqual(selection().excludedIds(), [])
        assert.deepEqual(painted(), ["A", "B selected", "C", "D selected"])
        assert.equal(thumbnailQueries, 1)
    })
}

/** What a Describe search matched, as the server lists it: two of the matches have no cell */
const MATCHES = [
    { id: "A", hidden: 0 },
    { id: "B", hidden: 0 },
    { id: "unloaded", hidden: 0 },
    { id: "unloaded stack", hidden: 3 },
]

test("Listed matches stay marked as possibly unseen when assets are unpicked or picked by hand", () => {
    selection().select("D")

    selection().replaceWithMatches(MATCHES)

    assert.equal(selection().mayIncludeUnseen, true)
    assert.deepEqual(
        selection().toArray(),
        MATCHES.map(({ id }) => id),
    )
    assert.deepEqual(painted(), ["A selected", "B selected", "C", "D"])
    assert.equal(selection().label, "4 selected, 3 more in stacks")

    selection().toggle("A")
    selection().forget(["B"])
    assert.equal(selection().mayIncludeUnseen, true)

    selection().select("C")
    assert.equal(selection().mayIncludeUnseen, true)

    selection().deselect(["unloaded stack"])
    assert.equal(selection().label, "2 selected")
})

for (const [way, clear] of [
    [
        "toggling off each asset",
        () => ["A", "B"].forEach((id) => selection().toggle(id)),
    ],
    ["every asset leaving the grid", () => selection().forget(["A", "B"])],
    ["a reset", () => selection().reset()],
    ["a list of seen assets", () => selection().replaceWith(["A", "B"])],
    ["Select all", () => selection().selectAll()],
    ["a plain selection box", () => commitBox(["A", "B"], boxModeOf({}))],
]) {
    test(`After ${way}, the Selection and later picks are not marked as possibly unseen`, () => {
        selection().replaceWithMatches(MATCHES.slice(0, 2))
        assert.equal(selection().mayIncludeUnseen, true)

        clear()
        assert.equal(selection().mayIncludeUnseen, false)

        // Ends the all state, whose loaded assets are then the picks
        selection().deselect([])
        selection().select("C")
        assert.equal(selection().mayIncludeUnseen, false)
    })
}

test("An Exclusion removes its asset from the Selection and applies the exclusion class to each of its cells", () => {
    show("A", "B", "A")
    selection().selectAll()

    selection().toggleExclusion("A")

    assert.equal(selection().isAll, true)
    assert.equal(selection().contains("A"), false)
    assert.equal(selection().excludes("A"), true)
    assert.equal(selection().excludes("B"), false)
    assert.deepEqual(selection().excludedIds(), ["A"])
    assert.equal(selection().excludedCount, 1)
    assert.deepEqual(painted(), ["A excluded", "B selected", "A excluded"])
})

for (const [gesture, putBack] of [
    ["the same gesture again", (id) => selection().toggleExclusion(id)],
    ["a plain click on its minus", (id) => clickBadge(id)],
    ["a select, as a box's or a group's", (id) => selection().select(id)],
]) {
    test(`${gesture} restores an excluded asset without changing the rest of the Selection`, () => {
        selection().selectAll()
        selection().toggleExclusion("A")
        selection().toggleExclusion("B")

        putBack("A")

        assert.equal(selection().isAll, true)
        assert.equal(selection().contains("A"), true)
        assert.deepEqual(selection().excludedIds(), ["B"])
        assert.deepEqual(painted(), [
            "A selected",
            "B excluded",
            "C selected",
            "D selected",
        ])
    })
}

test("With picked assets, the exclusion gesture toggles the pick", () => {
    selection().toggleExclusion("A")
    assert.deepEqual(selection().toArray(), ["A"])
    assert.deepEqual(painted(), ["A selected", "B", "C", "D"])

    selection().toggleExclusion("A")
    assert.equal(selection().isEmpty, true)
    assert.equal(selection().excludedCount, 0)
    assert.deepEqual(painted(), ["A", "B", "C", "D"])
})

for (const modifier of ["Ctrl", "Cmd"]) {
    for (const on of ["image", "badge", "marker"]) {
        test(`In the all state a Shift+${modifier}+click on the ${on} excludes the asset, and the same click puts it back`, () => {
            selection().selectAll()
            selection().toggleExclusion("B")

            click("A", on, "Shift", modifier)
            assert.equal(selection().isAll, true)
            assert.deepEqual(selection().excludedIds(), ["B", "A"])
            assert.deepEqual(painted(), [
                "A excluded",
                "B excluded",
                "C selected",
                "D selected",
            ])

            click("A", on, "Shift", modifier)
            assert.equal(selection().isAll, true)
            assert.deepEqual(selection().excludedIds(), ["B"])
            assert.equal(painted()[0], "A selected")
        })

        test(`With picked assets a Shift+${modifier}+click on the ${on} toggles the pick`, () => {
            selection().select("B")

            click("A", on, "Shift", modifier)
            assert.deepEqual(selection().toArray(), ["B", "A"])

            click("A", on, "Shift", modifier)
            assert.deepEqual(selection().toArray(), ["B"])
            assert.equal(selection().isAll, false)
            assert.equal(selection().excludedCount, 0)
        })
    }
}

test("Shift-clicking the image selects the asset, while clicks on its marker or metadata do not", () => {
    for (const held of [[], ["Ctrl"], ["Cmd"]]) {
        click("A", "image", ...held)
        click("A", "marker", ...held)
    }
    click("A", "marker", "Shift")
    for (const held of [[], ["Shift"], ["Shift", "Ctrl"], ["Shift", "Cmd"]]) {
        click("A", "metadata", ...held)
    }
    assert.equal(selection().isEmpty, true)

    click("A", "image", "Shift")
    assert.deepEqual(selection().toArray(), ["A"])

    // In the all state too: the metadata is no part of the thumbnail
    selection().selectAll()
    click("A", "metadata", "Shift", "Ctrl")
    assert.equal(selection().isAll, true)
    assert.equal(selection().excludedCount, 0)
})

test("In the all state, Shift-clicking an image toggles its Exclusion like the checkbox does", () => {
    selection().selectAll()
    selection().toggleExclusion("A")

    click("A", "image", "Shift")
    assert.equal(selection().isAll, true)
    assert.equal(selection().excludedCount, 0)

    click("A", "image", "Shift")
    assert.equal(selection().isAll, false)
    assert.deepEqual(selection().toArray(), ["B", "C", "D"])
})

test("Select all again clears the Exclusions", () => {
    selection().selectAll()
    selection().toggleExclusion("A")

    selection().selectAll()

    assert.equal(selection().excludedCount, 0)
    assert.equal(selection().contains("A"), true)
    assert.equal(painted()[0], "A selected")
})

for (const [gesture, unpick] of [
    ["A plain click on a check", (id) => clickBadge(id)],
    ["A deselect", (id) => selection().deselect([id])],
]) {
    test(`${gesture} ends Select all and keeps the remaining non-excluded grid assets picked`, () => {
        // B twice, as in two groups
        show("A", "B", "C", "D", "B")
        selection().selectAll()
        selection().toggleExclusion("C")
        thumbnailQueries = 0

        unpick("A")

        assert.equal(selection().isAll, false)
        assert.deepEqual(selection().toArray(), ["B", "D"])
        assert.equal(selection().size, 2)
        assert.equal(selection().excludedCount, 0)
        assert.equal(selection().contains("on a page not loaded"), false)
        assert.deepEqual(painted(), [
            "A",
            "B selected",
            "C",
            "D selected",
            "B selected",
        ])
        // However many cells the grid holds: one look for their IDs, one to paint them
        assert.equal(thumbnailQueries, 2)
    })
}

test("Deselecting assets processes them in one pass and ends Select all even without IDs", () => {
    for (const id of ["A", "B", "C"]) {
        selection().select(id)
    }
    thumbnailQueries = 0

    selection().deselect(["A", "B", "on a page not loaded"])

    assert.deepEqual(selection().toArray(), ["C"])
    assert.deepEqual(painted(), ["A", "B", "C selected", "D"])
    assert.equal(thumbnailQueries, 1)

    selection().selectAll()
    selection().deselect([])
    assert.equal(selection().isAll, false)
    assert.deepEqual(selection().toArray(), ["A", "B", "C", "D"])
})

test("A reset ends the all state with nothing selected or excluded", () => {
    selection().selectAll()
    selection().toggleExclusion("A")

    selection().reset()

    assert.equal(selection().isAll, false)
    assert.equal(selection().isEmpty, true)
    assert.equal(selection().excludedCount, 0)
    assert.equal(selection().contains("A"), false)
    assert.equal(selection().contains("B"), false)
    assert.deepEqual(painted(), ["A", "B", "C", "D"])
})

/** A box released over the cells of these assets, its button having gone down with the keys `held` */
const box = (assetIds, ...held) =>
    commitBox(
        assetIds,
        boxModeOf({
            shiftKey: held.includes("Shift"),
            ctrlKey: held.includes("Ctrl"),
            metaKey: held.includes("Cmd"),
        }),
    )

test("A plain selection box replaces Select all, and Shift restores Exclusions inside the box", () => {
    selection().selectAll()
    selection().toggleExclusion("A")
    selection().toggleExclusion("D")

    box(["A", "B"], "Shift")
    assert.equal(selection().isAll, true)
    assert.deepEqual(selection().excludedIds(), ["D"])

    box(["C"])
    assert.equal(selection().isAll, false)
    assert.deepEqual(selection().toArray(), ["C"])
    assert.deepEqual(painted(), ["A", "B", "C selected", "D"])
})

for (const modifier of ["Ctrl", "Cmd"]) {
    test(`In the all state a Shift+${modifier} box excludes every asset under it, those excluded already too`, () => {
        // An asset that changed its group between two pages has a cell in each
        show("A", "B", "C", "A")
        selection().selectAll()
        box(["A", "B"], "Shift", modifier)
        assert.equal(selection().isAll, true)
        assert.deepEqual(selection().excludedIds(), ["A", "B"])

        // An overlapping box undoes none of the first, and one over no cell changes nothing
        thumbnailQueries = 0
        box(["B", "C"], "Shift", modifier)
        assert.equal(thumbnailQueries, 1)
        box([], "Shift", modifier)
        assert.equal(selection().isAll, true)
        assert.deepEqual(selection().excludedIds(), ["A", "B", "C"])
        assert.deepEqual(painted(), [
            "A excluded",
            "B excluded",
            "C excluded",
            "A excluded",
        ])

        box(["A", "C"], "Shift")
        assert.deepEqual(selection().excludedIds(), ["B"])
    })

    test(`A ${modifier} box with no Shift is a plain one: it replaces what is selected`, () => {
        selection().selectAll()

        box(["B"], modifier)

        assert.equal(selection().isAll, false)
        assert.deepEqual(selection().toArray(), ["B"])
    })
}

// With picked assets both modifiers pick (commitBox), so one of them is enough; the loop above maps each to its mode
test("With picked assets a Shift+Ctrl box picks what is under it, as a Shift box does", () => {
    selection().select("A")

    box(["A", "B"], "Shift", "Ctrl")

    assert.equal(selection().isAll, false)
    assert.deepEqual(selection().toArray(), ["A", "B"])
    assert.equal(selection().excludedCount, 0)
})

test("Bulk exclusion leaves individual picks unchanged", () => {
    selection().select("A")

    selection().exclude(["A", "B"])

    assert.deepEqual(selection().toArray(), ["A"])
    assert.equal(selection().excludedCount, 0)
})

test("New grid cells are marked according to their assets' picks, including repeated cells", () => {
    selection().select("A")
    selection().select("B")
    // A's page folded away and came back with A in two groups; B's cell is not among the arrivals
    const arriving = [cell("A"), cell("E"), cell("A")]
    show(...arriving, "B")
    thumbnailQueries = 0

    selection().paintCells(arriving)

    assert.deepEqual(painted(), ["A selected", "E", "A selected", "B"])
    // The grid is not searched, however many cells it holds
    assert.equal(thumbnailQueries, 0)
    assert.deepEqual(selection().toArray(), ["A", "B"])
})

test("With Select all active, newly loaded cells are marked selected unless excluded", () => {
    selection().selectAll()
    selection().toggleExclusion("A")
    const arriving = [cell("A"), cell("E")]
    show(...arriving, "B")

    selection().paintCells(arriving)

    assert.deepEqual(painted(), ["A excluded", "E selected", "B"])
    assert.equal(selection().isAll, true)
    assert.deepEqual(selection().excludedIds(), ["A"])
})

test("Select all is available for nonempty results until everything is selected", () => {
    assert.equal(selection().canSelectAll, true)

    selection().select("A")
    assert.equal(selection().canSelectAll, true)

    // Every match is picked: it still leads to the all state, whose ops are confirmed
    setTotal(1)
    assert.equal(selection().canSelectAll, true)

    setTotal(1234)
    selection().selectAll()
    assert.equal(selection().canSelectAll, false)

    // With Exclusions it clears them
    selection().toggleExclusion("A")
    assert.equal(selection().canSelectAll, true)
    selection().selectAll()
    assert.equal(selection().canSelectAll, false)

    selection().reset()
    setTotal(0)
    assert.equal(selection().canSelectAll, false)
})

test("The full label describes the Selection, and the short label shows only its count", () => {
    const labels = () => [selection().label, selection().countLabel]

    selection().select("A")
    selection().select("B")
    assert.deepEqual(labels(), ["2 selected", "2"])

    selection().selectAll()
    assert.deepEqual(labels(), ["All 1234 selected", "1234"])
    ;["A", "B", "C"].forEach((id) => selection().toggleExclusion(id))
    assert.deepEqual(labels(), ["All 1234 selected except 3", "1231"])

    // More than 10000 match, so more than 9997 without the three
    setTotal(10000, true)
    assert.deepEqual(labels(), ["All 10000+ selected except 3", "9997+"])

    selection().selectAll()
    assert.deepEqual(labels(), ["All 10000+ selected", "10000+"])
})

test("The label counts what the picked Stacks hide, also after a pick's cell has been folded away", () => {
    const stack = cell("stack")
    stack.thumbnailEl.dataset.stackSize = "5"
    show("A", stack)

    selection().select("A")
    assert.equal(selection().label, "1 selected")

    selection().select("stack")
    show("A")
    assert.equal(selection().hiddenCount, 4)
    assert.deepEqual(
        [selection().label, selection().shortLabel],
        ["2 selected, 4 more in stacks", "2 +4"],
    )

    selection().deselect(["stack"])
    assert.equal(selection().hiddenCount, 0)

    show("A", stack)
    selection().selectAll()
    assert.deepEqual(
        [selection().hiddenCount, selection().label],
        [0, "All 1234 selected"],
    )
    selection().toggle("A")
    assert.equal(selection().label, "1 selected, 4 more in stacks")
})

test("Stacking leaves the primary's cell with its size, and what is picked next is not stacked with it", async () => {
    show("A", "B", "C", "D")
    ;["B", "A"].forEach((id) => selection().select(id))

    const stacking = actionsIn("repository").stackAssets({
        assetIds: selection().toArray(),
    })
    selection().select("D")
    requests.shift()({
        data: { stack: { primaryId: "B", ids: ["B", "A", "hidden before"] } },
    })
    await stacking

    assert.deepEqual(painted(), ["B", "C", "D selected"])
    assert.deepEqual(selection().toArray(), ["D"])
    const [{ thumbnailEl }] = gridEls
    assert.equal(thumbnailEl.dataset.stackSize, 3)
    assert.deepEqual(
        [thumbnailEl.badge.hidden, thumbnailEl.badge.textContent],
        [false, 3],
    )
    assert.deepEqual(countsAsked, EVERY_COUNT)
})

test("Dragging dims picked cells or, during Select all, every cell except Exclusions", () => {
    selection().select("A")
    selection().setDragging(true)
    assert.deepEqual(painted(), ["A selected masked", "B", "C", "D"])
    selection().setDragging(false)
    assert.deepEqual(painted(), ["A selected", "B", "C", "D"])

    selection().selectAll()
    selection().toggleExclusion("B")
    thumbnailQueries = 0
    selection().setDragging(true)
    assert.deepEqual(painted(), [
        "A selected masked",
        "B excluded",
        "C selected masked",
        "D selected masked",
    ])
    assert.equal(thumbnailQueries, 1)
    selection().setDragging(false)
    assert.deepEqual(painted(), [
        "A selected",
        "B excluded",
        "C selected",
        "D selected",
    ])
})

test("Dragging updates the dimmed cells as the Selection changes and clears them when the drag ends", () => {
    selection().select("A")
    selection().select("B")
    selection().setDragging(true)

    // An action that started before the drag settles and unpicks what it took
    selection().deselect(["A"])
    assert.deepEqual(painted(), ["A", "B selected masked", "C", "D"])
    selection().reset()
    assert.deepEqual(painted(), ["A", "B", "C", "D"])

    // A page lands meanwhile
    selection().selectAll()
    selection().toggleExclusion("A")
    const arriving = [cell("A"), cell("E")]
    show(...arriving)
    selection().paintCells(arriving)
    assert.deepEqual(painted(), ["A excluded", "E selected masked"])

    selection().setDragging(false)
    assert.deepEqual(painted(), ["A excluded", "E selected"])
    selection().reset()
    selection().select("E")
    assert.deepEqual(painted(), ["A", "E selected"])
})

test("Removing an asset from the grid clears its pick or Exclusion and preserves the rest of the Selection", () => {
    selection().select("A")
    selection().select("B")
    selection().forget(["A", "C"])
    assert.deepEqual(selection().toArray(), ["B"])

    selection().selectAll()
    selection().toggleExclusion("A")
    selection().toggleExclusion("B")

    selection().forget(["A", "C"])

    assert.equal(selection().isAll, true)
    assert.deepEqual(selection().excludedIds(), ["B"])
    assert.equal(selection().label, "All 1234 selected except 1")
})

/** What Triage's button reads over the results of `query`, or null where it is not offered */
function sortOffered(query = "view=triage") {
    Alpine.store(Const.state.searchParams, createSearchParamsStore())
    Alpine.store(Const.state.searchParams).resultsLanded(query)
    const button = sortOutOfTriage()
    return button.isOffered ? button.label : null
}

test("The Triage button offers picked assets or all matches with an empty selection or Select all", () => {
    const totals = [
        [120, false, "Move all 120 out of Triage"],
        [1, false, "Move 1 out of Triage"],
        [10000, true, "Move all 10000+ out of Triage"],
        [0, false, null],
    ]

    for (const [count, isCapped, offered] of totals) {
        setTotal(count, isCapped)
        assert.equal(sortOffered(), offered)
        selection().selectAll()
        assert.equal(sortOffered(), offered)
        selection().reset()
    }

    setTotal(120)
    selection().select("A")
    assert.equal(sortOffered(), "Move 1 selected out of Triage")
    selection().select("B")
    assert.equal(sortOffered(), "Move 2 selected out of Triage")
})

test("Triage's button and the Selection label show the Exclusions, and the button is hidden when all matches are excluded", () => {
    selection().selectAll()
    selection().toggleExclusion("A")

    setTotal(1234)
    assert.equal(selection().label, "All 1234 selected except 1")
    assert.equal(sortOffered(), "Move all 1234 but 1 out of Triage")
    // One is left to move, but a "1" alone would not say that another stays
    setTotal(2)
    assert.equal(sortOffered(), "Move all 2 but 1 out of Triage")
    setTotal(1)
    assert.equal(sortOffered(), null)
    ;["B", "C"].forEach((id) => selection().toggleExclusion(id))
    setTotal(3)
    assert.equal(sortOffered(), null)
    // More match than were counted, so some are left
    setTotal(3, true)
    assert.equal(sortOffered(), "Move all 3+ but 3 out of Triage")

    selection().selectAll()
    setTotal(3)
    assert.equal(sortOffered(), "Move all 3 out of Triage")
})

test("The Triage button counts what it would move: picked assets, or all matches but the Exclusions", () => {
    const button = sortOutOfTriage()
    assert.equal(button.countLabel, "1234")

    const stack = cell("A")
    stack.thumbnailEl.dataset.stackSize = "5"
    show(stack)
    selection().select("A")
    assert.equal(button.countLabel, "1 +4")
    assert.equal(sortOffered(), "Move 1 +4 selected out of Triage")

    selection().selectAll()
    selection().toggleExclusion("A")
    assert.equal(button.countLabel, "1233")
})

test("The Triage button offers only picked assets for Describe results", () => {
    const described = "view=triage&describe=dogs+on+a+beach"
    assert.equal(sortOffered(described), null)

    selection().selectAll()
    assert.equal(sortOffered(described), null)

    selection().reset()
    selection().select("A")
    assert.equal(sortOffered(described), "Move 1 selected out of Triage")
})

test("A group checkbox is checked once every asset in the group is loaded and picked", () => {
    const whole = header(2)
    const scrollingIn = header(5)
    show(whole, "A", "B", scrollingIn, "C", "D")

    assert.equal(stateOf(checkboxOf(whole)), "unchecked")
    selection().select("A")
    assert.equal(stateOf(checkboxOf(whole)), "indeterminate")
    checkboxOf(whole).toggle()
    assert.equal(stateOf(checkboxOf(whole)), "checked")

    checkboxOf(scrollingIn).toggle()
    assert.deepEqual(selection().toArray(), ["A", "B", "C", "D"])
    assert.equal(stateOf(checkboxOf(scrollingIn)), "indeterminate")

    checkboxOf(whole).toggle()
    assert.deepEqual(selection().toArray(), ["C", "D"])
    assert.equal(stateOf(checkboxOf(whole)), "unchecked")
})

test("With Select all active, a group stays checked while loading and becomes indeterminate if a loaded asset is excluded", () => {
    const scrollingIn = header(5)
    const other = header(1)
    const noCellYet = header(3)
    show(scrollingIn, "A", "B", other, "C", noCellYet)
    selection().selectAll()

    const states = () =>
        [scrollingIn, other, noCellYet].map((el) => stateOf(checkboxOf(el)))
    assert.deepEqual(states(), ["checked", "checked", "checked"])

    selection().toggleExclusion("A")
    assert.deepEqual(states(), ["indeterminate", "checked", "checked"])

    // Nothing the group shows is selected, though its three cells not loaded are
    selection().toggleExclusion("B")
    assert.deepEqual(states(), ["indeterminate", "checked", "checked"])

    // Nothing of this group is
    selection().toggleExclusion("C")
    assert.deepEqual(states(), ["indeterminate", "unchecked", "checked"])
})

test("Checking a group restores its excluded assets and keeps Select all active", () => {
    const first = header(2)
    const second = header(2)
    show(first, "A", "B", second, "C", "D")
    selection().selectAll()
    selection().toggleExclusion("A")
    selection().toggleExclusion("C")

    checkboxOf(first).toggle()

    assert.equal(selection().isAll, true)
    assert.deepEqual(selection().excludedIds(), ["C"])
    assert.equal(stateOf(checkboxOf(first)), "checked")
    assert.equal(stateOf(checkboxOf(second)), "indeterminate")
})

test("Unchecking a group ends Select all and leaves picked cells outside the group that were not excluded", () => {
    const first = header(5)
    const second = header(2)
    show(first, "A", "B", second, "C", "D")
    selection().selectAll()
    selection().toggleExclusion("C")

    checkboxOf(first).toggle()

    assert.equal(selection().isAll, false)
    assert.deepEqual(selection().toArray(), ["D"])
    assert.equal(selection().excludedCount, 0)
    assert.deepEqual(painted(), ["A", "B", "C", "D selected"])
    assert.equal(stateOf(checkboxOf(first)), "unchecked")
    assert.equal(stateOf(checkboxOf(second)), "indeterminate")
})

test("Unchecking an unloaded group also ends Select all", () => {
    const noCellYet = header(3)
    show("A", "B", noCellYet)
    selection().selectAll()

    checkboxOf(noCellYet).toggle()

    assert.equal(selection().isAll, false)
    assert.deepEqual(selection().toArray(), ["A", "B"])
    assert.equal(stateOf(checkboxOf(noCellYet)), "unchecked")
})

test("Selection indicators follow Select all and its Exclusions", async () => {
    const group = header(2)
    show(group, "A", "B")
    const component = checkboxOf(group)
    const shown = []
    Alpine.effect(() =>
        shown.push(`${selection().label}, ${stateOf(component)}`),
    )

    selection().selectAll()
    await turn()
    selection().toggleExclusion("A")
    await turn()
    selection().forget(["A"])
    await turn()
    selection().reset()
    await turn()

    assert.deepEqual(shown, [
        "0 selected, unchecked",
        "All 1234 selected, checked",
        "All 1234 selected except 1, indeterminate",
        "All 1234 selected, checked",
        "0 selected, unchecked",
    ])
})

const { afterChange } = createAfterChange({
    removeFromGrid: removeAssetsFromGrid,
    reloads: notingReloads((name, assetIds) => {
        if (name === "todoRows") {
            rowsRead.push(assetIds)
        } else if (name !== "locationRows") {
            countsAsked.push(name)
        }
    }),
})

/** The page's asset actions in `view` of the Library, over the stores and the stand-in server */
function actionsIn(view, repoId = "library") {
    Alpine.store(Const.state.currentView, {
        isTrashBinView: () => view === Const.views.trashbin,
    })
    return createAssetActions({
        context: { getRepoId: () => repoId },
        afterChange,
        undoAction() {},
    })
}

/** The path of the folder summer, under trips, as the dialog's own tree has it */
const SUMMER = ["root", "trips", "summer"]

/** A move to summer by its dialog, whose request is its form's: the answer reaches what follows a move, with what the form is of */
async function moveByDialog(actions, assetIds) {
    const { data } = await request()
    actions.assetsMoved({ assetIds, folderPath: SUMMER, ...data })
}

/**
 * Each action on given assets: the view it is taken in, its call, the server's answer, whether the cells of
 * the assets it took leave the grid, for a move the folder it is to, and the `counts` it asks for where those
 * are not every count. A purge and a restore go through their dialog: `batch-op-dialog.test.mjs` has them
 */
const ACTIONS = [
    {
        name: "A move out of the Trash",
        view: "trashbin",
        act: (actions, assetIds) =>
            actions.moveAssets({ folderId: "summer", assetIds }),
        answer: (assetIds, external = []) => ({
            moved: assetIds.length,
            duplicates: [],
            external,
        }),
        leaves: true,
        destination: "summer",
    },
    {
        name: "A move in Browse",
        view: "repository",
        act: (actions, assetIds) =>
            actions.moveAssets({ folderId: "summer", assetIds }),
        answer: (assetIds, external = []) => ({
            moved: assetIds.length,
            duplicates: [],
            external,
        }),
        leaves: false,
        destination: "summer",
    },
    {
        name: "A move by its dialog",
        view: "repository",
        act: moveByDialog,
        answer: (assetIds) => ({ taken: assetIds.length, duplicates: 0 }),
        leaves: false,
        destination: "summer",
    },
    {
        name: "A recycle",
        view: "repository",
        act: (actions, assetIds) => actions.recycleAssets({ assetIds }),
        answer: (assetIds, external = []) => ({
            recycled: assetIds.length,
            external,
        }),
        leaves: true,
    },
    {
        name: "A sort",
        view: "triage",
        act: (actions, assetIds) => actions.sortAssets({ assetIds }),
        answer: (assetIds) => ({ sorted: assetIds.length }),
        leaves: true,
    },
    {
        name: "An add to an album",
        view: "repository",
        act: (actions, assetIds) =>
            actions.addAssetsToAlbum({ albumId: "portfolio", assetIds }),
        answer: (assetIds) => ({ added: assetIds.length }),
        leaves: false,
        counts: ["albums"],
    },
    {
        name: "A removal from an album",
        view: "repository",
        act: (actions, assetIds) =>
            actions.removeAssetsFromAlbum({ albumId: "portfolio", assetIds }),
        answer: (assetIds) => ({ removed: assetIds.length }),
        leaves: true,
        counts: ["albums"],
    },
    {
        name: "A set to a Location",
        view: "repository",
        act: (actions, assetIds) =>
            actions.setAssetsLocation({ locationId: "lisbon", assetIds }),
        answer: (assetIds) => ({ set: assetIds.length, replaced: 0 }),
        leaves: false,
        counts: ["locations", "triage"],
    },
    {
        name: "A removal from a Location",
        view: "repository",
        act: (actions, assetIds) =>
            actions.removeAssetsFromLocation({
                locationId: "lisbon",
                assetIds,
            }),
        answer: (assetIds) => ({ removed: assetIds.length }),
        leaves: true,
        counts: ["locations", "triage"],
    },
]

// The Recent destination a move makes is tested with `MOVES` and the drops
for (const { name, view, act, answer } of ACTIONS.filter(
    ({ destination }) => !destination,
)) {
    test(`${name} makes no Recent destination`, async () => {
        const acting = act(actionsIn(view), ["A", "B"])
        requests.shift()({ data: answer(["A", "B"]) })
        await acting

        assert.deepEqual(readRecentDestinations("library"), [])
    })
}

for (const { name, view, act, answer, leaves, counts } of ACTIONS) {
    const taken = ["A", "B"]

    test(`${name} deselects affected assets even on collapsed pages, preserves newer picks and asks for its counts`, async () => {
        const assetIds = [...taken, "folded"]
        assetIds.forEach((id) => selection().select(id))

        const acting = act(actionsIn(view), assetIds)
        selection().select("D")
        requests.shift()({ data: answer(assetIds) })
        await acting

        assert.deepEqual(selection().toArray(), ["D"])
        assert.deepEqual(
            painted(),
            leaves ? ["C", "D selected"] : ["A", "B", "C", "D selected"],
        )
        assert.deepEqual(countsAsked, counts ?? EVERY_COUNT)
    })

    test(`${name} preserves Select all and its Exclusions when it finishes after Select all`, async () => {
        taken.forEach((id) => selection().select(id))

        const acting = act(actionsIn(view), taken)
        selection().selectAll()
        selection().toggleExclusion("C")
        requests.shift()({ data: answer(taken) })
        await acting

        assert.equal(selection().isAll, true)
        assert.equal(
            selection().label,
            `All ${leaves ? 1232 : 1234} selected except 1`,
        )
        assert.deepEqual(
            painted(),
            leaves
                ? ["C excluded", "D selected"]
                : ["A selected", "B selected", "C excluded", "D selected"],
        )
    })

    test(`${name} on one excluded asset preserves Select all and the other Exclusions`, async () => {
        selection().selectAll()
        selection().toggleExclusion("A")
        selection().toggleExclusion("C")

        const acting = act(actionsIn(view), ["A"])
        requests.shift()({ data: answer(["A"]) })
        await acting

        assert.equal(selection().isAll, true)
        assert.deepEqual(selection().excludedIds(), leaves ? ["C"] : ["A", "C"])
        assert.equal(
            selection().label,
            leaves
                ? "All 1233 selected except 1"
                : "All 1234 selected except 2",
        )
    })
}

test("Assets set to a Location leave the results of other Locations, and results that show it keep them", async () => {
    for (const [shown, left] of [
        ["view=repository&locationId=porto", ["C", "D"]],
        ["view=repository&locationId=porto,faro", ["C", "D"]],
        ["view=repository&locationId=porto,lisbon", ["A", "B", "C", "D"]],
        ["view=repository&folderId=trips", ["A", "B", "C", "D"]],
    ]) {
        show("A", "B", "C", "D")
        Alpine.store(Const.state.searchParams).resultsLanded(shown)

        const setting = actionsIn("repository").setAssetsLocation({
            locationId: "lisbon",
            assetIds: ["A", "B"],
        })
        requests.shift()({ data: { set: 2, replaced: 2 } })
        await setting

        assert.deepEqual(painted(), left, shown)
    }
})

test("Moving assets out of Trash preserves picks for duplicates and leaves Select all unchanged", async () => {
    const movePicked = async (meanwhile) => {
        show("A", "B", "C", "D")
        selection().reset()
        const picked = ["A", "B", "C"]
        picked.forEach((id) => selection().select(id))
        const moving = actionsIn(Const.views.trashbin).moveAssets({
            folderId: "summer",
            assetIds: picked,
        })
        meanwhile()
        requests.shift()({
            data: { moved: 2, duplicates: ["C"], external: [] },
        })
        await moving
    }

    await movePicked(() => {})
    assert.deepEqual(selection().toArray(), ["C"])
    assert.deepEqual(painted(), ["C selected", "D"])

    setTotal(1234)
    await movePicked(() => selection().selectAll())
    assert.equal(selection().isAll, true)
    assert.equal(selection().label, "All 1232 selected")
    assert.deepEqual(painted(), ["C selected", "D selected"])
})

// The answer to the dialog names none, so there the cells say which they are (`batch-op-dialog.test.mjs`)
for (const { name, view, act, answer } of ACTIONS.filter(
    ({ name }) => /move|recycle/.test(name) && !/dialog/.test(name),
)) {
    test(`${name} keeps skipped External assets picked and in the grid, including on collapsed pages, and updates only the other assets`, async () => {
        // Grouped by Location, X has two cells, and the results are of a folder outside of which the destination is
        show("A", "X", "B", "X", "Y")
        explorer = { root: null, summer: "root", winter: "root" }
        at(`view=${view}&folderId=winter`)
        const run = async (taken, left) => {
            const assetIds = [...taken, ...left]
            selection().reset()
            assetIds.forEach((id) => selection().select(id))
            const acting = act(actionsIn(view), assetIds)
            requests.shift()({ data: answer(taken, left) })
            await acting
            assert.deepEqual(selection().toArray(), left)
        }

        await run(["A", "folded"], ["X", "external and folded"])
        assert.deepEqual(painted(), ["X selected", "B", "X selected", "Y"])
        assert.deepEqual(rowsRead, [["A", "folded"]])
        assert.equal(Alpine.store(Const.state.resultsTotal).count, 1233)

        // Of External assets alone nothing changes
        await run([], ["X", "Y", "external and folded"])
        assert.deepEqual(painted(), [
            "X selected",
            "B",
            "X selected",
            "Y selected",
        ])
        assert.equal(Alpine.store(Const.state.resultsTotal).count, 1233)
    })
}

const searchParams = () => Alpine.store(Const.state.searchParams)

/** The results of `query` are on show, which is also the search last asked for */
function at(query) {
    searchParams().merge(Object.fromEntries(new URLSearchParams(query)))
    searchParams().resultsLanded(query)
}

/** The two ways to move picked A and B to summer, each with the server's answer once it took both, one or neither */
const MOVES = [
    {
        way: "a drop",
        move: (actions, assetIds) =>
            actions.moveAssets({ folderId: "summer", assetIds }),
        answer: { moved: 2, duplicates: [], external: [] },
        tookOne: { moved: 1, duplicates: ["A"], external: [] },
        tookNone: { moved: 0, duplicates: ["A"], external: ["B"] },
    },
    {
        way: "its dialog",
        move: moveByDialog,
        answer: { taken: 2, duplicates: 0 },
        tookOne: { taken: 1, duplicates: 0 },
        tookNone: { taken: 0, duplicates: 0 },
    },
]

for (const { way, move, answer, tookOne, tookNone } of MOVES) {
    /** Moves A and B, picked over the results of `query`, to summer, `meanwhile` happening before the answer */
    const moveFrom = async (query, meanwhile = () => {}) => {
        show("A", "B", "C", "D")
        explorer = {
            root: null,
            trips: "root",
            summer: "trips",
            winter: "root",
        }
        at(query)
        selection().reset()
        selection().select("A")
        selection().select("B")
        const moving = move(actionsIn(Const.views.repository), ["A", "B"])
        meanwhile()
        requests.shift()({ data: answer })
        await moving
        assert.equal(selection().isEmpty, true)
        return painted()
    }
    const STAY = ["A", "B", "C", "D"]
    const LEFT = ["C", "D"]

    test(`After a move via ${way}, cells leave folder results only when the destination is outside the viewed folder`, async () => {
        for (const [query, expected] of [
            ["view=repository", STAY],
            ["view=repository&albumId=best", STAY],
            ["view=repository&folderId=root", STAY],
            ["view=repository&folderId=trips", STAY],
            ["view=repository&folderId=summer", STAY],
            ["view=repository&folderId=winter", LEFT],
            ["view=triage&folderId=trips", STAY],
            ["view=triage&folderId=winter", LEFT],
            // One no tree lists, deleted by another account, say
            ["view=repository&folderId=gone", LEFT],
        ]) {
            assert.deepEqual(await moveFrom(query), expected, query)
        }
    })

    test(`A move via ${way} uses the folder displayed when the response arrives`, async () => {
        const from = (query, next) => moveFrom(query, () => at(next))
        const winter = "view=repository&folderId=winter"
        const summer = "view=repository&folderId=summer"

        assert.deepEqual(await from(winter, summer), STAY)
        assert.deepEqual(await from(winter, "view=repository"), STAY)
        assert.deepEqual(await from(summer, winter), LEFT)
        assert.deepEqual(await from("view=repository", winter), LEFT)
    })

    test(`A move via ${way} uses the folder in the displayed results even if a newer search is pending or failed`, async () => {
        const asked = (folderId) => () => searchParams().merge({ folderId })
        const viewing = (folderId) => `view=repository&folderId=${folderId}`

        assert.deepEqual(
            await moveFrom(viewing("winter"), asked("summer")),
            LEFT,
        )
        assert.deepEqual(
            await moveFrom(viewing("summer"), asked("winter")),
            STAY,
        )
    })

    test(`A move via ${way} uses the destination path at selection time even if the active explorer tab changes`, async () => {
        const closeTree = () => (explorer = {})
        const viewing = (folderId) => `view=repository&folderId=${folderId}`

        assert.deepEqual(await moveFrom(viewing("trips"), closeTree), STAY)
        assert.deepEqual(await moveFrom(viewing("winter"), closeTree), LEFT)
    })

    test(`A move via ${way} records a Recent destination only when at least one asset moves`, async () => {
        const actions = actionsIn(Const.views.trashbin)
        for (const [data, expected] of [
            [tookNone, []],
            [tookOne, ["summer"]],
        ]) {
            const moving = move(actions, ["A", "B"])
            requests.shift()({ data })
            await moving
            assert.deepEqual(readRecentDestinations("library"), expected)
        }
    })

    test(`Move follow-up via ${way} still runs when the browser cannot store Recent destinations`, async () => {
        const refuse = () => (globalThis.localStorage = refusingStorage())
        assert.deepEqual(
            await moveFrom("view=repository&folderId=winter", refuse),
            LEFT,
        )
        assert.deepEqual(rowsRead, [["A", "B"]])
    })
}

test("Folder drops store Recent destinations by Library and newest first, including the root, while failed drops change nothing", async () => {
    explorer = { root: null, trips: "root", summer: "trips" }
    const drop = async (folderId, { answered, repoId } = {}) => {
        const moving = actionsIn(Const.views.repository, repoId).moveAssets({
            folderId,
            assetIds: ["A"],
        })
        requests.shift()(
            answered ?? { data: { moved: 1, duplicates: [], external: [] } },
        )
        await moving
        return readRecentDestinations(repoId ?? "library")
    }

    assert.deepEqual(await drop("summer"), ["summer"])
    assert.deepEqual(await drop("root"), ["root", "summer"])
    // One the explorer does not list
    assert.deepEqual(await drop("gone"), ["gone", "root", "summer"])
    assert.deepEqual(await drop("summer"), ["summer", "gone", "root"])

    const refused = Promise.reject(new Error("The folder is in the Trash"))
    assert.deepEqual(await drop("trips", { answered: refused }), [
        "summer",
        "gone",
        "root",
    ])

    assert.deepEqual(await drop("harbor", { repoId: "other" }), ["harbor"])
    assert.deepEqual(readRecentDestinations("library"), [
        "summer",
        "gone",
        "root",
    ])
})

test("Dropping on a folder absent from the explorer removes affected cells from other folder results only", async () => {
    for (const [query, expected] of [
        ["view=repository&folderId=trips", ["B", "C", "D"]],
        ["view=repository&folderId=summer", ["A", "B", "C", "D"]],
        ["view=repository", ["A", "B", "C", "D"]],
    ]) {
        show("A", "B", "C", "D")
        at(query)
        const moving = actionsIn(Const.views.repository).moveAssets({
            folderId: "summer",
            assetIds: ["A"],
        })
        requests.shift()({
            data: { moved: 1, duplicates: [], external: [] },
        })
        await moving
        assert.deepEqual(painted(), expected, query)
    }
})

test("A partial move clears all original picks and removes their cells from the folder results", async () => {
    at("view=repository&folderId=winter")
    for (const taken of [1, 0]) {
        show("A", "B", "C", "D")
        selection().select("A")
        selection().select("B")
        const moving = moveByDialog(actionsIn(Const.views.repository), [
            "A",
            "B",
        ])
        requests.shift()({ data: { taken, duplicates: 0 } })
        await moving

        assert.equal(selection().isEmpty, true)
        assert.deepEqual(painted(), ["C", "D"])
    }
})

test("A move leaves the current grid unchanged when it contains none of the original assets", async () => {
    for (const view of ["repository", "triage", "trashbin"]) {
        show("C", "D")
        selection().select("C")
        at(`view=${view}&folderId=winter`)
        const moving = moveByDialog(actionsIn(view), ["A", "B"])
        requests.shift()({ data: { taken: 2, duplicates: 0 } })
        await moving

        assert.deepEqual(painted(), ["C selected", "D"])
        assert.equal(Alpine.store(Const.state.resultsTotal).count, 1234)
    }
})

test("Removing all cells for an asset clears its pick or Exclusion", () => {
    // A twice, as in two groups
    show("A", "B", "A", "C", "D")
    selection().select("A")
    selection().select("B")

    // As when a correction of its Face takes it out of the Person's results
    removeAssetsFromGrid(["A"])
    assert.deepEqual(selection().toArray(), ["B"])
    assert.equal(selection().label, "1 selected")

    selection().selectAll()
    selection().toggleExclusion("B")
    selection().toggleExclusion("C")
    removeAssetsFromGrid(["B"])
    assert.equal(selection().isAll, true)
    assert.deepEqual(selection().excludedIds(), ["C"])
    assert.equal(selection().label, "All 1232 selected except 1")
})
