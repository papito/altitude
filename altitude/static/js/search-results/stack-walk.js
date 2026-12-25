/**
 * Where a step of Asset detail goes in a Stack, which the server names as `{ primaryId, ids }`, the primary's ID first. The
 * cell of a primary stands for its Stack, so with the members shown it opens into them. It reads no DOM, so
 * `scripts/test-js/` runs it under Node.
 */

/**
 * The asset that a step from `assetId`, one of the Stack or of none (`stack` null), goes to before it leaves the cell, or null
 * where it leaves. `isStackCell` says whether the cell stands for a Stack: that of a hidden asset which a search found by
 * itself is one step.
 */
export function memberBeside({
    stack,
    assetId,
    isStackCell,
    showsMembers,
    forward,
}) {
    if (!stack || !isStackCell || !showsMembers) {
        return null
    }
    const at = stack.ids.indexOf(assetId)
    return stack.ids[at + (forward ? 1 : -1)] ?? null
}

/** Where a step back enters the Stack */
export function lastMember(stack) {
    return stack.ids.at(-1)
}

/** "2 of 5", or null for an asset in no Stack */
export function positionIn(stack, assetId) {
    return stack
        ? `${stack.ids.indexOf(assetId) + 1} of ${stack.ids.length}`
        : null
}
