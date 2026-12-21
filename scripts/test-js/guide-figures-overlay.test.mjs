/**
 * The layer over a guide figure (`scripts/guide-figures/overlay.mjs`): when the pointer's button shows as held, when the selection
 * box comes and goes, where the hint of a shortcut is and how it pulses, and that all of it loops with the figure's frames. Run by
 * `make test-js`.
 */
import { test } from "node:test"
import assert from "node:assert/strict"

import {
    animation,
    boxKeyframes,
    haloKeyframes,
    heldKeyframes,
    hintText,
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
        background: "white",
        box: "gray",
        held: "blue",
        hint: "magenta",
        text: "black",
        muted: "gray",
    },
}

// The drag with a shortcut under it. Every letter is 10 wide here, and its outline is its text
const HINTED = {
    ...DRAG,
    hint: { keys: ["Shift", "Click"], after: "to select one photo" },
    lettering: (text) => ({ width: 10 * text.length, path: text }),
    size: { width: 752, height: 640 },
}

const rectsOf = (markup) =>
    [...markup.matchAll(/<rect ([^>]*)\/>/g)].map(([, attributes]) =>
        Object.fromEntries(
            [...attributes.matchAll(/([\w-]+)="([^"]*)"/g)].map(
                ([, name, value]) => [
                    name,
                    Number.isNaN(Number(value)) ? value : Number(value),
                ],
            ),
        ),
    )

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

test("The hint's panel is centered, 16 pixels above the figure's bottom edge", () => {
    const panel = rectsOf(overlay(HINTED)).find(
        (rect) => rect["fill-opacity"] === 0.88,
    )

    assert.ok(Math.abs(panel.x - (752 - panel.x - panel.width)) < 0.01)
    assert.ok(Math.abs(640 - (panel.y + panel.height) - 16) < 0.01)
    assert.equal(panel.fill, "white")
})

test("The hint reads keys, plus sign and words, from the left with one gap between them", () => {
    const layer = overlay(HINTED)
    const line = layer.slice(layer.indexOf('<g class="hint">'))
    const outlines = [
        ...line.matchAll(/translate\(([\d.]+) [\d.]+\)" d="([^"]+)"/g),
    ].map(([, x, text]) => [text, Number(x)])

    // A key is its word and 12 on either side: 0 to 74, then 10, "+", 10, 104 to 178, and 10
    assert.deepEqual(outlines, [
        ["Shift", 12],
        ["+", 84],
        ["Click", 116],
        ["to select one photo", 188],
    ])
    assert.equal(
        hintText({ before: "Or", ...HINTED.hint }),
        "Or Shift + Click to select one photo",
    )
})

test("The halo takes a whole number of pulses to the loop, near three seconds each, and is out at both ends", () => {
    assert.deepEqual(haloKeyframes(6050), [
        { at: 0, style: "opacity: 0" },
        { at: 1512.5, style: "opacity: 0.7" },
        { at: 3025, style: "opacity: 0" },
        { at: 4537.5, style: "opacity: 0.7" },
        { at: 6050, style: "opacity: 0" },
    ])

    // A loop too short for one still has one
    assert.equal(haloKeyframes(1000).length, 3)
    assert.equal(haloKeyframes(9500).length, 7)
})

test("Each key has a halo, which animates by opacity alone and lasts as long as the loop", () => {
    const layer = overlay(HINTED)
    const halos = rectsOf(layer).filter((rect) => rect.class === "hint-halo")
    const keyframes = layer.match(/@keyframes hint-halo { (.*) }/)[1]

    assert.equal(halos.length, 2)
    assert.ok(halos.every(({ fill }) => fill === "magenta"))
    assert.doesNotMatch(keyframes.replaceAll(/opacity: [\d.]+/g, ""), /[a-z]/)
    assert.match(layer, /animation: hint-halo 1000ms ease-in-out infinite/)
})

test("With motion turned off, the hint shows and its halo does not", () => {
    const layer = overlay(HINTED)
    const still = layer.match(/prefers-reduced-motion: reduce\) {(.*)}/)[1]

    assert.match(still, /\.hint-halo { animation: none; }/)
    // What is left without the animation
    assert.ok(
        rectsOf(layer)
            .filter((rect) => rect.class === "hint-halo")
            .every(({ opacity }) => opacity === 0),
    )
})

test("A hint wider than the figure is refused, naming it", () => {
    assert.throws(
        () => overlay({ ...HINTED, size: { width: 300, height: 640 } }),
        /"Shift \+ Click to select one photo" is \d+ pixels wide, and the figure 300/,
    )
})

test("A figure with no hint has nothing of one", () => {
    assert.doesNotMatch(overlay(DRAG), /hint/)
})
