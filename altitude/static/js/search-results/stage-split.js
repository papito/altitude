const START = 0.5
const MARGIN = 0.02
const KEY_STEP = 0.05

export function createStageSplit({ id, onMove = () => {} }) {
    let at = START

    function splitEl() {
        return document.getElementById(id)
    }

    function handleOf(el) {
        return el.querySelector('[role="separator"]')
    }

    function show(shown) {
        const el = splitEl()
        if (el) {
            el.hidden = !shown
            paint(el)
        }
    }

    function paint(el) {
        el.style.setProperty("--split-at", `${at * 100}%`)
        handleOf(el).setAttribute("aria-valuenow", String(Math.round(at * 100)))
    }

    function moveTo(place) {
        at = Math.min(1 - MARGIN, Math.max(MARGIN, place))
        paint(splitEl())
        onMove()
    }

    function attach() {
        const el = splitEl()
        if (!el) {
            return
        }
        const handleEl = handleOf(el)
        let dragging = false
        handleEl.addEventListener("pointerdown", (event) => {
            if (event.button !== 0) {
                return
            }
            dragging = true
            handleEl.setPointerCapture(event.pointerId)
            event.preventDefault()
        })
        handleEl.addEventListener("pointermove", (event) => {
            if (!dragging) {
                return
            }
            const box = el.getBoundingClientRect()
            moveTo((event.clientX - box.left) / box.width)
        })
        const end = () => (dragging = false)
        handleEl.addEventListener("pointerup", end)
        handleEl.addEventListener("pointercancel", end)
        handleEl.addEventListener("keydown", (event) => {
            const step = { ArrowLeft: -KEY_STEP, ArrowRight: KEY_STEP }[
                event.key
            ]
            if (step) {
                event.preventDefault()
                moveTo(at + step)
            }
        })
    }

    return { attach, show, at: () => at }
}
