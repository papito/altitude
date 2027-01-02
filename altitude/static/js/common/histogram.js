const HISTOGRAM_BOX = Object.freeze({ width: 64, height: 16 })

const HISTOGRAM_TALLEST = 255

export const HISTOGRAM_CHANNELS = Object.freeze([
    "luminance",
    "red",
    "green",
    "blue",
])

function rounded(value) {
    return Math.round(value * 100) / 100
}

export function binTop(bin) {
    const { height } = HISTOGRAM_BOX
    return rounded(height - height * Math.sqrt(bin / HISTOGRAM_TALLEST))
}

export function pointsOf(bins) {
    const step = HISTOGRAM_BOX.width / Math.max(1, bins.length - 1)
    return Array.from(
        bins,
        (bin, index) => `${rounded(index * step)},${binTop(bin)}`,
    ).join("L")
}

export function areaPath(bins) {
    const { width, height } = HISTOGRAM_BOX
    return `M0,${height}L${pointsOf(bins)}L${width},${height}Z`
}

export function linePath(bins) {
    return `M${pointsOf(bins)}`
}

export const NO_PATHS = Object.freeze(
    Object.fromEntries(
        HISTOGRAM_CHANNELS.map((channel) => [
            channel,
            Object.freeze({ area: "", line: "" }),
        ]),
    ),
)

export function channelPaths(binsByChannel) {
    return Object.fromEntries(
        HISTOGRAM_CHANNELS.map((channel) => [
            channel,
            {
                area: areaPath(binsByChannel[channel]),
                line: linePath(binsByChannel[channel]),
            },
        ]),
    )
}

export function onSharedScale(bytes, peak, peaks) {
    const tallest = Math.max(peak, ...peaks)
    if (!(peak > 0) || peak >= tallest) {
        return bytes
    }
    const scale = peak / tallest
    return Uint8Array.from(bytes, (bin) => Math.round(bin * scale))
}

export function percentLabel(fraction) {
    return fraction === undefined || fraction === null
        ? ""
        : `${(Number(fraction) * 100).toFixed(1)}%`
}
