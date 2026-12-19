/**
 * Cancels the repeat of a held key, so that a key held down presses a control once: for `keydown`, on a control
 * whose press puts something else under the key, or on what holds one. A key's click counts no clicks, so the
 * click of a repeat cannot be told from a press's own.
 */
export function dropRepeat(event) {
    if (event.repeat) {
        event.preventDefault()
    }
}
