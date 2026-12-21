/**
 * The keys of a keyboard shortcut, as `models/Shortcuts.scala` stores them: the parts joined by a space, the
 * modifiers first and in this order, `mod` (Ctrl or Cmd), `alt`, `shift`, then the key: "m", "mod shift z",
 * "arrowleft", "space", "+". It reads no DOM, so it is tested under Node (`scripts/test-js/shortcut-keys.test.mjs`).
 */

// A press of one of these alone records nothing; the Change shortcut dialog handles Esc, Tab, Enter and Backspace itself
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

/**
 * The keys of a key press, or null for a modifier alone. Ctrl and Cmd are one modifier.
 *
 * - A letter is the letter it types on a Latin layout, accented ones included (Turkish F's "ı" is no R). A
 *   letter of another script (Cyrillic, Greek, Hebrew), and any key at a letter's place with Alt held (a
 *   Mac's Option+P types "π", Option+E is a dead key), is the letter of its place on a QWERTY board
 *   (`event.code`). A place that types ASCII punctuation is that punctuation (Dvorak's ";" at Z).
 * - A digit with Shift is the digit of its place, Shift kept, as the symbol Shift types differs by layout. On
 *   AZERTY, whose digits are on the shifted level, that press types the digit and is the digit alone.
 * - A symbol that Shift types is the symbol, with no Shift: "+" on a US board.
 * - AltGr (reported on Windows as Ctrl+Alt) types a character, so neither modifier is kept.
 * - Every other key is `event.key` lowercased: "enter", "arrowleft", "f5", "-".
 */
export function keysOf(event) {
    const { key, code } = event
    const altGraph = event.getModifierState?.("AltGraph") ?? false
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
        base = letter
    } else if (key === " ") {
        base = "space"
    } else if ([...key].length > 1) {
        base = key.toLowerCase()
    } else if (digit && shift) {
        base = digit
        shift = key !== digit
    } else if (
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

/** The modifiers held, in the keys' order: what the dialog's field shows while no key is pressed with them */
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

/** The keys as people read them, a label to a part. Keep in step with `Shortcuts.labelsOf` on the server. */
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

/** "Ctrl/Cmd+Shift+Z" */
export function keysText(keys) {
    return keys ? labelsOf(keys).join("+") : ""
}

// One character that is neither a letter nor a digit
const SYMBOL = /^[^\p{L}\p{N}\s]$/u

/**
 * The first of `ids` whose live keys (`bindings`, by ID) the press is: by its keys exactly, else by the one
 * symbol it types, whatever Shift or Alt the layout needs for it, but with no Ctrl or Cmd. So `\` works where
 * a layout types it with Shift, Option or AltGr, and "+" where Shift and a digit type it, unless another of
 * `ids` is that digit with Shift. Null for none.
 */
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
    return (
        ids.find((id) =>
            bindings[id]?.some(
                (live) => SYMBOL.test(live) && live === event.key,
            ),
        ) ?? null
    )
}
