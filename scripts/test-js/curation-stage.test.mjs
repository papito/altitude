/**
 * The frames Curation's stage shows when a set is read again (`altitude/static/js/alpine/components/curation-stage.js`):
 * what the view held where it remains, else the opening frames, never one frame left alone by a fallback; and the view
 * a recycling's Undo reads the set again in. Run by `make test-js`.
 */
import { test } from "node:test"
import assert from "node:assert/strict"

import { stageOf, viewAfterUndo } from "../../altitude/static/js/alpine/components/curation-stage.js"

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

test("A new set opens on its opening frames, and a view that remains is kept", () => {
    assert.deepEqual(reread(null), { pinnedId: "C1", focusedId: "C2" })
    assert.deepEqual(reread({ pinnedId: "C2", focusedId: "B1" }), {
        pinnedId: "C2",
        focusedId: "B1",
    })
})

test("A focused frame gone falls back to its opening frame, or to the other one when that is the pinned frame", () => {
    // C2 pinned, focus on a bundled frame that its Bundle's recycling takes: the opening focused frame is C2
    // itself, so the stage would show C2 alone and Enter would keep it
    assert.deepEqual(reread({ pinnedId: "C2", focusedId: "B1" }, { gone: ["B1"] }), {
        pinnedId: "C2",
        focusedId: "C1",
    })
    assert.deepEqual(reread({ pinnedId: "B2", focusedId: "B1" }, { gone: ["B1"] }), {
        pinnedId: "B2",
        focusedId: "C2",
    })
})

test("A pinned frame gone falls back to its opening frame, or to the other one when that is the focused frame", () => {
    assert.deepEqual(reread({ pinnedId: "B1", focusedId: "C1" }, { gone: ["B1"] }), {
        pinnedId: "C2",
        focusedId: "C1",
    })
    assert.deepEqual(reread({ pinnedId: "B1", focusedId: "B2" }, { gone: ["B1"] }), {
        pinnedId: "C1",
        focusedId: "B2",
    })
})

test("A role left undefined opens as a new set does, and never on the frame the other role holds", () => {
    assert.deepEqual(reread({ pinnedId: "C2", focusedId: undefined }), {
        pinnedId: "C2",
        focusedId: "C1",
    })
    assert.deepEqual(reread({ pinnedId: undefined, focusedId: undefined }), {
        pinnedId: "C1",
        focusedId: "C2",
    })
})

test("A pinned frame focused on purpose stays one frame on the stage, and a one-frame opening has no other frame", () => {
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

test("A recycling's Undo gives back the Picks it took, beside the Picks made since, and the stage frame its place", () => {
    // A and B picked, Shift+1 recycles A by mistake: the read after it dropped A from the Picks, and Z brings it back
    const undoneView = { pinnedId: "A", focusedId: "B", pickIds: ["A", "B"], zoomPersonId: null }
    const current = { pinnedId: "B", focusedId: "C", pickIds: ["B"], zoomPersonId: "anna" }
    assert.deepEqual(
        viewAfterUndo({ current, undoneView, stage: { pinnedId: "A", focusedId: "B" }, restored: ["A"] }),
        { pinnedId: "A", focusedId: "B", pickIds: ["B", "A"], zoomPersonId: "anna" },
    )

    // A Bundle's recycling moved no stage frame; a Pick the Undo could not restore (a duplicate left in the trash) stays out
    assert.deepEqual(viewAfterUndo({ current, undoneView, stage: null, restored: [] }), current)
})
