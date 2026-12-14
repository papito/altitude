/**
 * The folder path rows of the grid's cells (`js/search-results/folder-paths.js`) after a move of assets
 * (`js/assets/asset-actions.js`) and after a change of the folders, by the trees the explorer reads
 * (`js/common/folder-tree.js`). The modules are the page's own, with Alpine's own stores, on stand-ins for the cells
 * and the explorer's elements. Every read of the tree waits until the test answers it, so a test says in which order
 * answers come. Run by `make test-js`.
 */
import { beforeEach, test } from "node:test"
import assert from "node:assert/strict"
import { StandInElement, standInForBrowser, turn } from "./stand-ins.mjs"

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
/** The External assets, of which the server moves none */
let external = []

const elementOf = (id) =>
    (listEl && [...listEl.all()].find((el) => el.id === id)) ?? null

standInForBrowser({
    page: {
        createElement: () => new StandInElement(),
        getElementById: elementOf,
        querySelectorAll(selector) {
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
globalThis.htmx = {
    process() {},
    find: (selector) => elementOf(selector.slice(1)),
}

const js = "../../altitude/static/js/"
const { Alpine } = await import(`${js}lib/alpine.esm.min.js`)
const { Const } = await import(`${js}constants.js`)
const { createAssetActions } = await import(`${js}assets/asset-actions.js`)
const { refreshFolderCounts, reloadFolderTree } = await import(
    `${js}common/folder-tree.js`
)
const { foldersOf } = await import(`${js}search-results/folder-paths.js`)
const { createSelectedAssetsStore } = await import(
    `${js}search-results/selection.js`
)

const nothing = () => {}
const actions = createAssetActions({
    context: { getRepoId: () => "library" },
    reloadNav: nothing,
    reloadFolderCounts: () => refreshFolderCounts("library"),
    reloadAlbumCounts: nothing,
    reloadLocationCounts: nothing,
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
        querySelector: (selector) => {
            assert.match(selector, /\.folderPath$/)
            return rowEl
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
    Alpine.store(Const.state.sequencesToCurate, { refresh: nothing })
    Alpine.store(Const.state.selectedAssets, createSelectedAssetsStore())
    listEl = null
    cells = []
    asked = 0
    written = []
    external = []
})

test("A folder's path is the names from the top level down to its own, and the root has none", () => {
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
        test(`${name}, with ${tab} on show, gives every cell of the moved assets the folder and then its path`, async () => {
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

test("A move to the top level empties the row and hides it, and one into a top-level folder has no separator", async () => {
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

test("An External asset dropped with others, which stays where it is, keeps its folder and its path", async () => {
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

test("A move that took no asset leaves the cells in their folder", async () => {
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

test("A folder renamed or moved changes the cells of the folders below it too, and those of no other", async () => {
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

test("A name is text, whatever it holds", async () => {
    const name = '<b title="x">R&D</b>'
    cells = [cell("A", "trips", "Trips")]
    refreshFolderCounts("library")
    await answer(treeOf({ ...trips, name }))
    assert.equal(rowOf(cells[0]).name, name)
    assert.deepEqual(paths(), [name])
})

test("A folder the tree leaves out, and no folder at all, leave the cells as they are", async () => {
    cells = [
        cell("A", "lisbon", "Family", "2024", "Lisbon"),
        cell("B", ""),
        cell("C", "trips", "Trips"),
    ]
    refreshFolderCounts("library")
    await answer(treeOf({ ...trips, name: "Journeys" }))
    assert.deepEqual(paths(), ["Family › 2024 › Lisbon", "", "Journeys"])
})

test("A row that shows its folder's path already is not written to, nor is a hidden one at the top level", async () => {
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

test("The folder a move made gives its cells their path once a tree lists it, with either tab on show", async () => {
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
    test(`${name} writes nothing, whichever answers first`, async () => {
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

test("A reload writes before the answer to a count refresh asked for after it, and nothing after it, failed or not", async (t) => {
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

test("A reload writes when neither count refresh asked for after it does, the first superseded and the second failed", async (t) => {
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

test("A count refresh that answers before the tab's first render renders the tree, the root alone too", async () => {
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
