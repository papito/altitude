/**
 * The ⋯ menu of a folder's row (`js/common/folder-tree.js`): which of its actions are disabled, for whom, and that
 * they follow the folder's count while the menu stays as it was built (`js/common/context-menu-markup.js`,
 * `js/models/folder.js`). The modules are the page's own, on stand-ins for the document and its elements; a menu
 * opens by the event the browser tells its panel of. Run by `make test-js`.
 */
import { beforeEach, test } from "node:test"
import assert from "node:assert/strict"
import { standInForBrowser } from "./stand-ins.mjs"

/** A stand-in for an element: its place in the page, its attributes, and the few properties the builders write */
class StandInElement extends EventTarget {
    attributes = new Map()
    children = []
    style = { setProperty() {} }
    classList = { add() {}, remove() {}, toggle() {} }
    disabled = false

    // The page's attributes are written by name, or as `dataset` has them
    dataset = new Proxy(this.attributes, {
        get: (attributes, key) => attributes.get(dataName(key)),
        set: (attributes, key, value) => attributes.set(dataName(key), value),
    })

    setAttribute(name, value) {
        this.attributes.set(name, String(value))
    }

    getAttribute(name) {
        return this.attributes.get(name) ?? null
    }

    appendChild(child) {
        this.children.push(child)
        return child
    }

    append(...children) {
        this.children.push(...children)
    }

    set innerHTML(html) {
        assert.equal(html, "")
        this.children = []
    }

    contains() {
        return false
    }

    querySelectorAll() {
        return []
    }

    /** The element itself and all those below it, as the page has them */
    *all() {
        yield this
        for (const child of this.children) {
            if (child instanceof StandInElement) yield* child.all()
        }
    }
}

const dataName = (key) =>
    `data-${key.replace(/[A-Z]/g, (letter) => `-${letter.toLowerCase()}`)}`

const listEl = new StandInElement()
listEl.id = "rootFolderList"

const elementOf = (id) => [...listEl.all()].find((el) => el.id === id) ?? null

/** What the server answers for the folder tree, and how many times it was asked */
let tree
let asked = 0

standInForBrowser({
    page: {
        createElement: () => new StandInElement(),
        getElementById: elementOf,
    },
    http: {
        get: async () => {
            asked++
            return { data: tree }
        },
    },
})
globalThis.htmx = {
    process() {},
    find: (selector) => elementOf(selector.slice(1)),
}

const js = "../../altitude/static/js/"
const { Const } = await import(`${js}constants.js`)
const { Folder } = await import(`${js}models/folder.js`)
const { buildContextMenuCtrl } = await import(
    `${js}common/context-menu-markup.js`
)
const { recountIfEmpty, refreshFolderCounts, reloadFolderTree } = await import(
    `${js}common/folder-tree.js`
)

const { organize, recycle } = Const.permission

/** The tree of the folders Trips and, in it, Lisbon, with as many assets in each, those below it counted */
const treeOf = ({ trips, lisbon = 0 }) => ({
    id: "root",
    name: "Root",
    isRoot: true,
    numOfChildren: 1,
    numOfAssets: trips,
    children: [
        {
            id: "trips",
            name: "Trips",
            parentId: "root",
            numOfChildren: 1,
            numOfAssets: trips,
            children: [
                {
                    id: "lisbon",
                    name: "Lisbon",
                    parentId: "trips",
                    numOfChildren: 0,
                    numOfAssets: lisbon,
                    children: [],
                },
            ],
        },
    ],
})

/** The explorer renders the tree for an account that holds the Permissions */
async function render(counts, ...permissions) {
    document.body.dataset.appPermissions = permissions.join(" ")
    tree = treeOf(counts)
    await reloadFolderTree("library")
}

/** The counts change under the rows on show, as after a move */
async function patch(counts) {
    tree = treeOf(counts)
    await refreshFolderCounts("library")
}

const toggle = (panelEl, newState) =>
    panelEl.dispatchEvent(
        Object.assign(new Event("beforetoggle"), { newState }),
    )

/** The actions of a menu as it opens, by label, each with whether it can be used */
function open(panelEl) {
    toggle(panelEl, "open")
    return Object.fromEntries(
        [...panelEl.all()]
            .filter((el) => el.type === "button")
            .map((el) => [el.textContent, !el.disabled]),
    )
}

const openMenuOf = (folderId) => open(elementOf(`menu-${folderId}`))

/** The count a user reads in the folder's row */
const countOf = (folderId) => elementOf(`folder-count-${folderId}`).textContent

beforeEach(() => {
    listEl.children = []
    asked = 0
})

test("A menu asks whether an action is disabled each time it opens, not as it is built or closes", () => {
    const answers = [true, false, true]
    let questions = 0
    const [, panelEl] = buildContextMenuCtrl({
        triggerId: "trigger",
        panelId: "panel",
        ariaLabel: "Actions",
        entityAttr: Const.attributes.folderId,
        entityId: "trips",
        actions: [
            {
                label: "Search here",
                run() {},
                isDisabled: () => answers[questions++],
            },
            { label: "Rename", url: "/rename" },
        ],
    }).children
    assert.equal(questions, 0)

    assert.deepEqual(open(panelEl), { "Search here": false, Rename: true })
    toggle(panelEl, "closed")
    assert.equal(questions, 1)

    assert.deepEqual(open(panelEl), { "Search here": true, Rename: true })
    toggle(panelEl, "closed")

    assert.deepEqual(open(panelEl), { "Search here": false, Rename: true })
    assert.equal(questions, 3)
})

