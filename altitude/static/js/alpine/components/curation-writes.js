export function isOutcomeUnknown(error) {
    const status = error?.response?.status
    return status === undefined || status === 502 || status === 504
}

export function hasChanged({ recycled, sequenceOf }) {
    return recycled.length > 0 || Object.keys(sequenceOf).length > 0
}
