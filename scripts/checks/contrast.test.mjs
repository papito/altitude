import { test } from "node:test"
import assert from "node:assert/strict"

import { read } from "./sources.mjs"

const READABLE = 4.5
const TEXT_ON = {
    "theme-neutral-2": [
        "theme-neutral-3",
        "theme-neutral-4",
        "theme-primary-text",
        "theme-accent",
        "success-color",
        "warning-color",
        "error-color",
        "info-color",
    ],
    "theme-secondary": [
        "theme-neutral-3",
        "theme-neutral-4",
        "theme-primary-text",
    ],
    "theme-accent": ["theme-on-accent"],
}

const CORE = "altitude/static/css/core.css"

const colorsOf = (path, pattern) =>
    Object.fromEntries(
        [...read(path).matchAll(pattern)].map(([, name, color]) => [
            name,
            color,
        ]),
    )

const LIGHT = colorsOf(CORE, /--([\w-]+):\s*light-dark\((#\w+),\s*#\w+\);/g)
const DARK = colorsOf(CORE, /--([\w-]+):\s*light-dark\(#\w+,\s*(#\w+)\);/g)

function luminance(hex) {
    const digits = hex.length === 4 ? hex.replace(/\w/g, "$&$&") : hex
    const [r, g, b] = [1, 3, 5].map((at) => {
        const channel = parseInt(digits.slice(at, at + 2), 16) / 255
        return channel <= 0.04045
            ? channel / 12.92
            : ((channel + 0.055) / 1.055) ** 2.4
    })
    return 0.2126 * r + 0.7152 * g + 0.0722 * b
}

function contrast(a, b) {
    const [dark, light] = [luminance(a), luminance(b)].sort((x, y) => x - y)
    return (light + 0.05) / (dark + 0.05)
}

const looks = [
    ...read("altitude/src/altitude/core/Look.scala").matchAll(
        /\bcase \w+ extends Look\("([^"]+)"\)/g,
    ),
]
    .map(([, name]) => name)
    .filter((name) => name !== "default")

const themes = {
    "default, light": LIGHT,
    "default, dark": DARK,
    ...Object.fromEntries(
        looks.map((name) => [
            `${name}, dark`,
            {
                ...DARK,
                ...colorsOf(
                    `altitude/static/css/looks/${name}.css`,
                    /--([\w-]+):\s*(#\w+);/g,
                ),
            },
        ]),
    ),
}

test("Text in a theme or semantic color reads at least 4.5:1 on the surfaces it is for, in every look", () => {
    assert.ok(looks.length > 0, "No looks in Look.scala")

    const unreadable = Object.entries(themes).flatMap(([theme, colors]) =>
        Object.entries(TEXT_ON).flatMap(([surface, texts]) =>
            texts.flatMap((text) => {
                const ratio = contrast(colors[text], colors[surface])
                return ratio < READABLE
                    ? [
                          `${theme}: --${text} on --${surface}: ${ratio.toFixed(2)}`,
                      ]
                    : []
            }),
        ),
    )
    assert.deepEqual(unreadable, [])
})
