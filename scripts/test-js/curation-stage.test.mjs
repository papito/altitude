/**
 * The frames Curation's stage shows when a set is read again (`altitude/static/js/alpine/components/curation-stage.js`):
 * what the view held where it remains, else the opening frames, and always two different ones; and the views that
 * trashing a stage frame and a recycling's Undo read the set again in. Then which frame a step goes to, how the stage's
 * buttons name its frames and where its compare label stands. Run by `make test-js`.
 */
import { test } from "node:test"
import assert from "node:assert/strict"

import {
    comparisonShift,
    keepMarkOf,
    neighbourOf,
    resolveLabelOf,
    stageOf,
    viewAfterUndo,
    viewAfterRecycle,
} from "../../altitude/static/js/alpine/components/curation-stage.js"

/** A set re-read after recycling: the rail opens on C1 pinned beside C2, and `gone` are no longer in it */
function reread(
    view,
    { gone = [], openingPinnedId = "C1", openingFocusedId = "C2" } = {},
) {
    const frames = ["C1", "C2", "B1", "B2"].filter((id) => !gone.includes(id))
    return stageOf({
        view,
        openingPinnedId,
        openingFocusedId,
        isInSet: (frameId) => frames.includes(frameId),
    })
}

test("A new Curation set opens on its initial frames and preserves a view that still applies", () => {
    assert.deepEqual(reread(null), { pinnedId: "C1", focusedId: "C2" })
    assert.deepEqual(reread({ pinnedId: "C2", focusedId: "B1" }), {
        pinnedId: "C2",
        focusedId: "B1",
    })
})

test("A missing focused frame falls back to its initial frame or the other frame if that one is pinned", () => {
    // C2 pinned, focus on a frame recycled elsewhere: the opening focused frame is C2 itself, which would stand on both sides
    assert.deepEqual(
        reread({ pinnedId: "C2", focusedId: "B1" }, { gone: ["B1"] }),
        {
            pinnedId: "C2",
            focusedId: "C1",
        },
    )
    assert.deepEqual(
        reread({ pinnedId: "B2", focusedId: "B1" }, { gone: ["B1"] }),
        {
            pinnedId: "B2",
            focusedId: "C2",
        },
    )
})

test("A missing compared-against frame falls back to its initial frame or the other frame if that one is focused", () => {
    assert.deepEqual(
        reread({ pinnedId: "B1", focusedId: "C1" }, { gone: ["B1"] }),
        {
            pinnedId: "C2",
            focusedId: "C1",
        },
    )
    assert.deepEqual(
        reread({ pinnedId: "B1", focusedId: "B2" }, { gone: ["B1"] }),
        {
            pinnedId: "C1",
            focusedId: "B2",
        },
    )
})

test("An unset frame role uses its opening frame and avoids the frame in the other role", () => {
    assert.deepEqual(reread({ pinnedId: "C2", focusedId: undefined }), {
        pinnedId: "C2",
        focusedId: "C1",
    })
    assert.deepEqual(reread({ pinnedId: undefined, focusedId: undefined }), {
        pinnedId: "C1",
        focusedId: "C2",
    })
})

test("A saved view cannot put the same frame on both sides", () => {
    assert.deepEqual(reread({ pinnedId: "C1", focusedId: "C1" }), {
        pinnedId: "C1",
        focusedId: "C2",
    })
})

test("A step goes to the next frame and over the compared-against one, or nowhere past the ends", () => {
    const frames = ["A", "B", "C", "D"].map((id) => ({ id }))
    for (const [pinnedId, focusedId, previousId, nextId] of [
        ["A", "C", "B", "D"],
        ["B", "C", "A", "D"],
        ["B", "A", null, "C"],
        ["A", "B", null, "C"],
        ["D", "C", "B", null],
    ]) {
        const index = frames.findIndex((frame) => frame.id === focusedId)
        assert.equal(neighbourOf(frames, index, pinnedId, -1), previousId)
        assert.equal(neighbourOf(frames, index, pinnedId, 1), nextId)
    }
    assert.equal(neighbourOf([], -1, null, 1), null)
})

