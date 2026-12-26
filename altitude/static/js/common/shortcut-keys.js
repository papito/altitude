const MODIFIER_KEYS = new Set([
    "Shift",
    "Control",
    "Meta",
    "Alt",
    "AltGraph",
    "CapsLock",
    "OS",
    "Fn",
    "Process",
    "Unidentified",
])

export function keysOf(event) {
    const { key, code } = event
    const altGraph = event.getModifierState?.("AltGraph") ?? false
    // Windows reports AltGr as Ctrl+Alt.
    const mod = (event.ctrlKey || event.metaKey) && !altGraph
    const alt = event.altKey && !altGraph
    let shift = event.shiftKey

    if (MODIFIER_KEYS.has(key)) {
        return null
    }
    const digit = /^Digit(\d)$/.exec(code)?.[1]
    const letter = /^Key([A-Z])$/.exec(code)?.[1]?.toLowerCase()
    const isLetter = /^\p{L}$/u.test(key)

    let base
    if (key === "Dead") {
        if (!letter || !alt) {
            return null
        }
        // On a Mac, Option with some letters (E, N) is a dead key.
        base = letter
    } else if (key === " ") {
        base = "space"
    } else if ([...key].length > 1) {
        base = key.toLowerCase()
    } else if (digit && shift) {
        base = digit
        // AZERTY types its digits with Shift.
        shift = key !== digit
    } else if (
        // Option on a Mac types a symbol ("π" for P) in place of the letter.
        letter &&
        (alt || (isLetter && !/\p{Script=Latin}/u.test(key)))
    ) {
        base = letter
    } else {
        base = key.toLowerCase()
        shift &&= isLetter
    }
    return [mod && "mod", alt && "alt", shift && "shift", base]
        .filter(Boolean)
        .join(" ")
}

export function heldModifiersOf(event) {
    return [
        (event.ctrlKey || event.metaKey) && "mod",
        event.altKey && "alt",
        event.shiftKey && "shift",
    ].filter(Boolean)
}

const MODIFIER_LABELS = { mod: "Ctrl/Cmd", alt: "Alt", shift: "Shift" }
const KEY_LABELS = {
    arrowleft: "←",
    arrowright: "→",
    arrowup: "↑",
    arrowdown: "↓",
    space: "Space",
    pageup: "Page Up",
    pagedown: "Page Down",
}

export function labelsOf(keys) {
    return keys
        .split(" ")
        .map(
            (part) =>
                MODIFIER_LABELS[part] ??
                KEY_LABELS[part] ??
                part.charAt(0).toUpperCase() + part.slice(1),
        )
}

export function keysText(keys) {
    return keys ? labelsOf(keys).join("+") : ""
}

const SYMBOL = /^[^\p{L}\p{N}\s]$/u

export function shortcutOf(event, ids, bindings) {
    const keys = keysOf(event)
    if (keys === null) {
        return null
    }
    const exact = ids.find((id) => bindings[id]?.includes(keys))
    if (exact) {
        return exact
    }
    const altGraph = event.getModifierState?.("AltGraph") ?? false
    if ((event.ctrlKey || event.metaKey) && !altGraph) {
        return null
    }
    // Some layouts type a symbol such as "\" only with Shift, Option or AltGr,
    // so the exact keys above never match it.
    return (
        ids.find((id) =>
            bindings[id]?.some(
                (live) => SYMBOL.test(live) && live === event.key,
            ),
        ) ?? null
    )
}
