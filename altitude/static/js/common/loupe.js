import { Const } from "../constants.js"

export const WHEEL_STEP_PX = 100

export const WHEEL_IDLE_MS = 250

// A mouse wheel's notch is 100 px in Chrome, but three lines in Firefox.
const WHEEL_LINE_PX = WHEEL_STEP_PX / 3

export function attachLoupe({ panes, levels, readLevel, saveLevel }) {
    let level = validLevel(levels, readLevel())
    let pointer = null
    let centered = null
    const wheelSteps = wheelStepper()
    const bindings = []

    const bind = (el, type, listener, options) => {
        el.addEventListener(type, listener, options)
        bindings.push(() => el.removeEventListener(type, listener, options))
    }

    const hideAll = () => panes.forEach(({ lensEl }) => hideLens(lensEl))

    const shownAt = () =>
        pointer ??
        (centered && isShown(centered.imageEl) ? centerOf(centered) : null)

    const place = () => {
        const at = shownAt()
        const spot = at && pixelUnder(at)
        if (!spot) {
            hideAll()
            return
        }

        const placement = measureLens(
            at.pane,
            spot.pixel,
            effectiveLevel(levels, level, spot.fit * deviceRatio()),
        )
        for (const pane of panes) {
            if (pane === at.pane) {
                drawLens(pane.lensEl, placement)
            } else {
                hideLens(pane.lensEl)
            }
        }
    }

    const track = (pane) => (event) => {
        pointer = { x: event.clientX, y: event.clientY, pane }
        place()
    }

    for (const pane of panes) {
        bind(pane.paneEl, "pointermove", track(pane))
        bind(pane.paneEl, "pointerleave", () => {
            pointer = null
            place()
        })
        bind(
            pane.paneEl,
            "wheel",
            (event) => {
                if (
                    event.ctrlKey ||
                    event.metaKey ||
                    event.altKey ||
                    event.shiftKey
                ) {
                    return
                }

                event.preventDefault()
                const at = { x: event.clientX, y: event.clientY, pane }
                const spot = pixelUnder(at)
                if (!spot) {
                    return
                }

                const steps = wheelSteps(
                    event.deltaY,
                    event.deltaMode,
                    event.timeStamp,
                )
                if (steps === 0) {
                    return
                }
                stepFrom(spot, steps)
                pointer = at
                place()
            },
            { passive: false },
        )
    }

    function stepFrom(spot, steps) {
        const next = steppedLevel(
            levels,
            effectiveLevel(levels, level, spot.fit * deviceRatio()),
            steps,
        )
        if (next !== level) {
            level = next
            saveLevel(level)
        }
    }

    return {
        refresh: place,
        toggleCentered(imageEl) {
            centered = centered
                ? null
                : (panes.find((pane) => pane.imageEl === imageEl) ?? null)
            place()
            return centered !== null
        },
        step(steps) {
            const at = shownAt()
            const spot = at && pixelUnder(at)
            if (!spot) {
                return
            }
            stepFrom(spot, steps)
            place()
        },
        detach() {
            bindings.splice(0).forEach((unbind) => unbind())
            pointer = null
            centered = null
            for (const { lensEl } of panes) {
                hideLens(lensEl)
                lensEl.removeAttribute("style")
                lensEl.removeAttribute(Const.attributes.loupeLevel)
            }
        },
    }
}

function validLevel(levels, chosen) {
    return levels.includes(chosen) ? chosen : levels[0]
}

export function wheelStepper() {
    let scrolled = 0
    let lastAt = -Infinity
    return (deltaY, deltaMode = 0, at = 0) => {
        const pixels =
            deltaY *
            (deltaMode === 1
                ? WHEEL_LINE_PX
                : deltaMode === 2
                  ? WHEEL_STEP_PX
                  : 1)
        if (pixels === 0) {
            return 0
        }
        if (
            at - lastAt > WHEEL_IDLE_MS ||
            Math.sign(pixels) !== Math.sign(scrolled)
        ) {
            scrolled = 0
        }
        lastAt = at
        scrolled += pixels

        let steps = Math.trunc(scrolled / WHEEL_STEP_PX)
        // Browser zoom shrinks a notch's pixels to less than a step.
        if (steps === 0 && isNotch(deltaY, deltaMode)) {
            steps = Math.sign(pixels)
            scrolled = 0
        } else {
            scrolled -= steps * WHEEL_STEP_PX
        }
        return steps === 0 ? 0 : -steps
    }
}

function isNotch(deltaY, deltaMode) {
    return (
        deltaMode !== 0 ||
        (Number.isInteger(deltaY) && Math.abs(deltaY) >= WHEEL_STEP_PX / 2)
    )
}

export function steppedLevel(levels, level, steps) {
    const index = levels.indexOf(level) + steps
    return levels[Math.min(levels.length - 1, Math.max(0, index))]
}

