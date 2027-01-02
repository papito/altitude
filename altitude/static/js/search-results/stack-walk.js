export function memberBeside(stack, assetId, forward) {
    const ids = stack?.ids ?? []
    const index = ids.indexOf(assetId)
    if (index < 0 || ids.length < 2) {
        return null
    }

    const offset = forward ? 1 : -1
    return ids[(index + offset + ids.length) % ids.length]
}
