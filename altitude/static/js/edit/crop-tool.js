import { Const } from "../constants.js"
import {
    cropRect,
    draggedStraighten,
    outlineIfKept,
    sliderDrag,
    withCrop,
    withSlider,
} from "./adjust.js"
import { clamp, frameSize, limitTransition, MIN_CROP } from "./geometry.js"
import {
    drawLevelLine,
    hideLevelLine,
    straightenFromLine,
} from "./level-tool.js"

export const GUIDES = Object.freeze([
    { id: "thirds", label: "Thirds" },
    { id: "grid", label: "Grid" },
    { id: "golden", label: "Golden ratio" },
    { id: "diagonals", label: "Diagonals" },
    { id: "none", label: "None" },
])

const NUDGE = 1
const NUDGE_LARGE = 10

function guideLines(id) {
    const vertical = (x) => `<line x1="${x}" y1="0" x2="${x}" y2="100"/>`
    const horizontal = (y) => `<line x1="0" y1="${y}" x2="100" y2="${y}"/>`
    const both = (at) => at.map((v) => vertical(v) + horizontal(v)).join("")
    switch (id) {
        case "thirds":
            return both([100 / 3, 200 / 3])
        case "grid":
            return both([12.5, 25, 37.5, 50, 62.5, 75, 87.5])
        case "golden":
            return both([38.2, 61.8])
        case "diagonals":
            return '<line x1="0" y1="0" x2="100" y2="100"/><line x1="100" y1="0" x2="0" y2="100"/>'
        default:
            return ""
    }
}