test("A folder is empty at a count of 0 and not at 1, and follows a count patched into its row, as the number on show does", async () => {
    await render({ trips: 1, lisbon: 0 })
    const rowEl = elementOf("folder-trips")
    assert.equal(Folder.find("trips").isEmpty(), false)
    assert.equal(Folder.find("lisbon").isEmpty(), true)
    assert.equal(countOf("trips"), "(1)")
    assert.equal(countOf("lisbon"), "")

    await patch({ trips: 0, lisbon: 0 })
    assert.equal(Folder.find("trips").isEmpty(), true)
    assert.equal(countOf("trips"), "")

    await patch({ trips: 12, lisbon: 12 })
    assert.equal(Folder.find("trips").isEmpty(), false)
    assert.equal(Folder.find("lisbon").isEmpty(), false)
    assert.equal(countOf("trips"), "(12)")
    assert.equal(countOf("lisbon"), "(12)")
    // The very row, patched and not rendered again
    assert.equal(elementOf("folder-trips"), rowEl)
})

test("Results that found something in a folder counted empty refresh the counts once, and no others ask", async () => {
    await render({ trips: 1, lisbon: 0 })
    assert.equal(asked, 1)

    // An asset came to Lisbon with the page none the wiser
    tree = treeOf({ trips: 2, lisbon: 1 })
    for (const folderId of ["trips", "root", "gone", ""]) {
        await recountIfEmpty("library", folderId)
    }
    assert.equal(asked, 1)

    await recountIfEmpty("library", "lisbon")
    assert.equal(asked, 2)
    assert.equal(countOf("lisbon"), "(1)")
    assert.equal(countOf("trips"), "(2)")
    assert.deepEqual(openMenuOf("lisbon"), { "Search here": true })

    await recountIfEmpty("library", "lisbon")
    assert.equal(asked, 2)
})

test("Results in a folder that a refresh still counts empty ask once each, with no loop", async () => {
    await render({ trips: 0 })
    await recountIfEmpty("library", "trips")
    assert.equal(asked, 2)
    assert.equal(Folder.find("trips").isEmpty(), true)
    await recountIfEmpty("library", "trips")
    assert.equal(asked, 3)
})

test("Results that land while the tree is loading wait for its counts", async () => {
    await render({ trips: 0 })
    tree = treeOf({ trips: 3 })
    const reload = reloadFolderTree("library")
    await recountIfEmpty("library", "trips")
    await reload
    assert.equal(asked, 2)
    assert.equal(countOf("trips"), "(3)")
})

test("Search here is all a Guest's menu has, disabled while the folder and those below it hold no assets", async () => {
    await render({ trips: 1, lisbon: 0 })
    const panelEl = elementOf("menu-lisbon")
    assert.deepEqual(openMenuOf("trips"), { "Search here": true })
    assert.deepEqual(openMenuOf("lisbon"), { "Search here": false })

    // The one asset of Trips is in Lisbon now
    await patch({ trips: 1, lisbon: 1 })
    assert.deepEqual(openMenuOf("lisbon"), { "Search here": true })
    assert.deepEqual(openMenuOf("trips"), { "Search here": true })

    await patch({ trips: 0, lisbon: 0 })
    assert.deepEqual(openMenuOf("lisbon"), { "Search here": false })
    assert.deepEqual(openMenuOf("trips"), { "Search here": false })
    // The very menu, so it followed the counts with nothing built again
    assert.equal(elementOf("menu-lisbon"), panelEl)
})

test("The root folder's menu offers neither Search here nor Delete, and an account without Organize has none there", async () => {
    await render({ trips: 0 }, organize)
    assert.deepEqual(openMenuOf("root"), { "Add folder": true })

    await render({ trips: 0 }, recycle)
    assert.equal(elementOf("menu-root"), null)
})

test("With Organize and without Recycle, Delete is always there, and disabled while the folder is not empty", async () => {
    const menuWith = ({ isEmpty }) => ({
        "Search here": !isEmpty,
        "Add folder": true,
        Rename: true,
        Delete: isEmpty,
    })
    await render({ trips: 1, lisbon: 0 }, organize)
    assert.deepEqual(openMenuOf("trips"), menuWith({ isEmpty: false }))
    assert.deepEqual(openMenuOf("lisbon"), menuWith({ isEmpty: true }))

    await patch({ trips: 1, lisbon: 1 })
    assert.deepEqual(openMenuOf("lisbon"), menuWith({ isEmpty: false }))

    await patch({ trips: 0, lisbon: 0 })
    assert.deepEqual(openMenuOf("lisbon"), menuWith({ isEmpty: true }))
    assert.deepEqual(openMenuOf("trips"), menuWith({ isEmpty: true }))
})

test("With Recycle, Delete is never disabled, and without Organize it is not there", async () => {
    await render({ trips: 1, lisbon: 0 }, organize, recycle)
    assert.equal(openMenuOf("trips").Delete, true)
    assert.equal(openMenuOf("lisbon").Delete, true)

    await render({ trips: 1, lisbon: 0 }, recycle)
    assert.deepEqual(openMenuOf("trips"), { "Search here": true })
    assert.deepEqual(openMenuOf("lisbon"), { "Search here": false })
})