export function effectiveLevel(levels, chosen, fit) {
    if (chosen > fit) {
        return chosen
    }
    return levels.find((rung) => rung > fit) ?? levels[levels.length - 1]
}

function isShown(imageEl) {
    return (
        imageEl.isConnected &&
        imageEl.clientWidth > 0 &&
        imageEl.naturalWidth > 0 &&
        imageEl.complete &&
        getComputedStyle(imageEl).visibility !== "hidden"
    )
}

function paintedBox(imageEl) {
    const rect = imageEl.getBoundingClientRect()
    const { naturalWidth, naturalHeight } = imageEl
    const fit = Math.min(rect.width / naturalWidth, rect.height / naturalHeight)
    return {
        left: rect.left + (rect.width - naturalWidth * fit) / 2,
        top: rect.top + (rect.height - naturalHeight * fit) / 2,
        fit,
    }
}

function centerOf(pane) {
    const { imageEl } = pane
    return {
        ...paintedCenter(paintedBox(imageEl), {
            width: imageEl.naturalWidth,
            height: imageEl.naturalHeight,
        }),
        pane,
    }
}

export function paintedCenter({ left, top, fit }, naturalSize) {
    return {
        x: left + (naturalSize.width * fit) / 2,
        y: top + (naturalSize.height * fit) / 2,
    }
}

function pixelUnder({ x, y, pane }) {
    const { imageEl } = pane
    if (!isShown(imageEl)) {
        return null
    }

    const box = paintedBox(imageEl)
    const pixelX = (x - box.left) / box.fit
    const pixelY = (y - box.top) / box.fit
    if (
        pixelX < 0 ||
        pixelY < 0 ||
        pixelX >= imageEl.naturalWidth ||
        pixelY >= imageEl.naturalHeight
    ) {
        return null
    }

    return { fit: box.fit, pixel: { x: pixelX, y: pixelY } }
}

function deviceRatio() {
    return globalThis.devicePixelRatio || 1
}

function measureLens({ imageEl, lensEl }, { x: pixelX, y: pixelY }, level) {
    const box = paintedBox(imageEl)

    lensEl.hidden = false
    const originEl = lensEl.offsetParent
    const originRect = originEl.getBoundingClientRect()
    const origin = {
        x: originRect.left + originEl.clientLeft,
        y: originRect.top + originEl.clientTop,
    }
    const { offsetWidth, offsetHeight, clientWidth, clientHeight } = lensEl

    return {
        ...lensPlacement({
            origin,
            center: {
                x: box.left + pixelX * box.fit - origin.x,
                y: box.top + pixelY * box.fit - origin.y,
            },
            border: { left: lensEl.clientLeft, top: lensEl.clientTop },
            lensSize: { width: offsetWidth, height: offsetHeight },
            paddingSize: { width: clientWidth, height: clientHeight },
            pixel: { x: pixelX, y: pixelY },
            naturalSize: {
                width: imageEl.naturalWidth,
                height: imageEl.naturalHeight,
            },
            level,
            ratio: deviceRatio(),
        }),
        backgroundImage: `url("${imageEl.currentSrc}")`,
    }
}

export function lensPlacement({
    origin = { x: 0, y: 0 },
    center,
    border = { left: 0, top: 0 },
    lensSize,
    paddingSize,
    pixel,
    naturalSize,
    level,
    ratio,
}) {
    // The browser resamples a background that lies off the device pixel grid,
    // which blurs the pixels the lens is there to show.
    const onGrid = (cssPixels) => Math.round(cssPixels * ratio) / ratio
    const scale = level / ratio
    const lensLeft = onGrid(origin.x + center.x - lensSize.width / 2)
    const lensTop = onGrid(origin.y + center.y - lensSize.height / 2)
    const backgroundLeft = lensLeft + border.left
    const backgroundTop = lensTop + border.top
    const positionX =
        onGrid(backgroundLeft + paddingSize.width / 2 - pixel.x * scale) -
        backgroundLeft
    const positionY =
        onGrid(backgroundTop + paddingSize.height / 2 - pixel.y * scale) -
        backgroundTop
    return {
        left: `${lensLeft - origin.x}px`,
        top: `${lensTop - origin.y}px`,
        backgroundSize: `${naturalSize.width * scale}px ${naturalSize.height * scale}px`,
        backgroundPosition: `${positionX}px ${positionY}px`,
        imageRendering: level > 1 ? "pixelated" : "",
        level: `${Math.round(level * 100)}%`,
    }
}

function drawLens(lensEl, placement) {
    const { style } = lensEl
    style.left = placement.left
    style.top = placement.top
    if (style.backgroundImage !== placement.backgroundImage) {
        style.backgroundImage = placement.backgroundImage
    }
    style.backgroundSize = placement.backgroundSize
    style.backgroundPosition = placement.backgroundPosition
    style.imageRendering = placement.imageRendering
    lensEl.setAttribute(Const.attributes.loupeLevel, placement.level)
}

function hideLens(lensEl) {
    lensEl.hidden = true
}
