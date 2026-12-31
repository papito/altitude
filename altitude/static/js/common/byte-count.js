const UNITS = ["B", "KB", "MB", "GB", "TB"]

export function bytesOf(sent, total) {
    const unit = Math.min(
        UNITS.length - 1,
        Math.floor(Math.log(Math.max(total, 1)) / Math.log(1024)),
    )
    const inUnit = (bytes) =>
        (bytes / 1024 ** unit).toLocaleString(undefined, {
            maximumFractionDigits: unit < 2 ? 0 : 1,
        })

    return `${inUnit(sent)} of ${inUnit(total)} ${UNITS[unit]}`
}
