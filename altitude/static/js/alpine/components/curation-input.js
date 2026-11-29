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
 * Tells which clicks to drop: the later clicks of a double click (or a triple) whose first click was on a
 * write (Recycle, Resolve, Keep all, Undo). A write replaces what is under the pointer, so a later click
 * would land on whatever took its place: the next Bundle's Recycle, the next set's Keep all, the frame that
 * moved in, Exit in the end state. It is dropped when it lands on a button, whichever. A quick run of
 * clicks that began elsewhere (Next, Previous, a Keep toggle, Details, Pin, the Sequences toggle) is let
 * through, each click counting. Answers `drops({ detail, onWrite, onButton })`: `detail` the click's count
 * in its run (0 for a key press on a button, which starts no run), `onWrite` whether it is on a write's
 * control, `onButton` whether on any button.
 */
export function createRepeatedClickGuard() {
    // Whether the run of clicks under way began on a write
    let isRunOnWrite = false

    return function drops({ detail, onWrite, onButton }) {
        if (detail <= 1) {
            isRunOnWrite = detail === 1 && onWrite
            return false
        }
        return isRunOnWrite && onButton
    }
}
