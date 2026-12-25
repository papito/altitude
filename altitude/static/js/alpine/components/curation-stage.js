/**
 * The frames Curation's stage shows when a set's fragment is read, and how its buttons name them, apart from
 * the component so it is tested under Node (`scripts/test-js/curation-stage.test.mjs`): it reads no DOM.
 */

/** The frame's place on the stage, as a button names it, or null for a frame not on it */
function placeOf(frameId, { leftId, rightId }) {
    if (frameId === rightId) {
        return "Right"
    }
    if (frameId !== leftId) {
        return null
    }
    return rightId === null ? "this" : "Left"
}

/** What Resolve does. A Pick that is not on the stage has no side to name, so it is counted, as several are */
export function resolveLabelOf(keepIds, frameCount, stage) {
    const place = keepIds.length === 1 ? placeOf(keepIds[0], stage) : null
    return place
        ? `Only keep ${place} and trash others`
        : `Keep ${keepIds.length}, trash ${frameCount - keepIds.length}`
}

export function stackLabelOf(primaryId, stage) {
    return `Stack under ${placeOf(primaryId, stage)}`
}

/** The mark over a Pick, counting the set's other Picks */
export function keepMarkOf(pickCount) {
    return pickCount > 1 ? `Keep and ${pickCount - 1} more` : "Keep"
}

/**
 * The pinned and focused frames of a set read again: `view`'s, where they remain in the set (`isInSet`),
 * else the fragment's opening frames. An undefined role, as `viewWithout` leaves one, opens as a new set
 * does; a null pinned frame is kept as none.
 *
 * A role that falls back never lands on the frame the other role holds, or one frame would be alone on the
 * stage, and with no Pick Enter keeps that frame and recycles every other on a guess. It takes the other
 * opening frame instead. A view that focused its pinned frame on purpose is kept as it is.
 */
export function stageOf({ view, openingPinnedId, openingFocusedId, isInSet }) {
    const remains = (frameId) =>
        frameId !== undefined && (frameId === null || isInSet(frameId))
    const pinnedRemains = remains(view?.pinnedId)
    const focusedRemains = remains(view?.focusedId)

    let pinnedId = pinnedRemains ? view.pinnedId : openingPinnedId
    let focusedId = focusedRemains ? view.focusedId : openingFocusedId

    if (pinnedId !== null && pinnedId === focusedId) {
        // The opening frames are two, so the other one is never the frame the kept role holds; a set
        // opening on one frame has no other
        if (!pinnedRemains) {
            pinnedId = openingFocusedId
        } else if (!focusedRemains && openingPinnedId !== null) {
            focusedId = openingPinnedId
        }
    }

    return { pinnedId, focusedId }
}

/**
 * The view a set on show is read again in after a recycling's Undo: `current` as it stands, with a stage
 * frame back where the recycling took it from (`stage`, none for a Bundle's) and the Picks of the view the
 * recycling left (`undoneView`) that the Undo `restored` Picks again. The read after the recycling dropped
 * them from the view, so without them Enter would recycle a frame the user had picked.
 */
export function viewAfterUndo({ current, undoneView, stage, restored }) {
    const restoredPicks = undoneView.pickIds.filter((id) =>
        restored.includes(id),
    )
    return {
        ...current,
        ...stage,
        pickIds: [...new Set([...current.pickIds, ...restoredPicks])],
    }
}
