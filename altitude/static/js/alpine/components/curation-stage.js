function sideOf(frameId, { pinnedId, focusedId }) {
    if (frameId === focusedId) {
        return "Right"
    }
    return frameId === pinnedId ? "Left" : null
}

export function resolveLabelOf(keepIds, frameCount, stage) {
    const side = keepIds.length === 1 ? sideOf(keepIds[0], stage) : null
    const trashCount = keepIds.length === 0 ? 0 : frameCount - keepIds.length
    return `Keep ${side ?? keepIds.length}, trash ${trashCount}`
}

export function keepMarkOf(pickCount) {
    return pickCount > 1 ? `Keep and ${pickCount - 1} more` : "Keep"
}

export function neighbourOf(frameIds, { pinnedId, focusedId }, step) {
    const from = frameIds.indexOf(focusedId)
    if (from < 0) {
        return null
    }
    const next = from + step
    return frameIds[frameIds[next] === pinnedId ? next + step : next] ?? null
}

export function stageOf({ view, openingPinnedId, openingFocusedId, isInSet }) {
    const pinnedRemains = isInSet(view?.pinnedId)
    const focusedRemains = isInSet(view?.focusedId)

    let pinnedId = pinnedRemains ? view.pinnedId : openingPinnedId
    let focusedId = focusedRemains ? view.focusedId : openingFocusedId

    if (pinnedId === focusedId) {
        if (pinnedRemains) {
            focusedId = openingPinnedId
        } else {
            pinnedId = openingFocusedId
        }
    }

    return { pinnedId, focusedId }
}

export function viewWithout(view, frameId, nextId) {
    const { pinnedId, focusedId } = view
    if (frameId !== pinnedId && frameId !== focusedId) {
        return view
    }

    const stayingId = frameId === pinnedId ? focusedId : pinnedId
    return { ...view, pinnedId: stayingId, focusedId: nextId }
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

export function photoWidthOf({ paneWidth, paneHeight, photoRatio }) {
    return Math.min(paneWidth, paneHeight * photoRatio)
}

export function comparisonShift({
    paneWidth,
    paneHeight,
    photoRatio,
    room,
    labelWidth,
}) {
    const photoInset =
        (paneWidth - photoWidthOf({ paneWidth, paneHeight, photoRatio })) / 2
    const isBesideButtons = room < paneWidth
    return isBesideButtons && room - photoInset >= labelWidth
        ? photoInset / 2
        : 0
}
