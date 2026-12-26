export function nameKey(text) {
    // Only upper-casing turns "ß" into "SS", so "Weiß" matches "WEISS".
    return text
        .trim()
        .normalize("NFKC")
        .toLowerCase()
        .toUpperCase()
        .toLowerCase()
        .normalize("NFKC")
}

export function partialMatchKey(text) {
    // Lower-casing writes a word's last sigma as ς, so a query that stops
    // mid-word on a sigma would not match the σ inside the full name.
    return nameKey(text).replaceAll("ς", "σ")
}

export function passesFilter(text, filter) {
    return partialMatchKey(text).includes(partialMatchKey(filter))
}
