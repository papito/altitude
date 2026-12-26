const FADE_MS = 200

const ARROW = "M0 0V17.2L4.1 13.4L6.8 19.6L9.9 18.2L7.2 12.2H12.7Z"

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
            // Scaled from one pixel: inside an <img>, only `transform` and
            // `opacity` animate in every browser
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
            keyframes.push(
                { at, style: `opacity: 1; transform: ${placed(shown)}` },
                { at, style: `opacity: 0; transform: ${placed(shown)}` },
            )
        }

        shown = rect
    }

    return held(keyframes, duration)
}

function held(keyframes, duration) {
    const first = keyframes[0]
    const last = keyframes.at(-1)

    return [
        ...(first.at > 0 ? [{ ...first, at: 0 }] : []),
        ...keyframes,
        ...(last.at < duration ? [{ ...last, at: duration }] : []),
    ]
}

export function animation(name, keyframes, duration, timing) {
    // CSS merges two keyframes of the same percentage into one, which would
    // turn a jump into a slow change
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
