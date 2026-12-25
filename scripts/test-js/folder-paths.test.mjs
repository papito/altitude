/**
 * The folder path rows of the grid's cells (`js/search-results/folder-paths.js`) after a move of assets
 * (`js/assets/asset-actions.js`) and after a change of the folders, and the eyes of the External assets' cells after a change of
 * their External folder's state, by the trees the explorer reads (`js/common/folder-tree.js`). The modules are the page's own, with Alpine's own stores, on stand-ins for the cells
 * and the explorer's elements. Every read of the tree waits until the test answers it, so a test says in which order
 * answers come. Run by `make test-js`.
 */
import { beforeEach, test } from "node:test"
import assert from "node:assert/strict"
import {
    notingReloads,
    StandInElement,
    standInForBrowser,
    turn,
} from "./stand-ins.mjs"

/** What the grid holds, in order */
let cells = []
/** The explorer's list of folders, null while another of its tabs is on show */
let listEl = null
/** The reads of the tree that wait for an answer, in the order asked, each with its `resolve` and `reject` */
let reads = []
/** How many times the tree was read */
let asked = 0
/** The assets whose rows were written to, once for each write */
let written = []
/** The icons that say which folder the results are of, where that is in an External folder: see `scopeIcon` */
let scopeIcons = []
/** The External assets, of which the server moves none */
let external = []

const elementOf = (id) =>
    (listEl && [...listEl.all()].find((el) => el.id === id)) ?? null

