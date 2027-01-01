export function memberBeside({ stack, assetId, forward }) {
    if (!stack) {
        return null
    }
    const at = stack.ids.indexOf(assetId)
    return stack.ids.at((at + (forward ? 1 : -1)) % stack.ids.length)
}
