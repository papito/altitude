/**
 * The Loupe's arithmetic (`altitude/static/js/common/loupe.js`): how far a wheel steps the level, which level a pane
 * shows, where the lens and its background go on a scaled display, and where the keyboard puts the lens. The module loads behind a `window` stand-in, as
 * `constants.js` sets `window.Const`. Run by `make test-js`.
 */
import { test } from "node:test"
import assert from "node:assert/strict"

globalThis.window = globalThis

const { effectiveLevel, lensPlacement, paintedCenter, steppedLevel, wheelStepper, WHEEL_IDLE_MS, WHEEL_STEP_PX } = await import(
    "../../altitude/static/js/common/loupe.js"
)

const LEVELS = [0.5, 1, 1.5, 2, 2.5, 3, 3.5, 4]

test("A wheel's notch is one rung, and a swipe climbs as far as it scrolls", () => {
    const steps = wheelStepper()
    // A mouse notch in Chrome, up then down
    assert.equal(steps(-WHEEL_STEP_PX), 1)
    assert.equal(steps(WHEEL_STEP_PX), -1)

    // A trackpad's swipe up: many small deltas, a rung for each 100 px of them, the remainder kept
    const swipe = wheelStepper()
    const rungs = Array.from({ length: 25 }, () => swipe(-12)).reduce((sum, step) => sum + step, 0)
    assert.equal(rungs, 3)
    assert.equal(swipe(-4), 0)
    assert.equal(swipe(-0), 0)

    // A wheel spun free sends deltas of thousands at once: as many rungs, which the ladder's ends then hold
    assert.equal(wheelStepper()(-1200), 12)
    assert.equal(steppedLevel(LEVELS, 1, 12), 4)
    assert.equal(steppedLevel(LEVELS, 1, -12), 0.5)
})

test("A turn of direction starts the sum again, and a wheel in lines or pages steps by the same distance", () => {
    const steps = wheelStepper()
    // A trackpad's fine delta
    assert.equal(steps(-60.5), 0)
    // Without the restart, the 60 px up would cancel most of this
    assert.equal(steps(100), -1)

    // Firefox's notch: three lines
    assert.equal(wheelStepper()(-3, 1), 1)
    assert.equal(wheelStepper()(1, 2), -1)
})

test("A pause ends a gesture, so what it scrolled short of a rung does not carry into the next", () => {
    const steps = wheelStepper()
    assert.equal(steps(-30.5, 0, 0), 0)
    assert.equal(steps(-30.5, 0, 50), 0)
    // Within the gesture the two add up with this one to a rung
    assert.equal(steps(-40.5, 0, 100), 1)

    const paused = wheelStepper()
    assert.equal(paused(-70.5, 0, 0), 0)
    assert.equal(paused(-40.5, 0, WHEEL_IDLE_MS + 1), 0)
})

test("A mouse wheel's notch is a rung whatever its size, while a trackpad's deltas add up", () => {
    // Chrome at 125% page zoom: a notch is 80 px, and each still steps once
    const zoomed = wheelStepper()
    assert.deepEqual([0, 10, 20].map((at) => zoomed(-80, 0, at)), [1, 1, 1])
    assert.equal(zoomed(80, 0, 30), -1)
    // A trackpad's whole but small deltas
    const swipe = wheelStepper()
    assert.deepEqual([0, 5, 10, 15].map((at) => swipe(-30, 0, at)), [0, 0, 0, 1])
})

test("A level at or below the pane's own scale shows the next rung above it, in device pixels", () => {
    // A pane showing a 6,000 px original 1,500 CSS px wide on a 2x display: 0.5 device pixels per original pixel
    assert.equal(effectiveLevel(LEVELS, 0.5, 0.25 * 2), 1)
    assert.equal(effectiveLevel(LEVELS, 1, 0.5), 1)
    assert.equal(effectiveLevel(LEVELS, 1, 4), 4)
})

test("At 100% each original pixel is one device pixel, laid on the device grid at any display scaling", () => {
    const placement = (ratio, level = 1) =>
        lensPlacement({
            center: { x: 300.3, y: 200.7 },
            lensSize: { width: 202, height: 202 },
            paddingSize: { width: 200, height: 200 },
            pixel: { x: 1234.6, y: 987.2 },
            naturalSize: { width: 6000, height: 4000 },
            level,
            ratio,
        })
    const onGrid = (value, ratio) => {
        const devicePixels = parseFloat(value) * ratio
        return Math.abs(devicePixels - Math.round(devicePixels)) < 1e-9
    }

    for (const ratio of [1, 1.25, 1.5, 2]) {
        const { left, top, backgroundSize, backgroundPosition, imageRendering } = placement(ratio)
        // The original's 6,000 pixels on 6,000 device pixels
        assert.equal(parseFloat(backgroundSize.split(" ")[0]) * ratio, 6000, `at ${ratio}x`)
        assert.equal(imageRendering, "")
        for (const value of [left, top, ...backgroundPosition.split(" ")]) {
            assert.ok(onGrid(value, ratio), `${value} is on the device grid at ${ratio}x`)
        }
    }

    // An offset parent at a fraction of a device pixel, under a lens with a one-pixel border: the lens and its background's origin
    // are on the viewport's grid, not the parent's
    for (const ratio of [1.25, 1.5]) {
        const origin = { x: 100.3, y: 50.45 }
        const border = { left: 1, top: 1 }
        const placed = lensPlacement({
            origin,
            center: { x: 300.3, y: 200.7 },
            border,
            lensSize: { width: 202, height: 202 },
            paddingSize: { width: 200, height: 200 },
            pixel: { x: 1234.6, y: 987.2 },
            naturalSize: { width: 6000, height: 4000 },
            level: 1,
            ratio,
        })
        const left = origin.x + parseFloat(placed.left)
        const top = origin.y + parseFloat(placed.top)
        const [positionX, positionY] = placed.backgroundPosition.split(" ").map(parseFloat)
        assert.ok(onGrid(left, ratio) && onGrid(top, ratio), `the lens at ${left}, ${top} on the grid at ${ratio}x`)
        assert.ok(
            onGrid(left + border.left + positionX, ratio) && onGrid(top + border.top + positionY, ratio),
            `the background's origin on the grid at ${ratio}x`,
        )
    }

    // Above 100% a pixel is a block of device pixels, drawn hard-edged
    const twice = placement(1.5, 2)
    assert.equal(parseFloat(twice.backgroundSize) * 1.5, 12000)
    assert.equal(twice.imageRendering, "pixelated")
    assert.equal(twice.level, "200%")
})

test("The keyboard's lens is at the center of the painted image, letterbox bars aside", () => {
    // A 4000x3000 original painted at a tenth, 50 px in from the pane's left edge
    assert.deepEqual(paintedCenter({ left: 50, top: 0, fit: 0.1 }, { width: 4000, height: 3000 }), { x: 250, y: 150 })
    // A portrait one, 20 px down
    assert.deepEqual(paintedCenter({ left: 0, top: 20, fit: 0.2 }, { width: 1000, height: 2000 }), { x: 100, y: 220 })
})
