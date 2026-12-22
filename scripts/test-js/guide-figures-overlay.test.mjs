/**
 * The layer over a guide figure (`scripts/guide-figures/overlay.mjs`): when the pointer's button shows as held, when the selection
 * box comes and goes, where the carried picture shows, and that all of it loops with the figure's frames. Run by
 * `make test-js`.
 */
import { test } from "node:test"
import assert from "node:assert/strict"

import {
    animation,
    boxKeyframes,
    heldKeyframes,
    overlay,
    pointerKeyframes,
} from "../guide-figures/overlay.mjs"

const DURATION = 1000

// A drag from 10,10: pressed at 200, moving until 600, released at 700
const DRAG = {
    pointer: [
        { at: 0, x: 10, y: 10 },
        { at: 400, x: 30, y: 25 },
        { at: 600, x: 50, y: 40 },
    ],
    holds: [{ from: 200, to: 700 }],
    boxes: [
        { at: 400, rect: { x: 10, y: 10, width: 20, height: 15 } },
        { at: 600, rect: { x: 10, y: 10, width: 40, height: 30 } },
        { at: 700, rect: null },
    ],
    frameCount: 2,
    duration: DURATION,
    colors: {
        box: "gray",
        held: "blue",
    },
}

test("The pointer keeps its first and last places to the loop's ends", () => {
    assert.deepEqual(pointerKeyframes(DRAG.pointer, DURATION), [
        { at: 0, style: "transform: translate(10px, 10px)" },
        { at: 400, style: "transform: translate(30px, 25px)" },
        { at: 600, style: "transform: translate(50px, 40px)" },
        { at: 1000, style: "transform: translate(50px, 40px)" },
    ])
})

test("The button shows as held from the press to the release, and at no other time", () => {
    assert.deepEqual(heldKeyframes(DRAG.holds, DURATION), [
        { at: 0, style: "opacity: 0" },
        { at: 200, style: "opacity: 1" },
        { at: 700, style: "opacity: 0" },
        { at: 1000, style: "opacity: 0" },
    ])
})

test("The box appears where it first is, follows its samples, and stays whole until the release", () => {
    const first = "transform: translate(10px, 10px) scale(20, 15)"
    const last = "transform: translate(10px, 10px) scale(40, 30)"

    assert.deepEqual(boxKeyframes(DRAG.boxes, DURATION), [
        // Hidden in place, so it does not slide in from a corner
        { at: 0, style: `opacity: 0; ${first}` },
        { at: 400, style: `opacity: 0; ${first}` },
        { at: 400, style: `opacity: 1; ${first}` },
        { at: 600, style: `opacity: 1; ${last}` },
        { at: 700, style: `opacity: 1; ${last}` },
        { at: 700, style: `opacity: 0; ${last}` },
        { at: 1000, style: `opacity: 0; ${last}` },
    ])
})

test("Two keyframes of one moment stay two, so a jump does not become a fade", () => {
    const css = animation(
        "box",
        [
            { at: 0, style: "opacity: 0" },
            { at: 500, style: "opacity: 0" },
            { at: 500, style: "opacity: 1" },
            { at: 1000, style: "opacity: 1" },
        ],
        DURATION,
        "linear",
    )

    assert.match(css, /49\.999% { opacity: 0; } 50% { opacity: 1; }/)
    assert.match(css, /\.box { animation: box 1000ms linear infinite; }/)
})

test("Every animation of the layer lasts as long as the figure's loop", () => {
    const layer = overlay(DRAG)
    const lengths = [...layer.matchAll(/animation: [\w-]+ (\d+)ms/g)].map(
        ([, length]) => Number(length),
    )

    assert.equal(lengths.length, 4)
    assert.deepEqual([...new Set(lengths)], [DURATION])
})

test("With motion turned off, the last frame shows with the box that led to it", () => {
    const still = overlay(DRAG).match(
        /prefers-reduced-motion: reduce\) {(.*)}/,
    )[1]

    assert.match(still, /\.f-1 { opacity: 1; visibility: visible; }/)
    assert.match(
        still,
        /\.box { opacity: 1; transform: translate\(10px, 10px\) scale\(40, 30\); }/,
    )
    assert.match(still, /\.pointer { transform: translate\(50px, 40px\); }/)
})

test("A carried picture shows from lift to drop, and not with motion turned off", () => {
    const layer = overlay({
        ...DRAG,
        carried: [
            {
                picture: '<image href="photo"/>',
                places: [
                    { at: 400, rect: { x: 30, y: 25, width: 1, height: 1 } },
                    { at: 600, rect: { x: 50, y: 40, width: 1, height: 1 } },
                    { at: 700, rect: null },
                ],
            },
        ],
    })
    const lifted = "transform: translate(30px, 25px) scale(1, 1)"
    const dropped = "transform: translate(50px, 40px) scale(1, 1)"

    assert.ok(layer.includes('<g class="carried-0"><image href="photo"/></g>'))
    assert.ok(
        layer.includes(
            `39.999% { opacity: 0; ${lifted}; } 40% { opacity: 1; ${lifted}; } 60% { opacity: 1; ${dropped}; }`,
        ),
    )
    assert.ok(
        layer.includes(
            `69.999% { opacity: 1; ${dropped}; } 70% { opacity: 0; ${dropped}; }`,
        ),
    )
    assert.match(
        layer,
        /prefers-reduced-motion: reduce\) {.*\.carried-0 { animation: none; opacity: 0; }/,
    )
})

test("A scene with no drag has no box, and a pointer all the same", () => {
    const layer = overlay({
        ...DRAG,
        pointer: DRAG.pointer.slice(0, 1),
        holds: [],
        boxes: [],
    })

    assert.doesNotMatch(layer, /class="box"|NaN|undefined/)
    assert.match(layer, /class="pointer"/)
})
