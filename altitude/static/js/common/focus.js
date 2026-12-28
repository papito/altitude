import { isTextEditingTarget } from "./text-editing.js"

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

export function isLastPressByPointer() {
    return lastPressByPointer
}

export function focusBack(el, byPointer, options = {}) {
    if (byPointer && !isTextEditingTarget(el)) {
        focusWithRing(el, false, options)
    } else {
        el?.focus(options)
    }
}

export function keepFocusWithin(container, addHosts = []) {
    const activeEl = document.activeElement
    if (![container, ...addHosts].some((el) => el.contains(activeEl))) {
        return () => {}
    }
    const { id } = activeEl
    const focusVisible = activeEl.matches(":focus-visible")

    return (options = {}) => {
        const sameEl = document.getElementById(id)
        const addEl = addHosts.find((el) => !el.hidden)?.querySelector("button")

        focusWithRing(
            sameEl?.checkVisibility() ? sameEl : addEl,
            focusVisible,
            options,
        )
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
        // `focus()` on the focused element leaves its ring as it is
        el.blur()
    }
    el.focus({ ...options, focusVisible })
}

let focusedBeforeSwap = null
document.addEventListener("htmx:before:swap", () => {
    const el = document.activeElement
    focusedBeforeSwap = el?.id
        ? { el, focusVisible: el.matches(":focus-visible") }
        : null
})
// htmx focuses the replacement of the focused element with a plain `focus()`,
// which can show a ring that the replaced element did not have
document.addEventListener("htmx:before:settle", () => {
    const el = document.activeElement
    if (focusedBeforeSwap && el?.id === focusedBeforeSwap.el.id) {
        focusWithRing(el, focusedBeforeSwap.focusVisible, {
            preventScroll: true,
        })
    }
})
// htmx cannot focus a control that a script builds only after the swap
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
