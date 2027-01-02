export function resolveLabelOf(pickIds, frameCount, { pinnedId, focusedId }) {
    const [pick] = pickIds
    let keep = pickIds.length
    if (keep === 1) {
        if (pick === pinnedId) {
            keep = "Left"
        } else if (pick === focusedId) {
            keep = "Right"
        }
    }

    const trash = pickIds.length ? frameCount - pickIds.length : 0
    return `Keep ${keep}, trash ${trash}`
}

export function keepMarkOf(pickCount) {
    return pickCount > 1 ? `Keep and ${pickCount - 1} more` : "Keep"
}

export function neighbourOf(frames, index, pinnedId, step) {
    if (index < 0) {
        return null
    }
    const next = index + step
    const candidate = frames[next]?.id
    return (
        (candidate === pinnedId ? frames[next + step]?.id : candidate) ?? null
    )
}

export function stageOf({ view, openingPinnedId, openingFocusedId, isInSet }) {
    const pinned = isInSet(view?.pinnedId) ? view.pinnedId : null
    const focused = isInSet(view?.focusedId) ? view.focusedId : null
    const pinnedId =
        pinned ??
        (focused === openingPinnedId ? openingFocusedId : openingPinnedId)
    const openingOther =
        pinnedId === openingFocusedId ? openingPinnedId : openingFocusedId
    return {
        pinnedId,
        focusedId: focused && focused !== pinnedId ? focused : openingOther,
    }
}

export function viewAfterRecycle(view, recycled, nextId) {
    if (recycled.includes(view.pinnedId)) {
        return { ...view, pinnedId: view.focusedId, focusedId: nextId }
    }
    if (recycled.includes(view.focusedId)) {
        return { ...view, focusedId: nextId }
    }
    return view
}

export function viewAfterUndo({ current, undoneView, restored }) {
    const restoredPicks = undoneView.pickIds.filter((id) =>
        restored.includes(id),
    )
    return {
        ...current,
        pinnedId: undoneView.pinnedId,
        focusedId: undoneView.focusedId,
        pickIds: [...new Set([...current.pickIds, ...restoredPicks])],
    }
}

export function comparisonShift({ paneWidth, photoWidth, room, labelWidth }) {
    const inset = (paneWidth - photoWidth) / 2
    return room < paneWidth && room - inset >= labelWidth ? inset / 2 : 0
}
