/**
 * Whether the focus that a script moves shows its ring (**Keyboard focus**, `docs/ui/themes.md`). A `focus()` with no
 * options draws it after any key, and a second `focus()` of the focused element leaves the ring as it is.
 */
import { isTextEditingTarget } from "./text-editing.js"

// An open from a script carries no event, so the latest press tells whether a pointer or a key started a flow. In
// capture, before a handler can stop the press. A modifier held for a click, which repeats on Windows, is no press
const MODIFIERS = ["Shift", "Control", "Alt", "Meta"]
let lastPressByPointer = false
document.addEventListener(
    "pointerdown",
    () => (lastPressByPointer = true),
    true,
)
document.addEventListener(
    "keydown",
    (event) => {
        if (!event.repeat && !MODIFIERS.includes(event.key)) {
            lastPressByPointer = false
        }
    },
    true,
)

/** Read as a flow starts, such as a dialog opening, and handed to `focusBack` as it ends */
export function isLastPressByPointer() {
    return lastPressByPointer
}

/**
 * With no ring where a pointer started the flow, else as the browser decides. A text field keeps the edge it draws for
 * its focus, which `focusVisible: false` would take away.
 */
export function focusBack(el, byPointer, options = {}) {
    if (byPointer && !isTextEditingTarget(el)) {
        focusWithRing(el, false, options)
    } else {
        el?.focus(options)
    }
}

/**
 * Called before `container` is built again: the function it returns focuses the control of the same ID as the one
 * focused now, with the ring only where that one had it. `addHosts` hold the add controls of a list and show in turn:
 * the focus is kept in them too, and goes to the add control on show where the control of that ID is gone or hidden.
 */
export function keepFocusWithin(container, addHosts = []) {
    const activeEl = document.activeElement
    if (![container, ...addHosts].some((el) => el.contains(activeEl))) {
        return () => {}
    }
    const { id } = activeEl
    const focusVisible = activeEl.matches(":focus-visible")

    return () => {
        const sameEl = document.getElementById(id)
        const addEl = addHosts.find((el) => !el.hidden)?.querySelector("button")

        focusWithRing(sameEl?.checkVisibility() ? sameEl : addEl, focusVisible)
    }
}

function focusWithRing(el, focusVisible, options = {}) {
    if (!el) {
        return
    }
    if (
        el === document.activeElement &&
        el.matches(":focus-visible") !== focusVisible
    ) {
        el.blur()
    }
    el.focus({ ...options, focusVisible })
}

// A swap that replaces the focused element focuses the new one of its ID with a plain `focus()`. `htmx:before:settle`
// follows that at once, before Alpine initializes the new nodes
let focusedBeforeSwap = null
document.addEventListener("htmx:before:swap", () => {
    const el = document.activeElement
    focusedBeforeSwap = el?.id
        ? { el, focusVisible: el.matches(":focus-visible") }
        : null
})
document.addEventListener("htmx:before:settle", () => {
    const el = document.activeElement
    if (focusedBeforeSwap && el?.id === focusedBeforeSwap.el.id) {
        focusWithRing(el, focusedBeforeSwap.focusVisible, {
            preventScroll: true,
        })
    }
})
// Fired once all of a swap's targets have settled. htmx does not find a control that a script builds after the swap, such as
// the trigger of a choice menu
document.addEventListener("htmx:after:swap", () => {
    if (focusedBeforeSwap && document.activeElement === document.body) {
        focusWithRing(
            document.getElementById(focusedBeforeSwap.el.id),
            focusedBeforeSwap.focusVisible,
            { preventScroll: true },
        )
    }
    focusedBeforeSwap = null
})
