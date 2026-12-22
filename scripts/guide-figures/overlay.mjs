/**
 * The layer over a figure's captured frames: the pointer, the ring that says its button is held, and the selection box, moving as
 * the stage recorded them. Pure functions of the record, so `make test-js` covers them without a browser. All positions are the
 * figure's own pixels and all times milliseconds of its loop.
 *
 * Everything moves by CSS `transform` and `opacity` alone, which every browser animates inside an <img>. The layer's animations
 * last as long as the frames' and start with them, at the image's load, so the two keep together.
 */

const FADE_MS = 200

// An arrow whose tip is at 0,0
const ARROW = "M0 0V17.2L4.1 13.4L6.8 19.6L9.9 18.2L7.2 12.2H12.7Z"

/**
 * - `pointer`: `{ at, x, y }`, in the order of time
 * - `holds`: `{ from, to }`, when the button was held
 * - `boxes`: `{ at, rect }`, in the order of time, `rect` null from the moment the box goes
 * - `carried`: what the pointer drags, each `{ picture, places }`: its SVG, and where it is, in the form of `boxes` but with a
 *   `rect` one pixel in size
 * - `frameCount`: how many frames the figure has (the classes f-0, f-1, … of the composer)
 */
export function overlay({
    pointer,
    holds,
    boxes,
    carried = [],
    frameCount,
    duration,
    colors,
}) {
    const lastBox = boxes.findLast(({ rect }) => rect)?.rect
    const layers = []
    const styles = []
    const still = [
        ".f { animation: none; }",
        `.f-${frameCount - 1} { opacity: 1; visibility: visible; }`,
        ".pointer, .pointer-fade, .held, .box { animation: none; }",
        `.pointer { transform: ${translate(pointer.at(-1))}; }`,
    ]

    if (lastBox) {
        layers.push(
            `<rect class="box" width="1" height="1" fill="none" stroke="${colors.box}" vector-effect="non-scaling-stroke"/>`,
        )
        styles.push(
            animation("box", boxKeyframes(boxes, duration), duration, "linear"),
        )
        still.push(`.box { opacity: 1; transform: ${placed(lastBox)}; }`)
    }

    carried.forEach(({ picture, places }, index) => {
        const name = `carried-${index}`
        layers.push(`<g class="${name}">${picture}</g>`)
        styles.push(
            animation(name, boxKeyframes(places, duration), duration, "linear"),
        )
        // Dropped by the last frame
        still.push(`.${name} { animation: none; opacity: 0; }`)
    })

    layers.push(
        `<g class="pointer-fade"><g class="pointer"><circle class="held" r="13" fill="${colors.held}" fill-opacity="0.35" stroke="${colors.held}" stroke-width="1.5"/><path d="${ARROW}" fill="#000" stroke="#fff" stroke-width="1.4" stroke-linejoin="round"/></g></g>`,
    )
    styles.push(
        animation(
            "pointer",
            pointerKeyframes(pointer, duration),
            duration,
            "linear",
        ),
        animation("held", heldKeyframes(holds, duration), duration, "step-end"),
        // The pointer is back at its start when the loop begins again: it fades rather than jumps
        animation(
            "pointer-fade",
            [
                { at: 0, style: "opacity: 0" },
                { at: FADE_MS, style: "opacity: 1" },
                { at: duration - FADE_MS, style: "opacity: 1" },
                { at: duration, style: "opacity: 0" },
            ],
            duration,
            "linear",
        ),
    )

    return [
        '<g class="overlay">',
        "<style>",
        ...styles,
        // With motion turned off: how it ends, with the box that led to it
        `@media (prefers-reduced-motion: reduce) { ${still.join(" ")} }`,
        "</style>",
        ...layers,
        "</g>",
    ].join("\n")
}

export function pointerKeyframes(pointer, duration) {
    const keyframes = pointer.map((sample) => ({
        at: sample.at,
        style: `transform: ${translate(sample)}`,
    }))

    return held(keyframes, duration)
}

export function heldKeyframes(holds, duration) {
    const keyframes = [
        { at: 0, style: "opacity: 0" },
        ...holds.flatMap(({ from, to }) => [
            { at: from, style: "opacity: 1" },
            { at: to, style: "opacity: 0" },
        ]),
    ]

    return held(keyframes, duration)
}

/**
 * The box is a rectangle of one pixel, moved and scaled. It comes and goes at once, by two keyframes of one moment, which is what
 * the app does
 */
export function boxKeyframes(boxes, duration) {
    const keyframes = []
    let shown = null

    for (const { at, rect } of boxes) {
        if (rect) {
            if (!shown) {
                const hidden = `opacity: 0; transform: ${placed(rect)}`
                if (at > 0) {
                    keyframes.push({ at: 0, style: hidden })
                }
                keyframes.push({ at, style: hidden })
            }

            keyframes.push({
                at,
                style: `opacity: 1; transform: ${placed(rect)}`,
            })
        } else if (shown) {
            // It has not changed since its last sample
            keyframes.push(
                { at, style: `opacity: 1; transform: ${placed(shown)}` },
                { at, style: `opacity: 0; transform: ${placed(shown)}` },
            )
        }

        shown = rect
    }

    return held(keyframes, duration)
}

/** Keyframes that reach the loop's two ends, as they are at their own first and last */
function held(keyframes, duration) {
    const first = keyframes[0]
    const last = keyframes.at(-1)

    return [
        ...(first.at > 0 ? [{ ...first, at: 0 }] : []),
        ...keyframes,
        ...(last.at < duration ? [{ ...last, at: duration }] : []),
    ]
}

/**
 * One class's animation. Two keyframes of one moment are a jump: CSS would merge them into one, so the first is put a hair before
 * the second
 */
export function animation(name, keyframes, duration, timing) {
    const JUMP = 0.001
    const lines = keyframes.map(({ at, style }, index) => {
        const percent = (100 * at) / duration
        const isBeforeJump = keyframes[index + 1]?.at === at
        return `${round(isBeforeJump ? percent - JUMP : percent)}% { ${style}; }`
    })

    return `@keyframes ${name} { ${lines.join(" ")} }\n.${name} { animation: ${name} ${duration}ms ${timing} infinite; }`
}

function translate({ x, y }) {
    return `translate(${round(x)}px, ${round(y)}px)`
}

function placed({ x, y, width, height }) {
    return `${translate({ x, y })} scale(${round(width)}, ${round(height)})`
}

function round(number) {
    return Number(number.toFixed(3))
}
