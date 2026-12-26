const FONT_PROBE_TEXT = "mmmmmmmmmmlliWWW0123456789"
// A font that is the browser's default for one of these measures the same as
// it, so a single fallback would report that font as missing
const FONT_PROBE_FALLBACKS = ["monospace", "sans-serif", "serif"]

export function isFontAvailable(family) {
    const context = document.createElement("canvas").getContext("2d")
    const widthIn = (fontFamily) => {
        context.font = `72px ${fontFamily}`
        return context.measureText(FONT_PROBE_TEXT).width
    }
    return FONT_PROBE_FALLBACKS.some(
        (fallback) => widthIn(`${family}, ${fallback}`) !== widthIn(fallback),
    )
}

export function asFontFamily(value) {
    // A canvas ignores a font it cannot parse and keeps the one before it
    return CSS.supports("font-family", value) ? value : JSON.stringify(value)
}
