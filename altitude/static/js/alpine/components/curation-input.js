/**
 * How Curation reads the pointer, apart from the component so it is tested under Node
 * (`scripts/test-js/curation-input.test.mjs`): it reads no DOM. Its keys are the account's shortcuts
 * (`common/shortcuts.js`), read as every page reads them (`common/shortcut-keys.js`).
 */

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