test("Trashing either frame of a pair pins the other one beside the next", () => {
    for (const [trashedId, pinnedId] of [
        ["B1", "B2"],
        ["B2", "B1"],
    ]) {
        const view = viewAfterRecycle(
            { pinnedId: "B1", focusedId: "B2" },
            [trashedId],
            "C2",
        )
        assert.deepEqual(reread(view, { gone: [trashedId] }), {
            pinnedId,
            focusedId: "C2",
        })
    }
})

test("The stage stays in place when the server reports no recycled frames", () => {
    const view = { pinnedId: "B1", focusedId: "B2", pickIds: ["B2"] }
    assert.deepEqual(viewAfterRecycle(view, [], "C2"), view)
})

test("Undoing a recycle restores the removed Picks and stage position while keeping newer Picks", () => {
    // A and B picked, Shift+1 recycles A by mistake: the read after it dropped A from the Picks, and Z brings it back
    const undoneView = {
        pinnedId: "A",
        focusedId: "B",
        pickIds: ["A", "B"],
        zoomPersonId: null,
    }
    const current = {
        pinnedId: "B",
        focusedId: "C",
        pickIds: ["B"],
        zoomPersonId: "anna",
    }
    assert.deepEqual(viewAfterUndo({ current, undoneView, restored: ["A"] }), {
        pinnedId: "A",
        focusedId: "B",
        pickIds: ["B", "A"],
        zoomPersonId: "anna",
    })

    // A Pick the Undo could not restore (a duplicate left in the trash) stays out
    assert.deepEqual(
        viewAfterUndo({ current, undoneView, restored: [] }).pickIds,
        ["B"],
    )
})

test("Resolve names the side of the one frame it keeps, and always counts the frames it trashes", () => {
    const pair = { pinnedId: "C1", focusedId: "C2" }
    const sides = /\b(Left|Right)\b/
    for (const [keepIds, stage, side, counts] of [
        [["C1"], pair, "Left", ["3"]],
        [["C2"], pair, "Right", ["3"]],
        // Picked, then the focus moved on
        [["B1"], pair, null, ["1", "3"]],
        // Naming a side would suggest that only that frame is kept
        [["C1", "B1"], pair, null, ["2", "2"]],
        // With nothing kept, Resolve trashes nothing
        [[], pair, null, ["0", "0"]],
    ]) {
        const label = resolveLabelOf(keepIds, 4, stage)
        assert.equal(label.match(sides)?.[0] ?? null, side)
        assert.deepEqual(label.match(/\d+/g), counts)
    }
})

test("The Keep mark counts the other Picks, and shows no count for a single Pick", () => {
    assert.doesNotMatch(keepMarkOf(1), /\d/)
    assert.match(keepMarkOf(2), /\b1\b/)
    assert.match(keepMarkOf(4), /\b3\b/)
})

test("The compare label centers between the buttons and the photo's far edge, or the pane's where that is too tight", () => {
    // 600 wide, with 400 left beside the buttons: centered there, the label stands 200 from the pane's edge
    const pane = { paneWidth: 600, room: 400, labelWidth: 200 }

    // The photo fills the pane, so both edges are one
    assert.equal(comparisonShift({ ...pane, photoWidth: 600 }), 0)
    // 400 wide: its far edge is 100 inside the pane's, which leaves 300, and their middle is 50 nearer the buttons
    assert.equal(comparisonShift({ ...pane, photoWidth: 400 }), 50)
    // 200 wide: 200 are left, just enough
    assert.equal(comparisonShift({ ...pane, photoWidth: 200 }), 100)
    assert.equal(
        comparisonShift({ ...pane, photoWidth: 200, labelWidth: 201 }),
        0,
    )
    // Wrapped under the buttons, it has the whole row
    assert.equal(comparisonShift({ ...pane, photoWidth: 400, room: 600 }), 0)
})
