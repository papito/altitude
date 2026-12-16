/**
 * The rows of the folder tree (`js/common/folder-tree.js`). The ⋯ menu: which of its actions are disabled, for whom, and that
 * they follow the folder's count while the menu stays as it was built (`js/common/context-menu-markup.js`,
 * `js/models/folder.js`). When the rows are built again (`js/common/asset-count.js`). How the rows of an External folder differ:
 * their glyph, their words, their menu, and that they are neither dragged nor dropped on (`js/common/external-row.js`). The
 * modules are the page's own, on stand-ins for the document and its elements; a menu opens by the event the browser tells its
 * panel of. Run by `make test-js`.
 */
import { after, beforeEach, test } from "node:test"
import assert from "node:assert/strict"
import { StandInElement, standInForBrowser, turn } from "./stand-ins.mjs"

const listEl = new StandInElement()
listEl.id = "rootFolderList"
const actionsHostEl = new StandInElement()
actionsHostEl.id = "folderActions"
Object.defineProperty(actionsHostEl, "childElementCount", {
    get: () => actionsHostEl.children.length,
})

const elementOf = (id) =>
    [...listEl.all(), ...actionsHostEl.all()].find((el) => el.id === id) ?? null

/** What the server answers for the folder tree, and how many times it was asked */
let tree
let asked = 0
/** What the page wrote to the server, and what that answers */
const written = []
let answerWrite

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
        put: async (path, body) => {
            written.push([path, body])
            return answerWrite()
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

/**
 * The tree of the folders Trips and, in it, Lisbon, with as many assets in each, those below it counted; with a
 * `status`, Trips is the top folder of an External folder of that status
 */
const treeOf = ({ trips, lisbon = 0, status }) => ({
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
            ...(status && {
                externalFolderId: "external",
                externalFolderStatus: status,
            }),
            children: [
                {
                    id: "lisbon",
                    name: "Lisbon",
                    parentId: "trips",
                    numOfChildren: 0,
                    numOfAssets: lisbon,
                    ...(status && { externalFolderId: "external" }),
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
    actionsHostEl.children = []
    document.body.dataset = {}
    document.body.hasAttribute = () => false
    asked = 0
    written.length = 0
})

// With no External folder in the tree nothing is waiting to read it again, which would keep the run going
after(() => render({ trips: 0 }))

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

test("A count refresh keeps the rows whose counts alone changed, and builds them again for a changed status of an External folder", async () => {
    await render({ trips: 3, status: "available" })
    const rowEl = elementOf("folder-trips")

    await patch({ trips: 2, status: "available" })
    assert.equal(elementOf("folder-trips"), rowEl)
    assert.equal(countOf("trips"), "(2)")

    await patch({ trips: 2, status: "unavailable" })
    assert.notEqual(elementOf("folder-trips"), rowEl)
    assert.equal(countOf("trips"), "(2)")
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

test("The root folder's menu offers neither Search here nor Delete, an Admin's alone the External folder history, and an account without Organize has none there", async () => {
    await render({ trips: 0 }, organize)
    assert.deepEqual(openMenuOf("root"), { "Add folder": true })

    await render({ trips: 0 }, recycle)
    assert.equal(elementOf("menu-root"), null)

    await renderForAdmin({ trips: 0 })
    assert.deepEqual(openMenuOf("root"), {
        "Add folder": true,
        "External folder history": true,
    })
    // The Library's History dialog, with no External folder, in the general host, which has room for it
    const historyEl = [...elementOf("menu-root").all()].find(
        (el) => el.textContent === "External folder history",
    )
    assert.equal(
        historyEl.getAttribute("hx-get"),
        "/htmx/external-folders/r/library/dialogs/history",
    )
    assert.equal(historyEl.getAttribute("hx-target"), "#modalContent")
    assert.equal(historyEl.getAttribute("hx-vals"), "{}")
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

const STATUSES = ["available", "scanning", "paused", "unavailable", "on_hold"]

/** The explorer renders the tree for an Admin, who holds every Permission */
async function renderForAdmin(counts) {
    document.body.hasAttribute = (name) => name === "data-app-admin"
    await render(counts, organize, recycle)
}

const iconOf = (folderId) => elementOf(`folder-icon-${folderId}`)
const controlsOf = (folderId) => elementOf(`folder-${folderId}`).children[0]
const isDragged = (folderId) =>
    controlsOf(folderId).classList.contains("drag-drop")
const isDropTarget = (folderId) =>
    controlsOf(folderId).classList.contains("dropzone")

/** What follows the name, and what a screen reader is told after the row */
const wordsOf = (folderId) => [
    elementOf(`folderName-${folderId}`).dataset.externalState,
    controlsOf(folderId)
        .children.filter((el) => el.className === "visually-hidden")
        .map((el) => el.textContent)
        .join(""),
]

test("Every row of an External folder has the eye on its glyph, slashed while the directory is unavailable, and no other row has one", async () => {
    for (const status of STATUSES) {
        await render({ trips: 2, lisbon: 1, status })
        for (const folderId of ["trips", "lisbon"]) {
            const { classList } = iconOf(folderId)
            assert.equal(classList.contains("external-icon"), true, status)
            assert.equal(
                classList.contains("unavailable"),
                status === "unavailable",
                status,
            )
        }
        assert.equal(iconOf("root").classList.contains("external-icon"), false)
        assert.equal(wordsOf("root")[1], "")
    }

    await render({ trips: 2, lisbon: 1 })
    for (const folderId of ["trips", "lisbon"]) {
        assert.equal(
            iconOf(folderId).classList.contains("external-icon"),
            false,
        )
        assert.deepEqual(wordsOf(folderId), [undefined, ""])
    }
})

test("The top row alone says what the External folder is doing, each state in words of its own, and its name stays the name", async () => {
    const said = []
    for (const status of STATUSES) {
        await render({ trips: 2, lisbon: 1, status })
        const [seen, spoken] = wordsOf("trips")
        said.push(seen)
        assert.equal(
            spoken,
            seen ? `, External folder, ${seen}` : ", External folder",
        )
        assert.deepEqual(wordsOf("lisbon"), [undefined, ", External folder"])
        assert.equal(elementOf("folderName-trips").textContent, "Trips")
    }
    assert.deepEqual(said, [
        undefined,
        "scanning now",
        "paused",
        "unavailable",
        "on hold",
    ])

    await render({ trips: 2 })
    assert.deepEqual(wordsOf("trips"), [undefined, ""])
})

test("The rows of an External folder are neither dragged nor dropped on, whoever sees them, and the others are both", async () => {
    await renderForAdmin({ trips: 2, lisbon: 1, status: "available" })
    for (const folderId of ["trips", "lisbon"]) {
        assert.equal(isDragged(folderId), false)
        assert.equal(isDropTarget(folderId), false)
    }
    assert.equal(isDropTarget("root"), true)

    await renderForAdmin({ trips: 2, lisbon: 1 })
    for (const folderId of ["trips", "lisbon"]) {
        assert.equal(isDragged(folderId), true)
        assert.equal(isDropTarget(folderId), true)
    }
})

test("An Admin's menu of an External folder scans, opens, reads the history of and deletes it, and those below it are only searched in", async () => {
    for (const status of STATUSES) {
        await renderForAdmin({ trips: 2, lisbon: 1, status })
        assert.deepEqual(openMenuOf("trips"), {
            "Search here": true,
            "Scan now": !["paused", "scanning"].includes(status),
            "External folder…": true,
            History: true,
            "Delete…": true,
        })
        assert.deepEqual(openMenuOf("lisbon"), { "Search here": true })
    }

    const actionOf = (label) =>
        [...elementOf("menu-trips").all()].find(
            (el) => el.textContent === label,
        )
    // The dialogs have the room of the general host, and the delete is by the row
    for (const [label, dialog, target] of [
        ["External folder…", "external-folder", "#modalContent"],
        ["History", "history", "#modalContent"],
        ["Delete…", "delete", "#popoverContent"],
    ]) {
        const el = actionOf(label)
        assert.equal(
            el.getAttribute("hx-get"),
            `/htmx/external-folders/r/library/dialogs/${dialog}`,
        )
        assert.equal(el.getAttribute("hx-target"), target)
        assert.equal(
            el.getAttribute("hx-vals"),
            '{"externalFolderId":"external"}',
        )
    }
})

test("Anybody else's menu of an External folder has Search here alone, whatever Permissions they hold", async () => {
    await render({ trips: 2, status: "on_hold" }, organize, recycle)
    assert.deepEqual(openMenuOf("trips"), { "Search here": true })
    assert.deepEqual(openMenuOf("lisbon"), { "Search here": false })
    assert.deepEqual(openMenuOf("root"), { "Add folder": true })

    await render({ trips: 2, status: "on_hold" })
    assert.deepEqual(openMenuOf("trips"), { "Search here": true })
    assert.equal(elementOf("menu-root"), null)
})

test("Add External folder alone stands beside Add folder for an Admin, and for nobody else", async () => {
    await renderForAdmin({ trips: 2 })
    assert.deepEqual(
        actionsHostEl.children.map((el) => el.id),
        ["addFolderBtn", "addExternalFolderBtn"],
    )
    // It opens the general modal, which has room for it
    assert.equal(
        actionsHostEl.children[1].getAttribute("hx-target"),
        "#modalContent",
    )

    actionsHostEl.children = []
    document.body.hasAttribute = () => false
    await render({ trips: 2 }, organize, recycle)
    assert.deepEqual(
        actionsHostEl.children.map((el) => el.id),
        ["addFolderBtn"],
    )
})

test("Scan now asks the server for a scan and tells the page what it answered", async () => {
    document.querySelector = () => null
    await renderForAdmin({ trips: 2, status: "available" })
    const told = []
    const hear = ({ detail }) => told.push(detail)
    document.body.addEventListener("EXTERNAL_FOLDERS_CHANGED_EVENT", hear)
    answerWrite = () => ({
        headers: { "app-success-detail": '{"message":"Scanning Trips"}' },
    })

    const scanEl = [...elementOf("menu-trips").all()].find(
        (el) => el.textContent === "Scan now",
    )
    scanEl.dispatchEvent(new Event("click"))
    await turn()

    document.body.removeEventListener("EXTERNAL_FOLDERS_CHANGED_EVENT", hear)
    assert.deepEqual(written, [
        [
            "/htmx/external-folders/r/library/scan",
            { externalFolderId: "external" },
        ],
    ])
    assert.deepEqual(told, [{ message: "Scanning Trips" }])
})

test("A read that nobody asked for leaves the rows of an open menu alone, and the next one builds them", async () => {
    await render({ trips: 2, status: "available" })
    const rowEl = elementOf("folder-trips")
    tree = treeOf({ trips: 2, status: "paused" })

    document.querySelector = () => elementOf("menu-trips")
    await refreshFolderCounts("library", { isUnasked: true })
    assert.equal(elementOf("folder-trips"), rowEl)

    document.querySelector = () => null
    await refreshFolderCounts("library", { isUnasked: true })
    assert.notEqual(elementOf("folder-trips"), rowEl)
    assert.equal(wordsOf("trips")[0], "paused")
})
