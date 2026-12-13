/**
 * What the Add folder dialog's form drops of a press made on its "Add multiple" link, which changes the form under the
 * pointer and the key (`altitude/static/js/alpine/components/add-folder-dialog.js`). Run by `make test-js`.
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

test("The later clicks of a double click on the Add folders button are cancelled, and no other", () => {
    const { dropLaterClick } = addFolderDialog()

    assert.equal(cancels(dropLaterClick, { detail: 1 }), false)
    assert.equal(cancels(dropLaterClick, { detail: 2 }), true)
    assert.equal(cancels(dropLaterClick, { detail: 3 }), true)
    // The browser presses the button for Return in a field, and for a key on the button: a click that counts none
    assert.equal(cancels(dropLaterClick, { detail: 0 }), false)
})

test("A held key's repeats are cancelled, and not its press", () => {
    const { dropRepeat } = addFolderDialog()

    assert.equal(cancels(dropRepeat, { repeat: false }), false)
    assert.equal(cancels(dropRepeat, { repeat: true }), true)
})
