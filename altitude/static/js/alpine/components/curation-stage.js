function placeOf(frameId, { leftId, rightId }) {
    if (frameId === rightId) {
        return "Right"
    }
    if (frameId !== leftId) {
        return null
    }
    return rightId === null ? "this" : "Left"
}

export function resolveLabelOf(keepIds, frameCount, stage) {
    const place = keepIds.length === 1 ? placeOf(keepIds[0], stage) : null
    const trashCount = keepIds.length === 0 ? 0 : frameCount - keepIds.length
    return `Keep ${place ?? keepIds.length}, trash ${trashCount}`
}

export function keepMarkOf(pickCount) {
    return pickCount > 1 ? `Keep and ${pickCount - 1} more` : "Keep"
}

export function stageOf({ view, openingPinnedId, openingFocusedId, isInSet }) {
    const remains = (frameId) =>
        frameId !== undefined && (frameId === null || isInSet(frameId))
    const pinnedRemains = remains(view?.pinnedId)
    const focusedRemains = remains(view?.focusedId)

    let pinnedId = pinnedRemains ? view.pinnedId : openingPinnedId
    let focusedId = focusedRemains ? view.focusedId : openingFocusedId

    if (pinnedId !== null && pinnedId === focusedId) {
        if (!pinnedRemains) {
            pinnedId = openingFocusedId
        } else if (!focusedRemains && openingPinnedId !== null) {
            focusedId = openingPinnedId
        }
    }

    return { pinnedId, focusedId }
}

export function viewWithout(view, frameId, nextId) {
    const { pinnedId, focusedId } = view
    if (frameId !== pinnedId && frameId !== focusedId) {
        return view
    }

    const stayingId = [pinnedId, focusedId].find(
        (id) => id !== null && id !== frameId,
    )
    return { ...view, pinnedId: stayingId, focusedId: nextId ?? undefined }
}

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

export function comparisonShift({
    paneWidth,
    paneHeight,
    photoRatio,
    room,
    labelWidth,
}) {
    const photoInset = Math.max(0, (paneWidth - paneHeight * photoRatio) / 2)
    const isBesideButtons = room < paneWidth
    return isBesideButtons && room - photoInset >= labelWidth
        ? photoInset / 2
        : 0
}