standInForBrowser({
    page: {
        createElement: () => new StandInElement(),
        getElementById: elementOf,
        querySelectorAll(selector) {
            if (selector.includes("#emptyResults")) return scopeIcons
            const [isThumbnail, assetId] =
                selector.match(/^#assets .*\[data-asset-id(?:="(.+)")?]$/) ?? []
            return isThumbnail
                ? cells
                      .map(({ thumbnailEl }) => thumbnailEl)
                      .filter(
                          ({ dataset }) =>
                              dataset.assetId === (assetId ?? dataset.assetId),
                      )
                : []
        },
    },
    http: {
        get: () =>
            new Promise((resolve, reject) => {
                asked++
                reads.push({
                    resolve: (tree) => resolve({ data: tree }),
                    reject: () => reject(new Error("No answer")),
                })
            }),
        put: async (_url, { assetIds }) => ({
            data: {
                moved: assetIds.filter((id) => !external.includes(id)).length,
                duplicates: [],
                external: assetIds.filter((id) => external.includes(id)),
            },
        }),
    },
})
// A User's page: the menu of an External folder's row has none of an Admin's actions
document.body.hasAttribute = () => false
globalThis.htmx = {
    process() {},
    find: (selector) => elementOf(selector.slice(1)),
}

const js = "../../altitude/static/js/"
const { Alpine } = await import(`${js}lib/alpine.esm.min.js`)
const { Const } = await import(`${js}constants.js`)
const { createAfterChange } = await import(`${js}assets/after-change.js`)
const { createAssetActions } = await import(`${js}assets/asset-actions.js`)
const { removeAssetsFromGrid } = await import(
    `${js}search-results/cell-removal.js`
)
const { refreshFolderCounts, reloadFolderTree } = await import(
    `${js}common/folder-tree.js`
)
const { foldersOf } = await import(`${js}search-results/folder-paths.js`)
const { createSelectedAssetsStore } = await import(
    `${js}search-results/selection.js`
)

const nothing = () => {}
const { afterChange } = createAfterChange({
    removeFromGrid: removeAssetsFromGrid,
    reloads: {
        ...notingReloads(nothing),
        folders: () => refreshFolderCounts("library"),
    },
})
const actions = createAssetActions({
    context: { getRepoId: () => "library" },
    afterChange,
    undoAction: nothing,
})

/** A folder of the tree as the server answers it, its ID its name in small letters, with those in it */
const folder = (name, ...children) => {
    const id = name.toLowerCase()
    return {
        id,
        name,
        numOfChildren: children.length,
        numOfAssets: 1,
        children: children.map((child) => ({ ...child, parentId: id })),
    }
}

/** The tree of the folders at the top level, whose root has the name it is stored under */
const treeOf = (...folders) => ({ ...folder("Root", ...folders), isRoot: true })

const lisbon = folder("Lisbon")
const family = folder("Family", folder("2024", lisbon))
const trips = folder("Trips")
const TREE = treeOf(family, trips)

/** An External folder of the tree, which says on its top row alone what it is doing */
const externalFolder = (name, externalFolderStatus, ...children) => {
    const within = (one) => ({
        ...one,
        externalFolderId: `external-${name}`,
        children: one.children.map(within),
    })
    return { ...within(folder(name, ...children)), externalFolderStatus }
}

/** A cell of the asset with the row the server rendered: the path's names, none for an asset in no folder or at the top level */
function cell(assetId, folderId, ...path) {
    const ancestors = path.slice(0, -1).join(" › ")
    const noting = (el) =>
        new Proxy(el, {
            set(target, property, value) {
                written.push(assetId)
                return Reflect.set(target, property, value)
            },
        })
    const partEls = {
        ".spoken": noting({ textContent: path.join(" › ") }),
        ".ancestors": noting({ textContent: ancestors }),
        ".name": noting({
            textContent: path.join(" › ").slice(ancestors.length),
        }),
    }
    const rowEl = noting({
        title: path.join(" › "),
        hidden: path.length === 0,
        querySelector: (selector) => partEls[selector],
    })
    const classList = { toggle: nothing }
    const cellEl = {
        dataset: { folderId },
        classList,
        // A cell of the Library's own asset has no eye to write to
        querySelector: (selector) => {
            const el = selector.endsWith(".folderPath")
                ? rowEl
                : cellEl.eyes?.[selector]
            assert.ok(el, `${assetId} has no ${selector}`)
            return el
        },
        thumbnailEl: {
            dataset: { assetId },
            classList,
            closest: () => cellEl,
        },
        rowEl,
    }
    return cellEl
}

/** The cell of an External asset, whose eyes the server rendered slashed where its folder `isAway` or its own file `isGone` */
function externalCell(
    { isAway = false, isGone = false },
    assetId,
    folderId,
    ...path
) {
    const eye = (isSlashed) => {
        const el = { isSlashed }
        el.classList = {
            toggle(name, to) {
                assert.equal(name, "unavailable")
                el.isSlashed = to
            },
        }
        return el
    }
    const cellEl = cell(assetId, folderId, ...path)
    cellEl.dataset.isExternal = "true"
    if (isGone) cellEl.dataset.isOriginalGone = "true"
    cellEl.eyes = {
        ".external-badge": eye(isAway || isGone),
        ".folderPath > .external-icon": eye(isAway),
    }
    return cellEl
}

/** Such an icon over results of the folder, with its eye as the server rendered it */
function scopeIcon(folderId, { isSlashed = false } = {}) {
    const el = {
        isSlashed,
        closest: () => ({ dataset: { resultsFolderId: folderId } }),
        classList: {
            toggle(name, to) {
                assert.equal(name, "unavailable")
                el.isSlashed = to
            },
        },
    }
    return el
}

/** Which eyes of each External cell are slashed, in grid order: that of its badge and that of its path row's icon */
const slashed = () =>
    cells
        .filter(({ eyes }) => eyes)
        .map(({ eyes }) => Object.values(eyes).map((el) => el.isSlashed))

/** A cell's row as it is now: its title, what is spoken, its two visible parts, and whether it is hidden */
const rowOf = ({ rowEl }) => ({
    title: rowEl.title,
    spoken: rowEl.querySelector(".spoken").textContent,
    ancestors: rowEl.querySelector(".ancestors").textContent,
    name: rowEl.querySelector(".name").textContent,
    hidden: rowEl.hidden,
})

/** The paths on show by cell, in grid order, each row being whole: none for a hidden one */
const paths = () =>
    cells.map((cellEl) => {
        const row = rowOf(cellEl)
        assert.equal(row.spoken, row.title)
        assert.equal(row.ancestors + row.name, row.title)
        assert.equal(row.hidden, row.title === "")
        return row.title
    })

/** The read of the tree asked first of those that wait is answered with `tree` */
async function answer(tree) {
    reads.shift().resolve(tree)
    await turn()
}

/** The explorer has its folders tab on show, with the tree rendered */
async function showFolders(tree = TREE) {
    listEl = new StandInElement()
    listEl.id = "rootFolderList"
    reloadFolderTree("library")
    await answer(tree)
}

/** A thumbnail dropped on the folder's row, and a move its dialog confirmed, each the same move of the assets */
const MOVES = {
    "A drop": (assetIds, folderPath) =>
        actions.moveAssets({ assetIds, folderId: folderPath.at(-1) }),
    "The dialog's move": async (assetIds, folderPath) =>
        actions.assetsMoved({
            assetIds,
            folderPath,
            name: folderPath.at(-1),
            taken: assetIds.length,
            duplicates: 0,
        }),
}

beforeEach(async () => {
    // A test that failed can have left a read out
    while (reads.length > 0) await answer(TREE)
    globalThis.Alpine = Alpine
    Alpine.store(Const.state.currentView, {
        isTrashBinView: () => false,
        isTriageView: () => false,
    })
    Alpine.store(Const.state.searchParams, {
        shownParams: () => ({}),
        showsTriaged: () => false,
    })
    Alpine.store(Const.state.selectedAssets, createSelectedAssetsStore())
    listEl = null
    scopeIcons = []
    cells = []
    asked = 0
    written = []
    external = []
})

test("A folder path starts at the top-level folder and ends at the folder itself, and the root has no path", () => {
    assert.deepEqual(
        [...foldersOf(TREE)].map(([id, { path }]) => [id, path]),
        [
            ["root", []],
            ["family", ["Family"]],
            ["2024", ["Family", "2024"]],
            ["lisbon", ["Family", "2024", "Lisbon"]],
            ["trips", ["Trips"]],
        ],
    )
})

for (const [name, move] of Object.entries(MOVES)) {
    for (const tab of ["the folders tab", "another explorer tab"]) {
        test(`${name} with ${tab} visible updates every moved asset cell with the folder name and path`, async () => {
            if (tab === "the folders tab") await showFolders()
            // Grouped by Location, A has two cells
            cells = [
                cell("A", "trips", "Trips"),
                cell("B", "trips", "Trips"),
                cell("A", "trips", "Trips"),
                cell("C", ""),
                cell("D", "root"),
            ]
            const askedBefore = asked

            await move(["A", "C"], ["root", "family", "2024", "lisbon"])
            assert.deepEqual(
                cells.map(({ dataset }) => dataset.folderId),
                ["lisbon", "trips", "lisbon", "lisbon", "root"],
            )
            assert.deepEqual(paths(), ["Trips", "Trips", "Trips", "", ""])

            await answer(TREE)
            const moved = "Family › 2024 › Lisbon"
            assert.deepEqual(paths(), [moved, "Trips", moved, moved, ""])
            assert.deepEqual(rowOf(cells[0]), {
                title: moved,
                spoken: moved,
                ancestors: "Family › 2024",
                name: " › Lisbon",
                hidden: false,
            })
            // The move's one read of the tree, for the counts
            assert.equal(asked, askedBefore + 1)
        })
    }
}

test("Moving to the root hides the folder row, and moving into a top-level folder shows no separator", async () => {
    const [up, down] = (cells = [
        cell("A", "lisbon", "Family", "2024", "Lisbon"),
        cell("B", "root"),
    ])
    const drop = MOVES["A drop"]

    await drop(["A"], ["root"])
    await drop(["B"], ["root", "trips"])
    await answer(TREE)
    await answer(TREE)

    assert.deepEqual(rowOf(up), {
        title: "",
        spoken: "",
        ancestors: "",
        name: "",
        hidden: true,
    })
    assert.deepEqual(rowOf(down), {
        title: "Trips",
        spoken: "Trips",
        ancestors: "",
        name: "Trips",
        hidden: false,
    })
})

test("A skipped External asset keeps its folder name and path when dropped with other assets", async () => {
    external = ["X"]
    cells = [cell("A", "root"), cell("X", "2024", "Family", "2024")]

    await MOVES["A drop"](["A", "X"], ["root", "trips"])
    await answer(TREE)
    assert.deepEqual(
        cells.map(({ dataset }) => dataset.folderId),
        ["trips", "2024"],
    )
    assert.deepEqual(paths(), ["Trips", "Family › 2024"])
})

for (const tab of ["the folders tab", "another explorer tab"]) {
    test(`With ${tab} visible, External asset cells show a slashed eye while their folder is unavailable and restore it when available`, async () => {
        const drive = (status) =>
            treeOf(
                externalFolder("Drive", status, folder("Harbour")),
                externalFolder("Family", "available"),
                trips,
            )
        if (tab === "the folders tab") await showFolders(drive("available"))
        cells = [
            externalCell({}, "A", "drive", "Drive"),
            externalCell({}, "B", "harbour", "Drive", "Harbour"),
            externalCell({}, "C", "family", "Family"),
            cell("D", "trips", "Trips"),
        ]
        const open = [false, false]
        const away = [true, true]

        for (const [status, below] of [
            ["scanning", open],
            ["unavailable", away],
            ["paused", open],
            ["unavailable", away],
            ["on_hold", open],
            ["available", open],
        ]) {
            refreshFolderCounts("library")
            await answer(drive(status))
            assert.deepEqual(slashed(), [below, below, open], status)
        }
        // Every path was right all along
        assert.deepEqual(written, [])
    })
}

test("A scoped results icon follows its External folder's status for descendants too and keeps its eye if the folder is omitted", async () => {
    for (const folderId of ["drive", "harbour"]) {
        const [title, empty] = [scopeIcon(folderId), scopeIcon(folderId)]
        scopeIcons = [title, empty]
        for (const status of ["unavailable", "available", "unavailable"]) {
            refreshFolderCounts("library")
            await answer(
                treeOf(externalFolder("Drive", status, folder("Harbour"))),
            )
            const isAway = status === "unavailable"
            assert.deepEqual(
                [title.isSlashed, empty.isSlashed],
                [isAway, isAway],
            )
        }
        refreshFolderCounts("library")
        await answer(TREE)
        assert.equal(title.isSlashed, true)
    }
})

test("An External asset's badge stays slashed while its own file is missing, independently of its folder icon", async () => {
    cells = [externalCell({ isGone: true }, "A", "drive", "Drive")]

    for (const [status, eyes] of [
        ["available", [true, false]],
        ["unavailable", [true, true]],
        ["available", [true, false]],
    ]) {
        refreshFolderCounts("library")
        await answer(treeOf(externalFolder("Drive", status)))
        assert.deepEqual(slashed(), [eyes], status)
    }
})

test("The cells can refresh the tree with another explorer tab open after the folder tab has loaded it", async (t) => {
    const drive = (status) => treeOf(externalFolder("Drive", status))
    // The tests before left a read due by the clock, which ends with their External folder
    refreshFolderCounts("library")
    await answer(TREE)
    cells = [externalCell({}, "A", "drive", "Drive")]
    t.mock.timers.enable({ apis: ["setTimeout"] })
    const answerNow = async (tree) => {
        reads.shift().resolve(tree)
        await new Promise(setImmediate)
    }

    listEl = new StandInElement()
    listEl.id = "rootFolderList"
    reloadFolderTree("library")
    await answerNow(drive("available"))

    listEl = null
    refreshFolderCounts("library")
    await answerNow(drive("available"))
    const askedBefore = asked

    t.mock.timers.tick(60_000)
    assert.equal(asked, askedBefore + 1)
    await answerNow(drive("unavailable"))
    assert.deepEqual(slashed(), [[true, true]])

    // With no External folder left there is nothing to follow
    t.mock.timers.tick(60_000)
    await answerNow(TREE)
    t.mock.timers.tick(600_000)
    assert.equal(asked, askedBefore + 2)
})

test("Cells keep their External badges when the tree omits their folder", async () => {
    cells = [externalCell({ isAway: true }, "A", "drive", "Drive")]
    refreshFolderCounts("library")
    await answer(TREE)
    assert.deepEqual(slashed(), [[true, true]])
})

test("A move that affects no assets keeps their folder labels", async () => {
    cells = [cell("A", "trips", "Trips")]
    actions.assetsMoved({
        assetIds: ["A"],
        folderPath: ["root", "family"],
        name: "Family",
        taken: 0,
        duplicates: 0,
    })
    await answer(TREE)
    assert.equal(cells[0].dataset.folderId, "trips")
    assert.deepEqual(paths(), ["Trips"])
})

test("Renaming or moving a folder updates cells for its descendants and leaves unrelated cells alone", async () => {
    await showFolders()
    cells = [
        cell("A", "lisbon", "Family", "2024", "Lisbon"),
        cell("B", "2024", "Family", "2024"),
        cell("C", "trips", "Trips"),
    ]

    reloadFolderTree("library")
    await answer(treeOf({ ...family, name: "Relatives" }, trips))
    assert.deepEqual(paths(), [
        "Relatives › 2024 › Lisbon",
        "Relatives › 2024",
        "Trips",
    ])

    reloadFolderTree("library")
    await answer(
        treeOf(folder("Family"), folder("Trips", folder("2024", lisbon))),
    )
    assert.deepEqual(paths(), [
        "Trips › 2024 › Lisbon",
        "Trips › 2024",
        "Trips",
    ])
})

test("A folder name is rendered as text even when it contains markup", async () => {
    const name = '<b title="x">R&D</b>'
    cells = [cell("A", "trips", "Trips")]
    refreshFolderCounts("library")
    await answer(treeOf({ ...trips, name }))
    assert.equal(rowOf(cells[0]).name, name)
    assert.deepEqual(paths(), [name])
})

test("Cells stay unchanged when their folder is missing from the tree or they have no folder", async () => {
    cells = [
        cell("A", "lisbon", "Family", "2024", "Lisbon"),
        cell("B", ""),
        cell("C", "trips", "Trips"),
    ]
    refreshFolderCounts("library")
    await answer(treeOf({ ...trips, name: "Journeys" }))
    assert.deepEqual(paths(), ["Family › 2024 › Lisbon", "", "Journeys"])
})

test("The folder path stays untouched when already correct or hidden at the root", async () => {
    cells = [
        cell("A", "lisbon", "Family", "2024", "Lisbon"),
        cell("B", "trips", "Trips"),
        cell("C", "root"),
        // Moved here from a top-level folder whose own name reads as the path of this one does
        cell("D", "2024", "Family › 2024"),
    ]

    refreshFolderCounts("library")
    await answer(TREE)
    assert.deepEqual([...new Set(written)], ["D"])
    assert.deepEqual(paths(), [
        "Family › 2024 › Lisbon",
        "Trips",
        "",
        "Family › 2024",
    ])
    assert.equal(rowOf(cells[3]).ancestors, "Family")

    written = []
    refreshFolderCounts("library")
    await answer(treeOf(family, { ...trips, name: "Journeys" }))
    assert.deepEqual([...new Set(written)], ["B"])
    assert.deepEqual(paths(), [
        "Family › 2024 › Lisbon",
        "Journeys",
        "",
        "Family › 2024",
    ])
})

test("Cells show a newly created destination's path once it appears in the tree, regardless of the active tab", async () => {
    const withPorto = treeOf(family, folder("Trips", folder("Porto")))
    const move = () => {
        cells = [cell("A", "lisbon", "Family", "2024", "Lisbon")]
        MOVES["The dialog's move"](["A"], ["root", "trips", "porto"])
        // As the folder is announced, after the move
        reloadFolderTree("library")
    }

    // The reload reads nothing, so the count refresh brings the tree
    move()
    assert.equal(reads.length, 1)
    await answer(withPorto)
    assert.deepEqual(paths(), ["Trips › Porto"])

    // The count refresh stands down for the reload
    await showFolders()
    move()
    assert.equal(reads.length, 2)
    await answer(withPorto)
    assert.deepEqual(paths(), ["Family › 2024 › Lisbon"])
    await answer(withPorto)
    assert.deepEqual(paths(), ["Trips › Porto"])
})

const named = (name) => treeOf({ ...trips, name })
const reload = () => reloadFolderTree("library")
const refresh = () => refreshFolderCounts("library")

/** The explorer's folders tab is on show, over a cell in the folder Trips, and the two reads of the tree wait for their answers */
async function ask(older, newer) {
    await showFolders()
    cells = [cell("A", "trips", "Trips")]
    const done = Promise.all([older(), newer()])
    const [olderRead, newerRead] = reads.splice(0)
    return { olderRead, newerRead, done }
}

/** The cell's path, which the explorer's row has for a name too */
function nameOnShow() {
    const [path] = paths()
    assert.equal(elementOf("folderName-trips").textContent, path)
    return path
}

for (const [name, older, newer] of [
    ["A count refresh superseded by a later one", refresh, refresh],
    ["A count refresh superseded by a later reload", refresh, reload],
    ["A reload superseded by a later one", reload, reload],
]) {
    test(`${name} leaves the paths unchanged regardless of response order`, async () => {
        for (const answersFirst of ["older", "newer"]) {
            const { olderRead, newerRead, done } = await ask(older, newer)
            if (answersFirst === "older") {
                olderRead.resolve(named("Older"))
                await turn()
                assert.equal(nameOnShow(), "Trips")
            }
            newerRead.resolve(named("Newer"))
            await turn()
            assert.equal(nameOnShow(), "Newer")
            olderRead.resolve(named("Older"))
            await done
            assert.equal(nameOnShow(), "Newer")
        }
    })
}

test("A reload updates the paths before a newer count refresh returns, with no further update even if the refresh fails", async (t) => {
    const error = t.mock.method(console, "error", nothing)

    const inOrder = await ask(reload, refresh)
    inOrder.olderRead.resolve(named("Older"))
    await turn()
    assert.equal(nameOnShow(), "Older")
    inOrder.newerRead.resolve(named("Newer"))
    await inOrder.done
    assert.equal(nameOnShow(), "Newer")

    for (const end of [
        (read) => read.resolve(named("Older")),
        (read) => read.reject(),
    ]) {
        const overtaken = await ask(reload, refresh)
        overtaken.newerRead.resolve(named("Newer"))
        await turn()
        assert.equal(nameOnShow(), "Newer")
        end(overtaken.olderRead)
        await overtaken.done
        assert.equal(nameOnShow(), "Newer")
    }
    assert.equal(error.mock.callCount(), 0)
})

test("A reload updates the paths when the first later count refresh is superseded and the second fails", async (t) => {
    t.mock.method(console, "error", nothing)
    await showFolders()
    cells = [cell("A", "trips", "Trips")]

    const done = Promise.all([reload(), refresh(), refresh()])
    const [reloadRead, firstRefresh, secondRefresh] = reads.splice(0)
    firstRefresh.resolve(named("First"))
    await turn()
    assert.equal(nameOnShow(), "Trips")
    secondRefresh.reject()
    await turn()
    assert.equal(nameOnShow(), "Trips")

    reloadRead.resolve(named("Reloaded"))
    await done
    assert.equal(nameOnShow(), "Reloaded")
})

test("A count refresh that finishes before the tab first renders draws the tree even when it contains only the root", async () => {
    // The tab was on show before, and is opened again
    await showFolders(treeOf())
    listEl.children = []
    const done = Promise.all([reload(), refresh()])
    const [reloadRead, refreshRead] = reads.splice(0)
    refreshRead.resolve(treeOf())
    await turn()
    reloadRead.resolve(treeOf())
    await done
    assert.notEqual(elementOf("folder-root"), null)
})
