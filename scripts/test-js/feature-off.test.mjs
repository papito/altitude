/**
 * What the page's own scripts do while a Feature of the Library is off: ask for nothing of it, which the server would refuse
 * (`altitude/static/js/stores/sequences-to-curate.js`, `altitude/static/js/common/folder-tree.js`), and do without its fields
 * (`altitude/static/js/alpine/components/search-panel.js`). Run by `make test-js`.
 */
import { test } from "node:test"
import assert from "node:assert/strict"
import { standInForBrowser } from "./stand-ins.mjs"

const asked = []
standInForBrowser({
    http: {
        get: async (url) => {
            asked.push(url)
            return { data: { count: 2, id: "root", children: [] } }
        },
    },
})

const { createSequencesToCurateStore } =
    await import("../../altitude/static/js/stores/sequences-to-curate.js")
const { searchPanel } =
    await import("../../altitude/static/js/alpine/components/search-panel.js")
const { refreshFolderCounts } =
    await import("../../altitude/static/js/common/folder-tree.js")
const { Alpine } =
    await import("../../altitude/static/js/lib/alpine.esm.min.js")
const { Const } = await import("../../altitude/static/js/constants.js")
const { createSearchParamsStore } =
    await import("../../altitude/static/js/stores/search-params.js")

test("Curation's queue is counted only while Triage is on", async () => {
    document.body.dataset.appPermissions = "CurateOwn Organize"
    const store = createSequencesToCurateStore()

    document.body.dataset.appFeatures = "albums people"
    await store.refresh()
    assert.deepEqual(asked, [])
    assert.equal(store.hasAny, false)

    document.body.dataset.appFeatures = "triage albums people"
    await store.refresh()
    assert.equal(asked.length, 1)
    assert.equal(store.count, 2)
})

test("The folder tree is read only while Folders is on", async () => {
    Alpine.store(Const.state.searchParams, createSearchParamsStore())
    asked.length = 0

    document.body.dataset.appFeatures = "triage albums people"
    await refreshFolderCounts("library")
    assert.deepEqual(asked, [])

    document.body.dataset.appFeatures = "folders"
    await refreshFolderCounts("library")
    assert.deepEqual(asked, ["/api/folder/r/library/tree"])
})

test("Clear empties the panel's fields while People is off, which leaves out the people match", () => {
    const cleared = []
    let focused = false
    const elements = {
        describe: { value: "a cactus", focus: () => (focused = true) },
        q: { value: "beach" },
    }
    const formEl = {
        elements,
        closest: () => null,
        querySelectorAll: () => [
            { dispatchEvent: (event) => cleared.push(event.type) },
        ],
    }
    const panel = Object.assign(searchPanel(), { $el: formEl, $refs: {} })
    panel.init()

    panel.clear()

    assert.deepEqual([elements.describe.value, elements.q.value], ["", ""])
    assert.deepEqual(cleared, ["search-panel-clear"])
    assert.equal(focused, true)
})
