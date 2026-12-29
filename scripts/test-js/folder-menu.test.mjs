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
import {
    everyFeatureOn,
    StandInElement,
    standInForBrowser,
    turn,
} from "./stand-ins.mjs"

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
        delete: async (path, { params }) => {
            written.push([path, params])
            return answerWrite()
        },
    },
})
/** The dialogs a script asked for */
const requested = []
globalThis.htmx = {
    process() {},
    ajax: (...request) => requested.push(request),
    find: (selector) => elementOf(selector.slice(1)),
}

const js = "../../altitude/static/js/"
const { Alpine } = await import(`${js}lib/alpine.esm.min.js`)
const { Const } = await import(`${js}constants.js`)
const { Folder } = await import(`${js}models/folder.js`)
const { buildContextMenuCtrl } = await import(
    `${js}common/context-menu-markup.js`
)
const { recountIfEmpty, refreshFolderCounts, reloadFolderTree } = await import(
    `${js}common/folder-tree.js`
)

/** The view and the triage filter that the page has in force */
let view
let showsTriaged
Alpine.store(Const.context.repoId, "library")
Alpine.store(Const.state.currentView, {
    get view() {
        return view
    },
    isTriageView: () => view === Const.views.triage,
})
Alpine.store(Const.state.searchParams, { showsTriaged: () => showsTriaged })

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

/** The actions of a menu as it opens, each by `keyOf` with whether it can be used */
function open(panelEl, keyOf = (el) => el.textContent) {
    toggle(panelEl, "open")
    return Object.fromEntries(
        [...panelEl.all()]
            .filter((el) => el.type === "button")
            .map((el) => [keyOf(el), !el.disabled]),
    )
}

/** An action by the dialog its markup requests, or by its label where it runs a script */
const dialogOrLabel = (el) =>
    el.getAttribute("hx-get")?.split("/").pop() ?? el.textContent

const openMenuOf = (folderId) =>
    open(elementOf(`menu-${folderId}`), dialogOrLabel)

const actionOf = (folderId, dialog) =>
    [...elementOf(`menu-${folderId}`).all()].find(
        (el) => el.type === "button" && dialogOrLabel(el) === dialog,
    )

/** What anyone who sees the Library can do with a folder that is not the root, which holds assets or none */
const viewing = (hasAssets) => ({ "Search here": hasAssets, Export: hasAssets })

/** The count a user reads in the folder's row */
const countOf = (folderId) => elementOf(`folder-count-${folderId}`).textContent

beforeEach(() => {
    listEl.children = []
    actionsHostEl.children = []
    document.body.dataset = everyFeatureOn()
    document.body.hasAttribute = () => false
    asked = 0
    written.length = 0
    requested.length = 0
    view = Const.views.repository
    showsTriaged = false
})

// With no External folder in the tree nothing is waiting to read it again, which would keep the run going
after(() => render({ trips: 0 }))

