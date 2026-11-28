/**
 * Which element of the results grid carries the next page's cursor, and which takes it when that element leaves
 * (`cursorHolderOf` and `cursorHeirOf` in `altitude/static/js/search-results/cells.js`), on stand-ins for the grid's
 * elements. The module loads behind a `window` stand-in, as `constants.js` sets `window.Const`. Run by `make test-js`.
 */
import { test } from "node:test"
import assert from "node:assert/strict"

globalThis.window = globalThis

const { cursorHeirOf, cursorHolderOf, SPACER_CLASS } = await import(
    "../../altitude/static/js/search-results/cells.js"
)

/** An element of the grid with its classes and, for a cursor, its `data-app-search-after` */
function element(name, classes, after = undefined) {
    return {
        name,
        classList: { contains: (className) => classes.includes(className) },
        dataset: after === undefined ? {} : { appSearchAfter: after },
    }
}

const cell = (name, after) => element(name, ["cell"], after)
const header = (name, after) => element(name, ["result-group"], after)
const spacer = (name, after) => element(name, [SPACER_CLASS], after)

function grid(...children) {
    return { children, lastElementChild: children.at(-1) ?? null }
}

const nameOf = (el) => el?.name ?? null

test("The cursor is on the last cell, or on the header it was handed to, and never on a spacer", () => {
    assert.equal(nameOf(cursorHolderOf(grid(header("H1"), cell("A"), cell("B", "after-B")))), "B")
    assert.equal(nameOf(cursorHolderOf(grid(cell("A"), header("H2", "after-X")))), "H2")
    // A folded page's spacer carries the cursor of the page it stands for, not a continuation
    assert.equal(nameOf(cursorHolderOf(grid(spacer("S", "page-1"), cell("A")))), null)
    assert.equal(nameOf(cursorHolderOf(grid(cell("A"), cell("B")))), null)
})

test("A cursor whose cell left goes to the grid's last element: a cell, or the header of a group the next page continues", () => {
    assert.equal(nameOf(cursorHeirOf(grid(header("H1"), cell("A")))), "A")
    // The last group's loaded cells all left while it has more beyond the loaded pages: its header stays and the
    // next page lands under it, not under the group before
    assert.equal(nameOf(cursorHeirOf(grid(header("H1"), cell("A"), header("H2")))), "H2")
})

test("No element takes the cursor when a spacer is last, whose reload brings its own, or when nothing is left", () => {
    assert.equal(nameOf(cursorHeirOf(grid(header("H1"), spacer("S", "page-1")))), null)
    assert.equal(nameOf(cursorHeirOf(grid())), null)
})
