/**
 * Where a step of Asset detail goes in a Stack (`altitude/static/js/search-results/stack-walk.js`), walked over a grid of
 * cells as the navigator walks it: each cell is an asset, and some stand for a Stack. Run by `make test-js`.
 */
import { test } from "node:test"
import assert from "node:assert/strict"
import {
    lastMember,
    memberBeside,
    positionIn,
} from "../../altitude/static/js/search-results/stack-walk.js"

/** The Stacks of the Library: of three around B, and of two around D, whose hidden asset d2 also has a cell of its own */
const STACKS = [
    { primaryId: "B", ids: ["B", "b2", "b3"] },
    { primaryId: "D", ids: ["D", "d2"] },
]
const stackOf = (assetId) =>
    STACKS.find(({ ids }) => ids.includes(assetId)) ?? null

/**
 * Steps through `cells` from the first or, back, from the last, and answers the assets shown. `showsMembers` is asked at
 * each step, as the toggle can change under way.
 */
function walk({ cells, forward, showsMembers }) {
    const isStackCell = (cell) => stackOf(cell)?.primaryId === cell
    let at = forward ? 0 : cells.length - 1
    let shown = cells[at]
    const seen = [shown]

    for (;;) {
        const shows = showsMembers(shown)
        const beside = memberBeside({
            stack: stackOf(shown),
            assetId: shown,
            isStackCell: isStackCell(cells[at]),
            showsMembers: shows,
            forward,
        })
        if (beside) {
            shown = beside
        } else {
            at += forward ? 1 : -1
            if (!cells[at]) {
                return seen
            }
            const entersAtEnd = !forward && shows && isStackCell(cells[at])
            shown = entersAtEnd ? lastMember(stackOf(cells[at])) : cells[at]
        }
        seen.push(shown)
    }
}

const cells = ["A", "B", "C", "D"]

test("With members shown a step goes through each Stack, in its order and back in the reverse", () => {
    const shown = { cells, showsMembers: () => true }
    const forward = ["A", "B", "b2", "b3", "C", "D", "d2"]

    assert.deepEqual(walk({ ...shown, forward: true }), forward)
    assert.deepEqual(walk({ ...shown, forward: false }), [
        "D",
        ...["C", "b3", "b2", "B", "A"],
    ])
})

test("With members hidden a step goes from cell to cell", () => {
    const hidden = { cells, showsMembers: () => false }

    assert.deepEqual(walk({ ...hidden, forward: true }), cells)
    assert.deepEqual(
        walk({ ...hidden, forward: false }),
        cells.slice().reverse(),
    )
})

test("With the members hidden while one is on show, the next step leaves its Stack", () => {
    const showsMembers = (shown) => shown !== "b2"

    assert.deepEqual(walk({ cells, forward: true, showsMembers }), [
        ...["A", "B", "b2"],
        ...["C", "D", "d2"],
    ])
})

test("A hidden asset with a cell of its own is one step, whatever is shown", () => {
    const found = { cells: ["A", "d2", "C"], showsMembers: () => true }

    assert.deepEqual(walk({ ...found, forward: true }), ["A", "d2", "C"])
    assert.deepEqual(walk({ ...found, forward: false }), ["C", "d2", "A"])
})

test("The position counts the primary first, and an asset in no Stack has none", () => {
    const [stack] = STACKS

    assert.equal(positionIn(stack, "B"), "1 of 3")
    assert.equal(positionIn(stack, "b3"), "3 of 3")
    assert.equal(positionIn(null, "A"), null)
})
