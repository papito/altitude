// A held Enter clicks a button again and again, and nothing in those clicks
// tells them from new presses, so they are stopped at `keydown`
export function dropRepeat(event) {
    if (event.repeat) {
        event.preventDefault()
    }
}
