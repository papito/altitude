/**
 * Use on keydown when a press can move another control under the key. A keyboard click has no click
 * count to distinguish a held repeat from a fresh press.
 */
export function dropRepeat(event) {
    if (event.repeat) {
        event.preventDefault()
    }
}
