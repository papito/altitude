/**
 * What the Add folder dialog's form does with a press made on its "Add multiple" link, which changes the form under the
 * pointer (`altitude/static/js/alpine/components/add-folder-dialog.js`): the later presses of a double click leave the focus
 * in the field that took it. The click that follows submits nothing, by the rule of every dialog (`js/common/stray-press.js`).
 * Run by `make test-js`.
 */
import { test } from "node:test"
import assert from "node:assert/strict"
import { standInForBrowser } from "./stand-ins.mjs"

standInForBrowser()

const { addFolderDialog } =
    await import("../../altitude/static/js/alpine/components/add-folder-dialog.js")

/** Whether `handler` cancels an event of these properties */
function cancels(handler, properties) {
    let isCancelled = false
    handler({
        ...properties,
        preventDefault: () => {
            isCancelled = true
        },
    })
    return isCancelled
}

test("The later presses of a double click on the Add folders button leave the focus where it is, and no other press", () => {
    const { keepFieldFocus } = addFolderDialog()

    assert.equal(cancels(keepFieldFocus, { detail: 1 }), false)
    assert.equal(cancels(keepFieldFocus, { detail: 2 }), true)
    assert.equal(cancels(keepFieldFocus, { detail: 3 }), true)
})
