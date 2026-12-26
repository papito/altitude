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

export function lastMember(stack) {
    return stack.ids.at(-1)
}
