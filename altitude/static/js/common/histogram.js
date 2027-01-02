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

function lanePaths(bins) {
    if (bins.length === 0) {
        return { line: "", area: "" }
    }
    const { width, height } = HISTOGRAM_BOX
    const step = width / Math.max(1, bins.length - 1)
    const points = Array.from(bins, (bin, index) => {
        const rise = height * Math.sqrt(bin / HISTOGRAM_TALLEST)
        return `${rounded(index * step)},${rounded(height - rise)}`
    })
    const line = `M${points.join("L")}`
    return { line, area: `${line}L${width},${height}H0Z` }
}

export function channelPaths(binsByChannel) {
    return Object.fromEntries(
        HISTOGRAM_CHANNELS.map((channel) => [
            channel,
            lanePaths(binsByChannel[channel]),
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