test("The menu checks whether actions are disabled each time it opens", () => {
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

test("The folder's empty state and displayed count follow count updates on its row", async () => {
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

test("A count refresh updates counts in place and rebuilds rows when an External folder's status changes", async () => {
    await render({ trips: 3, status: "available" })
    const rowEl = elementOf("folder-trips")

    await patch({ trips: 2, status: "available" })
    assert.equal(elementOf("folder-trips"), rowEl)
    assert.equal(countOf("trips"), "(2)")

    await patch({ trips: 2, status: "unavailable" })
    assert.notEqual(elementOf("folder-trips"), rowEl)
    assert.equal(countOf("trips"), "(2)")
})

test("A search that finds assets in a folder counted as empty triggers one count refresh", async () => {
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
    assert.deepEqual(openMenuOf("lisbon"), viewing(true))

    await recountIfEmpty("library", "lisbon")
    assert.equal(asked, 2)
})

test("Each result load requests at most one refresh when its folder still counts as empty", async () => {
    await render({ trips: 0 })
    await recountIfEmpty("library", "trips")
    assert.equal(asked, 2)
    assert.equal(Folder.find("trips").isEmpty(), true)
    await recountIfEmpty("library", "trips")
    assert.equal(asked, 3)
})

test("Search results that arrive while the tree loads wait for its counts", async () => {
    await render({ trips: 0 })
    tree = treeOf({ trips: 3 })
    const reload = reloadFolderTree("library")
    await recountIfEmpty("library", "trips")
    await reload
    assert.equal(asked, 2)
    assert.equal(countOf("trips"), "(3)")
})

test("A Guest can search and export a folder, both disabled for an empty subtree", async () => {
    await render({ trips: 1, lisbon: 0 })
    const panelEl = elementOf("menu-lisbon")
    assert.deepEqual(openMenuOf("trips"), viewing(true))
    assert.deepEqual(openMenuOf("lisbon"), viewing(false))

    // The one asset of Trips is in Lisbon now
    await patch({ trips: 1, lisbon: 1 })
    assert.deepEqual(openMenuOf("lisbon"), viewing(true))
    assert.deepEqual(openMenuOf("trips"), viewing(true))

    await patch({ trips: 0, lisbon: 0 })
    assert.deepEqual(openMenuOf("lisbon"), viewing(false))
    assert.deepEqual(openMenuOf("trips"), viewing(false))
    // The very menu, so it followed the counts with nothing built again
    assert.equal(elementOf("menu-lisbon"), panelEl)
})

test("The root menu omits Search here and Delete, offers history only to Admins and only Export without Organize", async () => {
    await render({ trips: 0 }, organize)
    assert.deepEqual(openMenuOf("root"), { Export: false, "add-folder": true })

    await render({ trips: 0 }, recycle)
    assert.deepEqual(openMenuOf("root"), { Export: false })

    // The Library's count reaches the menu, though the root's row shows none
    await patch({ trips: 1 })
    assert.deepEqual(openMenuOf("root"), { Export: true })
    await patch({ trips: 0 })
    assert.deepEqual(openMenuOf("root"), { Export: false })

    await renderForAdmin({ trips: 0 })
    assert.deepEqual(openMenuOf("root"), {
        Export: false,
        "add-folder": true,
        history: true,
    })
    // The Library's History dialog, with no External folder, in the general host, which has room for it
    const historyEl = actionOf("root", "history")
    assert.equal(
        historyEl.getAttribute("hx-get"),
        "/htmx/external-folders/r/library/dialogs/history",
    )
    assert.equal(historyEl.getAttribute("hx-target"), "#modalContent")
    assert.equal(historyEl.getAttribute("hx-vals"), "{}")
})

test("With Organize and without Recycle, Delete is offered but disabled for nonempty folders", async () => {
    const menuWith = ({ isEmpty }) => ({
        ...viewing(!isEmpty),
        "add-folder": true,
        "rename-folder": true,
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

test("Delete is enabled with Recycle and hidden without Organize", async () => {
    await render({ trips: 1, lisbon: 0 }, organize, recycle)
    assert.equal(openMenuOf("trips").Delete, true)
    assert.equal(openMenuOf("lisbon").Delete, true)

    await render({ trips: 1, lisbon: 0 }, recycle)
    assert.deepEqual(openMenuOf("trips"), viewing(true))
    assert.deepEqual(openMenuOf("lisbon"), viewing(false))
})

test("Delete asks first unless both the page and the server find the folder empty", async () => {
    document.querySelector = () => null
    const told = []
    const hear = ({ detail }) => told.push(detail)
    document.body.addEventListener("FOLDER_DELETED_EVENT", hear)
    const press = async () => {
        actionOf("lisbon", "Delete").dispatchEvent(new Event("click"))
        await turn()
    }
    const asked = () =>
        requested.map(([method, url, { target, values }]) => [
            method,
            url,
            target,
            values,
        ])
    const dialog = [
        "GET",
        "/htmx/folder/r/library/dialogs/delete-folder",
        "#popoverContent",
        { id: "lisbon" },
    ]
    const deletion = [
        "/htmx/folder/r/library",
        { id: "lisbon", onlyEmpty: true },
    ]

    await render({ trips: 1, lisbon: 1 }, organize, recycle)
    await press()
    assert.deepEqual([written, asked(), told], [[], [dialog], []])

    await patch({ trips: 0, lisbon: 0 })
    answerWrite = () => ({ status: 409, headers: {} })
    await press()
    assert.deepEqual(
        [written, asked(), told],
        [[deletion], [dialog, dialog], []],
    )

    answerWrite = () => ({
        status: 200,
        headers: { "app-success-detail": '{"undo":"u1"}' },
    })
    await press()
    document.body.removeEventListener("FOLDER_DELETED_EVENT", hear)
    assert.deepEqual(
        [written, asked(), told],
        [
            [deletion, deletion],
            [dialog, dialog],
            [{ id: "lisbon", undo: "u1" }],
        ],
    )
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

test("Only External folder rows show the eye icon, which is slashed when the directory is unavailable", async () => {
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

test("Only the External folder's root row shows its status, and the folder name stays unchanged", async () => {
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

test("External folder rows cannot be dragged or accept drops, regardless of Permissions", async () => {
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

test("Admins can scan, open, view history and delete an External folder, and can only search and export its descendants", async () => {
    for (const status of STATUSES) {
        await renderForAdmin({ trips: 2, lisbon: 1, status })
        assert.deepEqual(openMenuOf("trips"), {
            ...viewing(true),
            "Scan now": !["paused", "scanning"].includes(status),
            "external-folder": true,
            history: true,
            delete: true,
        })
        assert.deepEqual(openMenuOf("lisbon"), viewing(true))
    }

    // The dialogs have the room of the general host, and the delete is by the row
    for (const [dialog, target] of [
        ["external-folder", "#modalContent"],
        ["history", "#modalContent"],
        ["delete", "#popoverContent"],
    ]) {
        const el = actionOf("trips", dialog)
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

test("Other accounts can only search and export an External folder, regardless of Permissions", async () => {
    await render({ trips: 2, status: "on_hold" }, organize, recycle)
    assert.deepEqual(openMenuOf("trips"), viewing(true))
    assert.deepEqual(openMenuOf("lisbon"), viewing(false))
    assert.deepEqual(openMenuOf("root"), { Export: true, "add-folder": true })

    await render({ trips: 2, status: "on_hold" })
    assert.deepEqual(openMenuOf("trips"), viewing(true))
    assert.deepEqual(openMenuOf("root"), { Export: true })
})

test("Export follows Search here, above the rule that parts them from the folder's own actions", async () => {
    const topOf = (folderId) => {
        const [, actionsEl] = [...elementOf(`menu-${folderId}`).all()]
        return actionsEl.children
            .map((el) => el.textContent ?? "rule")
            .slice(0, 3)
    }

    await render({ trips: 1 })
    assert.deepEqual(topOf("trips"), ["Search here", "Export"])
    assert.deepEqual(topOf("root"), ["Export"])

    for (const status of [undefined, "available"]) {
        await renderForAdmin({ trips: 1, status })
        assert.deepEqual(topOf("trips"), ["Search here", "Export", "rule"])
    }
    assert.deepEqual(topOf("lisbon"), ["Search here", "Export"])
    assert.deepEqual(topOf("root"), ["Export", "rule", "Add folder"])
})

test("Export follows the view and the triage filter in force as the menu is used", async () => {
    await render({ trips: 1 })

    const valuesOf = (folderId) => {
        actionOf(folderId, "Export").dispatchEvent(new Event("click"))
        const [method, url, { target, values }] = requested.pop()
        assert.deepEqual(
            [method, url, target],
            ["POST", "/htmx/export/r/library/dialog", "#modalContent"],
        )
        return values
    }

    const ofTrips = { op: "export", folderId: "trips", fromFolder: "true" }
    assert.deepEqual(valuesOf("trips"), { ...ofTrips, view: "repository" })
    assert.deepEqual(valuesOf("root"), {
        ...ofTrips,
        folderId: "root",
        view: "repository",
    })

    // The very menu, so each is read as the menu is used. No count has the triaged assets that are in no folder
    await patch({ trips: 0 })
    assert.equal(openMenuOf("root").Export, false)
    showsTriaged = true
    assert.equal(openMenuOf("root").Export, true)
    assert.equal(openMenuOf("trips").Export, false)
    assert.deepEqual(valuesOf("trips"), {
        ...ofTrips,
        view: "repository",
        triaged: "true",
    })

    view = Const.views.triage
    showsTriaged = false
    assert.deepEqual(valuesOf("trips"), {
        ...ofTrips,
        view: "triage",
        triaged: "true",
    })
})

test("Only Admins see Add External folder beside Add folder", async () => {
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

test("Scan now requests a scan and informs the page of the response", async () => {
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

test("A background refresh leaves the rows in place while a menu is open and rebuilds them on the next refresh", async () => {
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
