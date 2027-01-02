import SelectionArea from "../lib/viselect.esm.js"
import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import {
    suppressClickAfterRelease,
    suppressNextClick,
} from "./click-suppression.js"

const AUTOSCROLL_EDGE_PX = 32
const START_THRESHOLD_PX = 10

export const BoxMode = Object.freeze({
    REPLACE: "replace",
    ADD: "add",
    EXCLUDE: "exclude",
})

let current = null

let replaying = false

export function bindBoxSelection({
    areaElement,
    scrollElement,
    itemSelector,
    onBox,
}) {
    current?.destroy()
    current = null

    if (areaElement && scrollElement) {
        current = createBoxSelection({
            areaElement,
            scrollElement,
            itemSelector,
            onBox,
        })
    }
}

export function boxModeOf({ shiftKey, ctrlKey, metaKey }) {
    if (shiftKey) {
        return BoxMode.ADD
    }

    return ctrlKey || metaKey ? BoxMode.EXCLUDE : BoxMode.REPLACE
}

export function commitBox(assetIds, mode) {
    const store = Alpine.store(Const.state.selectedAssets)

    if (mode === BoxMode.EXCLUDE && store.isAll) {
        store.exclude(assetIds)
    } else if (mode === BoxMode.EXCLUDE) {
        store.deselect(assetIds)
    } else if (mode === BoxMode.REPLACE) {
        store.replaceWith(assetIds)
    } else {
        assetIds.forEach((id) => store.select(id))
    }

    console.debug(
        "Box selection: %d thumbnails in the box, mode: %s, now: %s",
        assetIds.length,
        mode,
        store.label,
    )
}

function createBoxSelection({
    areaElement,
    scrollElement,
    itemSelector,
    onBox,
}) {
    let gesture = null

    const selection = new SelectionArea({
        selectables: [itemSelector],
        startAreas: [areaElement],
        boundaries: [scrollElement],
        container: "body",
        behaviour: {
            overlap: "drop",
            intersect: "touch",
            startThreshold: START_THRESHOLD_PX,
            scrolling: {
                startScrollMargins: { x: 0, y: AUTOSCROLL_EDGE_PX },
            },
        },
        features: {
            touch: false,
            range: false,
            deselectOnBlur: false,
            singleTap: { allow: false },
        },
    })

    selection.on("beforestart", ({ event }) => {
        if (!(event instanceof MouseEvent) || event.button !== 0) {
            return false
        }

        const target = event.target instanceof Element ? event.target : null
        const overItem = target?.closest(itemSelector)

        if (!target || (overItem && boxModeOf(event) === BoxMode.REPLACE)) {
            return false
        }

        beginGesture(event)
    })

    selection.on("start", () => startDragging())

    selection.on("move", () => resumeAutoscrollAtEdge())

    selection.on("stop", ({ event, store }) => {
        if (!gesture) {
            return
        }

        const { mode } = gesture
        const candidates = [...new Set(store.selected)].filter((el) =>
            areaElement.contains(el),
        )

        endGesture()

        if (!event) {
            return
        }

        suppressNextClick()
        onBox(candidates, mode)
    })

    function beginGesture(event) {
        gesture = {
            mode: boxModeOf(event),
            dragging: false,
            pointer: null,
            replayScheduled: false,
            detach: [],
        }
        rememberPointer(event)

        // Not from Viselect's `move`: while it autoscrolls, that carries the
        // old event that started the scroll (3.9.0)
        listen(document, "mousemove", trackPointer)

        listen(document, "selectstart", preventDefault)

        // Viselect emits no `stop` for a press that never becomes a drag
        listen(document, "mouseup", () => {
            if (!gesture?.dragging) {
                endGesture()
            }
        })

        // The context menu (Ctrl+click on a Mac) can take the `mouseup`, and
        // the box would follow the pointer once the menu closes
        listen(document, "contextmenu", () =>
            cancelGesture("context menu opened"),
        )
    }

    function startDragging() {
        gesture.dragging = true
        window.getSelection()?.removeAllRanges()

        listen(window, "keydown", onKeydown, { capture: true })
        listen(window, "blur", () => cancelGesture("window lost focus"))
        listen(document, "visibilitychange", () => {
            if (document.hidden) {
                cancelGesture("page hidden")
            }
        })

        listen(areaElement, "htmx:after:settle", () => {
            selection.resolveSelectables()
            refreshGeometry()
        })

        // `load` does not bubble
        listen(areaElement, "load", refreshGeometry, { capture: true })

        let initialSizesReported = false
        const observer = new ResizeObserver(() => {
            if (!initialSizesReported) {
                initialSizesReported = true
                return
            }

            refreshGeometry()
        })
        observer.observe(scrollElement)
        observer.observe(areaElement)
        gesture.detach.push(() => observer.disconnect())
    }

    function onKeydown(event) {
        if (event.key !== "Escape") {
            return
        }

        event.preventDefault()
        event.stopPropagation()
        cancelGesture("Escape")
    }

    function rememberPointer(event) {
        if (gesture && event instanceof MouseEvent) {
            gesture.pointer = { x: event.clientX, y: event.clientY }
        }
    }

    function trackPointer(event) {
        if (!replaying) {
            rememberPointer(event)
        }
    }

    // Viselect 3.9.0 finds what is in the box only after a `mousemove`, so it
    // would miss thumbnails that load or move under a resting pointer
    function refreshGeometry() {
        replayPointer()
    }

    // Viselect 3.9.0 starts to autoscroll only on a `mousemove`, and stops at
    // the end of the content, so a pointer resting at the edge would not scroll
    function resumeAutoscrollAtEdge() {
        if (!gesture?.dragging || !gesture.pointer || gesture.replayScheduled) {
            return
        }

        const { top, bottom } = scrollElement.getBoundingClientRect()
        const { scrollTop, clientHeight, scrollHeight } = scrollElement
        const { y } = gesture.pointer
        const canScrollDown = scrollTop + clientHeight < scrollHeight - 1
        const atBottomEdge = y > bottom - AUTOSCROLL_EDGE_PX && canScrollDown
        const atTopEdge = y < top + AUTOSCROLL_EDGE_PX && scrollTop > 0

        if (!atBottomEdge && !atTopEdge) {
            return
        }

        gesture.replayScheduled = true
        requestAnimationFrame(() => {
            if (gesture) {
                gesture.replayScheduled = false
            }

            replayPointer()
        })
    }

    function replayPointer() {
        if (!gesture?.dragging || !gesture.pointer) {
            return
        }

        const { x, y } = gesture.pointer
        replaying = true
        try {
            document.dispatchEvent(
                new MouseEvent("mousemove", {
                    clientX: x,
                    clientY: y,
                    bubbles: true,
                    cancelable: true,
                }),
            )
        } finally {
            replaying = false
        }
    }

    function cancelGesture(reason) {
        if (!gesture) {
            return
        }

        const { dragging } = gesture

        selection.cancel()
        endGesture()

        if (dragging) {
            console.debug("Box selection discarded: %s", reason)
            suppressClickAfterRelease()
        }
    }

    function endGesture() {
        if (!gesture) {
            return
        }

        gesture.detach.forEach((detach) => detach())
        gesture = null

        selection.clearSelection(true, true)
    }

    function listen(target, type, handler, options) {
        target.addEventListener(type, handler, options)
        gesture.detach.push(() =>
            target.removeEventListener(type, handler, options),
        )
    }

    function destroy() {
        cancelGesture("grid replaced")
        selection.destroy()
    }

    return { destroy }
}

function preventDefault(event) {
    event.preventDefault()
}
