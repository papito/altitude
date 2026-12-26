export function readStoredObject(key) {
    let saved = null
    try {
        saved = JSON.parse(localStorage.getItem(key) ?? "null")
    } catch {
        saved = null
    }
    return typeof saved === "object" && saved !== null && !Array.isArray(saved)
        ? saved
        : {}
}

export function writeStoredFields(key, patch) {
    try {
        localStorage.setItem(
            key,
            JSON.stringify({ ...readStoredObject(key), ...patch }),
        )
    } catch {
        // Storage can be full or blocked; the page works without it.
    }
}
