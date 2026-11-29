/**
 * How Curation reads the keyboard and the pointer, apart from the component so it is tested under Node
 * (`scripts/test-js/curation-input.test.mjs`): it reads no DOM.
 */

/**
 * The name Curation's key map knows a key press by, or null for one it never acts on.
 *
 * - A letter is the letter it types on a Latin layout, accented ones included (Turkish F's "ı" is no
 *   R). A letter of another script (Cyrillic, Greek, Hebrew) is the letter of its place on a QWERTY
 *   board (`event.code`), so A, R, H, N, P, Z and L work there too. A place that types ASCII punctuation
 *   is that punctuation and never a letter (Greek's and Hebrew's Q, Dvorak's ";" at Z), so Q is dead on
 *   Greek and Hebrew.
 * - "+" is the Loupe's, whatever types it: Shift and the 1 key on Swiss boards, so there only the
 *   buttons recycle the left frame, as on AZERTY.
 * - Shift+1 and Shift+2 are "shift+1" and "shift+2", told by `event.code`, since the symbol Shift types
 *   differs by layout. On AZERTY, whose digits are on the shifted level, that press types the digit and
 *   stays the digit, the Pick's key.
 * - Any other key with Shift held is null, so Shift+Enter does not resolve beside the Shift+1 chord.
 * - Every other key is `event.key` lowercased: "enter", " ", "arrowleft", "home", "-", "=".
 */
export function curationKeyOf({ key, code, shiftKey }) {
    if (key === "+") {
        return key
    }
    const digit = /^Digit([12])$/.exec(code)?.[1]
    if (shiftKey) {
        if (digit) {
            return key === digit ? digit : `shift+${digit}`
        }
        return null
    }

    const latinPlace = /^Key([A-Z])$/.exec(code)?.[1]
    if (latinPlace && /^\p{L}$/u.test(key) && !/\p{Script=Latin}/u.test(key)) {
        return latinPlace.toLowerCase()
    }
    return key.toLowerCase()
}

/**
 * Whether a click is the second (or a later) one of a double click. Every action replaces what is under
 * the pointer, so that click would land on the control that took the first one's place: the next Bundle's
 * Recycle, the next Sequence's Keep all, the frame that moved in.
 */
export function isRepeatedClick({ detail }) {
    return detail > 1
}
