/**
 * The frames Curation's stage shows when a set is read again (`altitude/static/js/alpine/components/curation-stage.js`):
 * what the view held where it remains, else the opening frames, never one frame left alone by a fallback; and the views
 * that trashing a stage frame and a recycling's Undo read the set again in. Then how the stage's buttons name its
 * frames and where its compare label stands. Run by `make test-js`.
 */
import { test } from "node:test"
import assert from "node:assert/strict"

import {
    comparisonShift,
    keepMarkOf,
    resolveLabelOf,
    stageOf,
    viewAfterUndo,
    viewWithout,
} from "../../altitude/static/js/alpine/components/curation-stage.js"

/** A set re-read after recycling: the rail opens on C1 pinned beside C2, and `gone` are no longer in it */
function reread(view, { gone = [], openingPinnedId = "C1", openingFocusedId = "C2" } = {}) {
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
    // C2 pinned, focus on a frame recycled elsewhere: the opening focused frame is C2 itself, so the stage would
    // show C2 alone and Enter would keep it
    assert.deepEqual(reread({ pinnedId: "C2", focusedId: "B1" }, { gone: ["B1"] }), {
        pinnedId: "C2",
        focusedId: "C1",
    })
    assert.deepEqual(reread({ pinnedId: "B2", focusedId: "B1" }, { gone: ["B1"] }), {
        pinnedId: "B2",
        focusedId: "C2",
    })
})

test("A missing compared-against frame falls back to its initial frame or the other frame if that one is focused", () => {
    assert.deepEqual(reread({ pinnedId: "B1", focusedId: "C1" }, { gone: ["B1"] }), {
        pinnedId: "C2",
        focusedId: "C1",
    })
    assert.deepEqual(reread({ pinnedId: "B1", focusedId: "B2" }, { gone: ["B1"] }), {
        pinnedId: "C1",
        focusedId: "B2",
    })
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

test("Intentionally focusing the compared-against frame or opening a one-frame set shows a single frame", () => {
    assert.deepEqual(reread({ pinnedId: "C2", focusedId: "C2" }), {
        pinnedId: "C2",
        focusedId: "C2",
    })
    assert.deepEqual(reread({ pinnedId: null, focusedId: "B1" }, { gone: ["B1"] }), {
        pinnedId: null,
        focusedId: "C2",
    })
    assert.deepEqual(
        reread(
            { pinnedId: "C2", focusedId: "B1" },
            { gone: ["B1"], openingPinnedId: null, openingFocusedId: "C2" },
        ),
        { pinnedId: "C2", focusedId: "C2" },
    )
})

test("Trashing a frame shown alone focuses the next frame beside a different one", () => {
    // Enter keeps a frame left alone, and the user chose only the one that is gone
    for (const [nextId, pinnedId] of [
        ["B2", "C1"],
        ["C1", "C2"],
        ["C2", "C1"],
    ]) {
        const view = viewWithout({ pinnedId: "B1", focusedId: "B1" }, "B1", nextId)
        assert.deepEqual(reread(view, { gone: ["B1"] }), { pinnedId, focusedId: nextId })
    }
})

test("Trashing either frame of a pair pins the other one beside the next", () => {
    for (const [trashedId, pinnedId] of [
        ["B1", "B2"],
        ["B2", "B1"],
    ]) {
        const view = viewWithout({ pinnedId: "B1", focusedId: "B2" }, trashedId, "C2")
        assert.deepEqual(reread(view, { gone: [trashedId] }), { pinnedId, focusedId: "C2" })
    }
})

test("Undoing a recycle restores the removed Picks and stage position while keeping newer Picks", () => {
    // A and B picked, Shift+1 recycles A by mistake: the read after it dropped A from the Picks, and Z brings it back
    const undoneView = { pinnedId: "A", focusedId: "B", pickIds: ["A", "B"], zoomPersonId: null }
    const current = { pinnedId: "B", focusedId: "C", pickIds: ["B"], zoomPersonId: "anna" }
    assert.deepEqual(
        viewAfterUndo({ current, undoneView, stage: { pinnedId: "A", focusedId: "B" }, restored: ["A"] }),
        { pinnedId: "A", focusedId: "B", pickIds: ["B", "A"], zoomPersonId: "anna" },
    )

    // A Pick the Undo could not restore (a duplicate left in the trash) stays out
    assert.deepEqual(
        viewAfterUndo({ current, undoneView, stage: { pinnedId: "A", focusedId: "B" }, restored: [] }).pickIds,
        ["B"],
    )
})

test("Resolve names the side of the one frame it keeps, and always counts the frames it trashes", () => {
    const pair = { leftId: "C1", rightId: "C2" }
    const sides = /\b(Left|Right)\b/
    for (const [keepIds, stage, side, counts] of [
        [["C1"], pair, "Left", ["3"]],
        [["C2"], pair, "Right", ["3"]],
        // Picked, then the focus moved on
        [["B1"], pair, null, ["1", "3"]],
        // Naming a side would suggest that only that frame is kept
        [["C1", "B1"], pair, null, ["2", "2"]],
        // Alone on the stage, it has no other side
        [["C1"], { leftId: "C1", rightId: null }, null, ["3"]],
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
    const pane = { paneWidth: 600, paneHeight: 400, room: 400, labelWidth: 200 }

    // The photo fills the pane, so both edges are one
    assert.equal(comparisonShift({ ...pane, photoRatio: 1.5 }), 0)
    assert.equal(comparisonShift({ ...pane, photoRatio: 3 }), 0)
    // 400 wide: its far edge is 100 inside the pane's, which leaves 300, and their middle is 50 nearer the buttons
    assert.equal(comparisonShift({ ...pane, photoRatio: 1 }), 50)
    // 200 wide: 200 are left, just enough
    assert.equal(comparisonShift({ ...pane, photoRatio: 0.5 }), 100)
    assert.equal(comparisonShift({ ...pane, photoRatio: 0.5, labelWidth: 201 }), 0)
    // Wrapped under the buttons, it has the whole row
    assert.equal(comparisonShift({ ...pane, photoRatio: 1, room: 600 }), 0)
})
