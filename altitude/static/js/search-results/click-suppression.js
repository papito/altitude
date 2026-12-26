const SUPPRESSION_WINDOW_MS = 300

let suppressPending = false
let suppressTimer = null

document.addEventListener(
    "click",
    (event) => {
        if (!suppressPending) {
            return
        }

        event.stopImmediatePropagation()
        event.preventDefault()
        clearSuppression()
    },
    true,
)

export function suppressNextClick() {
    clearSuppression()
    suppressPending = true
    suppressTimer = setTimeout(clearSuppression, SUPPRESSION_WINDOW_MS)
}

export function suppressClickAfterRelease() {
    const onRelease = () => {
        document.removeEventListener("mousedown", onNewPress, true)
        suppressNextClick()
    }
    // A release outside the page sends no `mouseup`: this would stay armed
    const onNewPress = () => {
        document.removeEventListener("mouseup", onRelease, true)
    }

    document.addEventListener("mouseup", onRelease, {
        once: true,
        capture: true,
    })
    document.addEventListener("mousedown", onNewPress, {
        once: true,
        capture: true,
    })
}

function clearSuppression() {
    suppressPending = false
    clearTimeout(suppressTimer)
    suppressTimer = null
}
