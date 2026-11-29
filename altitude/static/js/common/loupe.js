import { Const } from "../constants.js"

/**
 * The Loupe: a lens that follows the pointer over an `object-fit: contain` image and shows the spot
 * under it at the original's pixels or a multiple, so sharpness and noise are judged on the file.
 * The pointer's pixel comes from the image's bounding rect, which includes any CSS transform, so a
 * zoomed pane changes nothing and a level is always relative to the original. The lens paints the
 * already decoded `currentSrc` as its background, pixelated above 1.
 *
 * A level counts device pixels per original pixel, so 1 ("100%") shows each original pixel on one
 * pixel of the display, whatever its scaling (`devicePixelRatio` 2, 1.25 or 1.5): the background is
 * sized in device pixels and placed on their grid, so no rung of a whole number is resampled.
 *
 * A level at or below the pane's own scale shows the next rung above it (or the top rung): a lens
 * that shows what the pane shows is no lens. Only the pane under the pointer shows its lens. The
 * wheel steps one rung per `WHEEL_STEP_PX` of scroll it adds up, so a trackpad's swipe or a wheel
 * spun free climbs as far as it scrolls, not to an end of the ladder at its first event.
 *
 * The keyboard has its own way in (`toggleCentered`, `step`): the lens over the center of a pane's
 * image, shown while the pointer is over no pane, and stepped a rung at a time.
 */

// The scroll one rung takes: a mouse wheel's notch in Chrome, three lines in Firefox
export const WHEEL_STEP_PX = 100

// A pause in the wheel's events this long ends a gesture: what it scrolled short of a rung is dropped
export const WHEEL_IDLE_MS = 250

// A `WheelEvent` in lines (`deltaMode` 1) is converted at this many pixels a line, so a notch of three
// lines is a rung; one in pages (2) at the step itself a page
const WHEEL_LINE_PX = WHEEL_STEP_PX / 3

/**
 * `panes` are `{ paneEl, imageEl, lensEl }`; the stylesheet sizes the lens. `refresh` re-places the
 * lens from the last pointer position, for when the pixels under a resting pointer change.
 * `toggleCentered(imageEl)` shows the lens over the center of that pane's image, or hides it again,
 * and answers whether it shows; `step(steps)` moves the level shown by that many rungs, and does
 * nothing while no lens shows.
 */
export function attachLoupe({ panes, levels, readLevel, saveLevel }) {
    let level = validLevel(levels, readLevel())
    // The last pointer position and its pane; null while over none
    let pointer = null
    // The pane whose image center the keyboard put the lens on; null for none
    let centered = null
    const wheelSteps = wheelStepper()
    const bindings = []

    const bind = (el, type, listener, options) => {
        el.addEventListener(type, listener, options)
        bindings.push(() => el.removeEventListener(type, listener, options))
    }

    const hideAll = () => panes.forEach(({ lensEl }) => hideLens(lensEl))

    // The pointer's spot, else the centered pane's image center; null for neither
    const shownAt = () =>
        pointer ??
        (centered && isShown(centered.imageEl) ? centerOf(centered) : null)

    // Measures before writing, so the browser lays the stage out once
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
        // The keyboard's lens comes back once the pointer leaves
        bind(pane.paneEl, "pointerleave", () => {
            pointer = null
            place()
        })
        bind(
            pane.paneEl,
            "wheel",
            (event) => {
                // A wheel with a modifier is the browser's (Ctrl zooms the page)
                if (
                    event.ctrlKey ||
                    event.metaKey ||
                    event.altKey ||
                    event.shiftKey
                ) {
                    return
                }

                // The pane does not scroll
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

    // Stepping from the level shown, not the one chosen, makes every step change what the lens shows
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
        // The lenses are left as they were found, for a caller that keeps them past the Loupe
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

/**
 * Adds up a wheel's `deltaY` and answers the rungs it has scrolled through since the last answer: up
 * (positive) on a scroll up, a negative `deltaY`. A turn of direction, or a pause of `WHEEL_IDLE_MS`,
 * starts the sum again, so a level steps back at once and a remainder never carries into the next
 * gesture. A mouse wheel's notch is at least a rung whatever its size (`isNotch`), so browser zoom,
 * which shrinks a notch's pixels, skips none; a trackpad's small deltas add up. `at` is the event's
 * `timeStamp`.
 */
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
        // A sideways scroll moves nothing, and keeps what was scrolled so far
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
        if (steps === 0 && isNotch(deltaY, deltaMode)) {
            steps = Math.sign(pixels)
            scrolled = 0
        } else {
            scrolled -= steps * WHEEL_STEP_PX
        }
        return steps === 0 ? 0 : -steps
    }
}

/**
 * Whether a wheel event is a mouse wheel's notch: one counted in lines or pages, or a whole number of
 * pixels of at least half a rung, which a trackpad's fine deltas are not
 */
function isNotch(deltaY, deltaMode) {
    return (
        deltaMode !== 0 ||
        (Number.isInteger(deltaY) && Math.abs(deltaY) >= WHEEL_STEP_PX / 2)
    )
}

/** `steps` rungs up (positive) or down; the ends of the ladder stay */
export function steppedLevel(levels, level, steps) {
    const index = levels.indexOf(level) + steps
    return levels[Math.min(levels.length - 1, Math.max(0, index))]
}

/** `fit` is the pane's own scale in device pixels per original pixel, the levels' unit */
export function effectiveLevel(levels, chosen, fit) {
    if (chosen > fit) {
        return chosen
    }
    return levels.find((rung) => rung > fit) ?? levels[levels.length - 1]
}

/** The pane hides the image while a frame loads; a failed image is complete at no natural size */
function isShown(imageEl) {
    return (
        imageEl.isConnected &&
        imageEl.clientWidth > 0 &&
        imageEl.naturalWidth > 0 &&
        imageEl.complete &&
        getComputedStyle(imageEl).visibility !== "hidden"
    )
}

/** The painted box under `contain` in viewport coordinates, and `fit`: screen pixels per original pixel */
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

/** The viewport point at the center of the pane's painted image, as a pointer over it would be */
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

/** The center of a painted box (`paintedBox`) of an image of `naturalSize` */
export function paintedCenter({ left, top, fit }, naturalSize) {
    return {
        x: left + (naturalSize.width * fit) / 2,
        y: top + (naturalSize.height * fit) / 2,
    }
}

/** Null when the image is not shown or the pointer is over a letterbox bar */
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

/** Device pixels per CSS pixel: 1 when the browser does not say */
function deviceRatio() {
    return globalThis.devicePixelRatio || 1
}

/**
 * The lens is sized by the stylesheet, so it is shown before it is measured. Its origin is the
 * offset parent's padding box, and its border lies outside its background, so the pixel is centered
 * in the lens's padding box.
 */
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

/**
 * Where the lens goes and how its background is laid, in CSS pixels, for `level` device pixels per
 * original pixel at `ratio` device pixels per CSS pixel. `origin` is where the lens's offsets start in
 * the viewport (its offset parent's padding box), `center` the pixel under the pointer from there, and
 * `border` the lens's own border, which its background starts inside. The lens and its background's
 * origin are put on the viewport's device pixel grid, where the display's pixels are: an offset parent
 * at a fraction of a device pixel would otherwise shift both off it. So a whole level maps each original
 * pixel onto whole device pixels and nothing is resampled. The pixel under the pointer is centered in
 * the lens's padding box, to within a device pixel.
 */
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
    const onGrid = (cssPixels) => Math.round(cssPixels * ratio) / ratio
    const scale = level / ratio
    // In the viewport, on its grid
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

/** The image is set only when it changed */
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