export function createCropTool(host) {
    let guide = 0
    let gesture = null
    let returnFocus = null
    let bound = { rect: null, layer: null }

    function viewEl() {
        return document.getElementById("imageDetailView")
    }

    function layerEl() {
        return document.getElementById("cropLayer")
    }

    function frameEl() {
        return document.getElementById("cropFrame")
    }

    function rectEl() {
        return document.getElementById("cropRect")
    }

    function attach(fragmentEl) {
        for (const el of [bound.rect, bound.layer]) {
            if (el && window.interact) {
                window.interact(el).unset()
            }
        }
        gesture = null
        const rect = fragmentEl.querySelector("#cropRect")
        const layer = fragmentEl.querySelector("#cropLayer")
        if (!rect || !layer || !window.interact) {
            bound = { rect: null, layer: null }
            return
        }
        bound = { rect, layer }

        window
            .interact(rect)
            .styleCursor(false)
            .draggable({
                listeners: { start: moveStart, move: moveOn, end: gestureEnd },
            })
            .resizable({
                edges: {
                    left: ".crop-handle.w",
                    right: ".crop-handle.e",
                    top: ".crop-handle.n",
                    bottom: ".crop-handle.s",
                },
                modifiers: [
                    window.interact.modifiers.restrictSize({
                        min: minimumSize,
                    }),
                ],
                listeners: {
                    start: resizeStart,
                    move: resizeOn,
                    end: gestureEnd,
                },
            })
        window
            .interact(layer)
            .styleCursor(false)
            .draggable({
                ignoreFrom: "#cropRect",
                listeners: { start: turnStart, move: turnOn, end: turnEnd },
            })
        rect.addEventListener("keydown", nudge)
    }

    function minimumSize() {
        const box = frameEl()?.getBoundingClientRect()
        return box
            ? { width: box.width * MIN_CROP, height: box.height * MIN_CROP }
            : { width: 0, height: 0 }
    }

    function frame(recipe) {
        const { width, height } = host.upright()
        return frameSize(width, height, recipe)
    }

    function propose(proposed, { soon = false } = {}) {
        const recipe = host.recipe()
        // interact.js restricts only to upright rectangles, and the outline of
        // a straightened image is tilted.
        const next = limitTransition(
            cropRect(recipe),
            proposed,
            outlineIfKept(recipe, host.upright()),
        )
        const changed = withCrop(recipe, next, host.upright())
        if (soon) {
            host.commitSoon(changed)
        } else {
            host.preview(changed)
        }
    }

    function markDragging(on) {
        bound.layer?.toggleAttribute("data-dragging", on)
    }

    function moveStart(event) {
        if (host.tool() !== "crop") {
            return
        }
        gesture = {
            kind: "move",
            start: cropRect(host.recipe()),
            x0: event.clientX,
            y0: event.clientY,
            box: frameEl().getBoundingClientRect(),
        }
        markDragging(true)
    }

    function moveOn(event) {
        if (gesture?.kind !== "move") {
            return
        }
        const { start, x0, y0, box } = gesture
        propose({
            ...start,
            x: clamp(
                start.x + (event.clientX - x0) / box.width,
                0,
                1 - start.w,
            ),
            y: clamp(
                start.y + (event.clientY - y0) / box.height,
                0,
                1 - start.h,
            ),
        })
    }

    function resizeStart() {
        if (host.tool() !== "crop") {
            return
        }
        gesture = { kind: "resize", box: frameEl().getBoundingClientRect() }
        markDragging(true)
    }

    function resizeOn(event) {
        if (gesture?.kind !== "resize") {
            return
        }
        const { box } = gesture
        const { left, top, width, height } = event.rect
        propose({
            x: (left - box.left) / box.width,
            y: (top - box.top) / box.height,
            w: width / box.width,
            h: height / box.height,
        })
    }

    function gestureEnd() {
        const ended = gesture
        gesture = null
        markDragging(false)
        if (ended && ended.kind !== "level") {
            host.commit(host.recipe())
        }
    }

    function turnStart(event) {
        if (host.tool() === "level") {
            gesture = {
                kind: "level",
                from: { x: event.clientX, y: event.clientY },
            }
            drawLevelLine(gesture.from, gesture.from)
            return
        }
        const box = rectEl().getBoundingClientRect()
        gesture = {
            kind: "turn",
            center: {
                x: box.left + box.width / 2,
                y: box.top + box.height / 2,
            },
            from: { x: event.clientX, y: event.clientY },
            straighten: host.recipe().straighten,
            turnTo: sliderDrag(host.recipe(), "straighten", host.upright()),
        }
        markDragging(true)
    }

    function turnOn(event) {
        if (gesture?.kind === "level") {
            drawLevelLine(gesture.from, { x: event.clientX, y: event.clientY })
            return
        }
        if (gesture?.kind !== "turn") {
            return
        }
        const straighten = draggedStraighten(
            gesture.straighten,
            gesture.center,
            gesture.from,
            { x: event.clientX, y: event.clientY },
        )
        host.preview(gesture.turnTo(straighten))
    }

    function turnEnd(event) {
        if (gesture?.kind === "level") {
            const straighten = straightenFromLine(
                host.recipe().straighten,
                gesture.from,
                { x: event.clientX, y: event.clientY },
            )
            hideLevelLine()
            gesture = null
            if (straighten !== null) {
                host.closeTool()
                host.commit(
                    withSlider(
                        host.recipe(),
                        "straighten",
                        straighten,
                        host.upright(),
                    ),
                )
            }
            return
        }
        gestureEnd()
    }

    function nudge(event) {
        const steps = {
            ArrowLeft: [-1, 0],
            ArrowRight: [1, 0],
            ArrowUp: [0, -1],
            ArrowDown: [0, 1],
        }[event.key]
        if (!steps || event.ctrlKey || event.metaKey || event.altKey) {
            return
        }
        event.preventDefault()
        const recipe = host.recipe()
        const { width, height } = frame(recipe)
        const pixels = event.shiftKey ? NUDGE_LARGE : NUDGE
        const start = cropRect(recipe)
        propose(
            {
                ...start,
                x: clamp(start.x + (steps[0] * pixels) / width, 0, 1 - start.w),
                y: clamp(
                    start.y + (steps[1] * pixels) / height,
                    0,
                    1 - start.h,
                ),
            },
            { soon: true },
        )
    }

    function toolChanged() {
        const layer = layerEl()
        if (!layer) {
            return
        }
        const tool = host.tool()
        const hadFocus = layer.contains(document.activeElement)
        gesture = null
        hideLevelLine()
        markDragging(false)
        layer.hidden = tool !== "crop" && tool !== "level"
        layer.toggleAttribute("data-level", tool === "level")
        viewEl()?.toggleAttribute(
            Const.attributes.cropToolOpen,
            tool === "crop",
        )
        if (tool === "crop") {
            sync()
            returnFocus = document.activeElement
            rectEl()?.focus({ preventScroll: true })
        } else if (hadFocus && returnFocus?.isConnected) {
            returnFocus.focus({ preventScroll: true })
        }
    }

    function sync() {
        const rect = rectEl()
        const recipe = host.recipe()
        if (host.tool() !== "crop" || !rect || !recipe) {
            return
        }
        const crop = cropRect(recipe)
        rect.style.left = `${crop.x * 100}%`
        rect.style.top = `${crop.y * 100}%`
        rect.style.width = `${crop.w * 100}%`
        rect.style.height = `${crop.h * 100}%`

        const { id } = GUIDES[guide]
        const guideEl = rect.querySelector(".crop-guide")
        if (guideEl && guideEl.dataset.guide !== id) {
            guideEl.innerHTML = guideLines(id)
            guideEl.dataset.guide = id
        }
    }

    function cycleGuide() {
        guide = (guide + 1) % GUIDES.length
        sync()
        host.changed()
    }

    return {
        attach,
        toolChanged,
        sync,
        cycleGuide,
        guideLabel: () => GUIDES[guide].label,
    }
}
