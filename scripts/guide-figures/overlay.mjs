/**
 * The layer over a figure's captured frames: the pointer, the ring that says its button is held, and the selection box, moving as
 * the stage recorded them, and the hint of a keyboard shortcut. Pure functions of the record, so `make test-js` covers them
 * without a browser. All positions are the figure's own pixels and all times milliseconds of its loop.
 *
 * Everything moves by CSS `transform` and `opacity` alone, which every browser animates inside an <img>. The layer's animations
 * last as long as the frames' and start with them, at the image's load, so the two keep together.
 */

const FADE_MS = 200

// An arrow whose tip is at 0,0
const ARROW = "M0 0V17.2L4.1 13.4L6.8 19.6L9.9 18.2L7.2 12.2H12.7Z"

// The look of every figure's hint, tuned by eye: lengths in pixels, opacities from 0 to 1
const HINT = {
    size: 20,
    keyWeight: 600,
    wordWeight: 500,
    keyHeight: 35,
    keyPadding: 12,
    keyRadius: 5,
    keyTint: 0.18,
    gap: 10,
    panelPadding: { x: 18, y: 12.6 },
    panelRadius: 11,
    panelOpacity: 0.88,
    // From the figure's bottom edge
    panelMargin: 16,
    haloSpread: 5,
    haloOpacity: 0.7,
    // The pulse's, about: it takes a whole number to the loop, so it does not jump where the loop begins again
    beatMs: 3000,
}
export const HINT_WEIGHTS = [HINT.keyWeight, HINT.wordWeight]

/**
 * - `pointer`: `{ at, x, y }`, in the order of time
 * - `holds`: `{ from, to }`, when the button was held
 * - `boxes`: `{ at, rect }`, in the order of time, `rect` null from the moment the box goes
 * - `frameCount`: how many frames the figure has (the classes f-0, f-1, … of the composer)
 * - `hint`: the shortcut to show, `{ before, keys, after }`, where `keys` are pressed together and the words around them may be
 *   left out; none when undefined
 * - `lettering`: how the hint's words are drawn (lettering.mjs)
 * - `size`: the figure's, `{ width, height }`, which the hint is placed in
 */
export function overlay({
    pointer,
    holds,
    boxes,
    frameCount,
    hint,
    lettering,
    size,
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

    // Under the pointer and the box, which may cross it
    if (hint) {
        layers.push(hintMarkup({ hint, lettering, size, colors }))
        styles.push(
            animation(
                "hint-halo",
                haloKeyframes(duration),
                duration,
                "ease-in-out",
            ),
        )
        // The hint stays, and its halo is as it is without the animation: not there
        still.push(".hint-halo { animation: none; }")
    }

    if (lastBox) {
        layers.push(
            `<rect class="box" width="1" height="1" fill="none" stroke="${colors.box}" vector-effect="non-scaling-stroke"/>`,
        )
        styles.push(
            animation("box", boxKeyframes(boxes, duration), duration, "linear"),
        )
        still.push(`.box { opacity: 1; transform: ${placed(lastBox)}; }`)
    }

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

/** The hint as a reader of the figure's text has it */
export function hintText({ before, keys, after }) {
    return [before, keys.join(" + "), after].filter(Boolean).join(" ")
}

/** A panel near the figure's bottom edge, centered, with the keys and the words in one line */
function hintMarkup({ hint, lettering, size: figure, colors }) {
    const pieces = []
    let x = 0

    const word = (text) => {
        const { width, path } = lettering(text, {
            size: HINT.size,
            weight: HINT.wordWeight,
        })
        pieces.push(
            `<path transform="translate(${round(x)} ${baseline()})" d="${path}" fill="${colors.text}"/>`,
        )
        x += width
    }
    const key = (text) => {
        const sign = lettering(text, {
            size: HINT.size,
            weight: HINT.keyWeight,
        })
        const width = Math.max(sign.width + 2 * HINT.keyPadding, HINT.keyHeight)
        const box = (spread, look) =>
            rectangle(
                {
                    x: x - spread,
                    y: -HINT.keyHeight / 2 - spread,
                    width: width + 2 * spread,
                    height: HINT.keyHeight + 2 * spread,
                },
                HINT.keyRadius + spread,
                look,
            )

        pieces.push(
            box(
                HINT.haloSpread,
                `class="hint-halo" opacity="0" fill="${colors.hint}" filter="url(#hint-blur)"`,
            ),
            // The key is see-through, and its halo belongs around it alone
            box(0, `fill="${colors.background}"`),
            box(
                0,
                `fill="${colors.hint}" fill-opacity="${HINT.keyTint}" stroke="${colors.hint}"`,
            ),
            `<path transform="translate(${round(x + (width - sign.width) / 2)} ${baseline()})" d="${sign.path}" fill="${colors.text}"/>`,
        )
        x += width
    }

    const parts = [
        ...(hint.before ? [() => word(hint.before)] : []),
        ...hint.keys.flatMap((text, index) => [
            ...(index > 0 ? [() => word("+")] : []),
            () => key(text),
        ]),
        ...(hint.after ? [() => word(hint.after)] : []),
    ]
    parts.forEach((part, index) => {
        x += index > 0 ? HINT.gap : 0
        part()
    })

    const { x: paddingX, y: paddingY } = HINT.panelPadding
    const panel = {
        width: x + 2 * paddingX,
        height: HINT.keyHeight + 2 * paddingY,
    }
    const left = (figure.width - panel.width) / 2
    const top = figure.height - HINT.panelMargin - panel.height
    if (left < 0) {
        throw new Error(
            `The hint "${hintText(hint)}" is ${Math.ceil(panel.width)} pixels wide, and the figure ${figure.width}`,
        )
    }

    return [
        '<filter id="hint-blur" x="-50%" y="-50%" width="200%" height="200%"><feGaussianBlur stdDeviation="5"/></filter>',
        '<g class="hint">',
        rectangle(
            { x: left, y: top, ...panel },
            HINT.panelRadius,
            `fill="${colors.background}" fill-opacity="${HINT.panelOpacity}" stroke="${colors.muted}" stroke-opacity="0.4"`,
        ),
        `<g transform="translate(${round(left + paddingX)} ${round(top + panel.height / 2)})">`,
        ...pieces,
        "</g>",
        "</g>",
    ].join("\n")
}

export function haloKeyframes(duration) {
    const beats = Math.max(1, Math.round(duration / HINT.beatMs))
    const beat = duration / beats
    const low = "opacity: 0"

    return [
        { at: 0, style: low },
        ...Array.from({ length: beats }, (_, index) => [
            {
                at: (index + 0.5) * beat,
                style: `opacity: ${HINT.haloOpacity}`,
            },
            { at: (index + 1) * beat, style: low },
        ]).flat(),
    ]
}

/** What puts the letters' middle, half the capitals' height, on the line's */
function baseline() {
    return round(HINT.size * 0.36)
}

function rectangle({ x, y, width, height }, radius, look) {
    return `<rect x="${round(x)}" y="${round(y)}" width="${round(width)}" height="${round(height)}" rx="${radius}" ${look}/>`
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
