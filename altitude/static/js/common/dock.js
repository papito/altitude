import { Const } from "../constants.js"
import { readStoredObject, writeStoredFields } from "./stored-state.js"

const KEY_STEP = 1
const KEY_STEP_LARGE = 5

const AXIS_KEYS = {
    [Const.dockSides.left]: ["ArrowLeft", "ArrowRight"],
    [Const.dockSides.right]: ["ArrowRight", "ArrowLeft"],
    [Const.dockSides.top]: ["ArrowUp", "ArrowDown"],
    [Const.dockSides.bottom]: ["ArrowDown", "ArrowUp"],
}

export function isVerticalAxis(side) {
    return side === Const.dockSides.top || side === Const.dockSides.bottom
}

export function createDock({
    storage,
    pickAttribute = null,
    followSide = null,
    layout,
    container,
    sizeEl,
    divider,
    defaults,
    minimums,
    redockOnOrientationChange = false,
    orientsDivider = false,
    onSideChange = () => {},
}) {
    const state = { side: null, widthShare: null, heightShare: null }

    let active = false

    const boundDividers = new WeakSet()

    function start() {
        Object.assign(state, rememberedState())
        active = true

        if (redockOnOrientationChange) {
            window
                .matchMedia("(orientation: portrait)")
                .addEventListener("change", () => {
                    if (state.side === null) {
                        applyEffectiveSide()
                        onSideChange(side())
                    }
                })
        }

        window.addEventListener("resize", () => applyShare())

        if (pickAttribute) {
            document.body.addEventListener("click", (event) => {
                const pickEl = event.target.closest?.(`[${pickAttribute}]`)
                if (pickEl) {
                    setSide(pickEl.getAttribute(pickAttribute))
                }
            })
        }
    }

    function layOut() {
        applyEffectiveSide()
    }

    function setSide(newSide) {
        if (
            followSide ||
            !Object.values(Const.dockSides).includes(newSide) ||
            newSide === state.side
        ) {
            return
        }

        state.side = newSide
        remember()
        applyEffectiveSide()
        onSideChange(side())
    }

    function side() {
        return (
            container()?.getAttribute(layout.sideAttribute) ?? defaults.side()
        )
    }

    function isActive() {
        return active
    }

    function share() {
        const vertical = isVerticalAxis(side())
        const remembered = vertical ? state.heightShare : state.widthShare
        return remembered ?? defaultShare(vertical)
    }

    function setShare(percent) {
        if (!active) {
            return
        }

        const bounds = shareBounds()
        storeShare(clampShare(percent, bounds))
        applyShare(bounds)
        remember()
    }

    function defaultShare(vertical) {
        return vertical ? defaults.heightShare : defaults.widthShare
    }

    function storeShare(value) {
        if (isVerticalAxis(side())) {
            state.heightShare = value
        } else {
            state.widthShare = value
        }
    }

    function applyEffectiveSide() {
        const el = container()
        if (!el) {
            return
        }

        const effective = followSide?.() ?? state.side ?? defaults.side()
        el.setAttribute(layout.sideAttribute, effective)

        if (orientsDivider) {
            const dividerEl = divider()
            const vertical = isVerticalAxis(effective)
            dividerEl?.classList.toggle("vertical", !vertical)
            dividerEl?.classList.toggle("horizontal", vertical)
        }

        applyShare()
        if (pickAttribute) {
            syncDockControl(effective)
        }
    }

    function syncDockControl(effective) {
        let checkedEl = null
        document.querySelectorAll(`[${pickAttribute}]`).forEach((optionEl) => {
            const checked = optionEl.getAttribute(pickAttribute) === effective
            optionEl.setAttribute("aria-checked", String(checked))
            if (checked) {
                checkedEl = optionEl
            }
        })

        const hostEl = checkedEl?.closest("[data-choice-menu]")
        const triggerEl = hostEl?.querySelector('[aria-haspopup="menu"]')
        const glyphEl = checkedEl?.querySelector(".glyph")
        if (!triggerEl || !glyphEl) {
            return
        }

        triggerEl.replaceChildren(glyphEl.cloneNode(true))
        const label = `${hostEl.dataset.choiceMenu}: ${checkedEl.textContent.trim()}`
        triggerEl.setAttribute("aria-label", label)
        triggerEl.title = label
    }

    function applyShare(bounds = shareBounds()) {
        const el = container()
        if (!el) {
            return
        }

        const laidOut = clampShare(share(), bounds)
        el.style.setProperty(layout.shareProperty, `${laidOut}%`)
        writeDividerState(bounds, laidOut)
    }

    function shareBounds() {
        const vertical = isVerticalAxis(side())
        const mainEl = sizeEl()
        const dividerEl = divider()
        const size = mainEl
            ? vertical
                ? mainEl.offsetHeight
                : mainEl.offsetWidth
            : 0

        if (!size) {
            return { min: 0, max: 100 }
        }

        const dividerSize = dividerEl
            ? vertical
                ? dividerEl.offsetHeight
                : dividerEl.offsetWidth
            : 0
        const { panel, content } = minimums(vertical)

        const min = (panel / size) * 100
        const max = ((size - dividerSize - content) / size) * 100

        return { min, max: Math.max(min, max) }
    }

    function clampShare(percent, { min, max }) {
        const bounded = Math.min(max, Math.max(min, percent))
        return Math.round(bounded * 10) / 10
    }

    function bindDivider(dividerEl) {
        if (!dividerEl || boundDividers.has(dividerEl)) {
            return
        }
        boundDividers.add(dividerEl)

        let dragBounds = null

        dividerEl.addEventListener("pointerdown", (event) => {
            if (event.button !== 0) {
                return
            }
            dragBounds = shareBounds()
            dividerEl.setPointerCapture(event.pointerId)
            dividerEl.dataset.dragging = ""
        })

        dividerEl.addEventListener("pointermove", (event) => {
            if (dragBounds === null) {
                return
            }
            storeShare(clampShare(shareAtPointer(event), dragBounds))
            applyShare(dragBounds)
        })

        const endDrag = () => {
            if (dragBounds === null) {
                return
            }
            dragBounds = null
            delete dividerEl.dataset.dragging
            remember()
        }
        dividerEl.addEventListener("pointerup", endDrag)
        dividerEl.addEventListener("pointercancel", endDrag)

        dividerEl.addEventListener("dblclick", resetShare)

        dividerEl.addEventListener("keydown", (event) => {
            const [towardPanel, awayFromPanel] = AXIS_KEYS[side()]
            const step = event.shiftKey ? KEY_STEP_LARGE : KEY_STEP

            switch (event.key) {
                case towardPanel:
                    setShare(share() - step)
                    break
                case awayFromPanel:
                    setShare(share() + step)
                    break
                case "Home":
                    setShare(0)
                    break
                case "End":
                    setShare(100)
                    break
                case "Enter":
                    resetShare()
                    break
                default:
                    return
            }

            event.preventDefault()
        })
    }

    function shareAtPointer(event) {
        const rect = sizeEl().getBoundingClientRect()

        switch (side()) {
            case Const.dockSides.right:
                return ((rect.right - event.clientX) / rect.width) * 100
            case Const.dockSides.top:
                return ((event.clientY - rect.top) / rect.height) * 100
            case Const.dockSides.bottom:
                return ((rect.bottom - event.clientY) / rect.height) * 100
            default:
                return ((event.clientX - rect.left) / rect.width) * 100
        }
    }

    function resetShare() {
        setShare(defaultShare(isVerticalAxis(side())))
    }

    function writeDividerState({ min, max }, laidOut) {
        const dividerEl = divider()
        if (!dividerEl || !active) {
            return
        }

        dividerEl.setAttribute(
            "aria-orientation",
            isVerticalAxis(side()) ? "horizontal" : "vertical",
        )
        dividerEl.setAttribute("aria-valuemin", String(Math.round(min)))
        dividerEl.setAttribute("aria-valuemax", String(Math.round(max)))
        dividerEl.setAttribute("aria-valuenow", String(Math.round(laidOut)))
    }

    function rememberedState() {
        const stored = readStoredObject(storage.key)
        const saved = storage.field ? stored[storage.field] : stored
        if (typeof saved !== "object" || saved === null) {
            return {}
        }

        const read = {}
        if (Object.values(Const.dockSides).includes(saved.side)) {
            read.side = saved.side
        }
        if (Number.isFinite(saved.widthShare)) {
            read.widthShare = saved.widthShare
        }
        if (Number.isFinite(saved.heightShare)) {
            read.heightShare = saved.heightShare
        }
        return read
    }

    function remember() {
        const saved = {
            widthShare: state.widthShare ?? defaults.widthShare,
            heightShare: state.heightShare ?? defaults.heightShare,
        }
        if (state.side !== null) {
            saved.side = state.side
        }

        writeStoredFields(
            storage.key,
            storage.field ? { [storage.field]: saved } : saved,
        )
    }

    return {
        start,
        layOut,
        bindDivider,
        setSide,
        side,
        share,
        setShare,
        isActive,
    }
}
