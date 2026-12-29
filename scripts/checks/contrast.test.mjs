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

const pairsOf = (path) =>
    Object.fromEntries(
        [
            ...read(path).matchAll(
                /--([\w-]+):\s*light-dark\((#\w+),\s*(#\w+)\);/g,
            ),
        ].map(([, name, light, dark]) => [name, { light, dark }]),
    )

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
        /\bcase \w+ extends Look\("([^"]+)"(, hasLightScheme = true)?\)/g,
    ),
].map(([, name, hasLightScheme]) => ({
    path: name === "default" ? CORE : `altitude/static/css/looks/${name}.css`,
    themes: hasLightScheme ? ["light", "dark"] : ["dark"],
}))

test("Text in a theme or semantic color reads at least 4.5:1 on the surfaces it is for, in every look", () => {
    assert.ok(looks.length > 1, "No looks in Look.scala")
    assert.deepEqual(
        looks
            .filter(({ themes }) => themes.length === 2)
            .map(({ path }) => path),
        [CORE],
        "The default look alone has a light theme: when another gets one, expect it here",
    )

    const unreadable = looks.flatMap(({ path, themes }) => {
        const pairs = { ...pairsOf(CORE), ...pairsOf(path) }
        return Object.entries(TEXT_ON).flatMap(([surface, texts]) =>
            texts.flatMap((text) =>
                themes.flatMap((theme) => {
                    const ratio = contrast(
                        pairs[text][theme],
                        pairs[surface][theme],
                    )
                    return ratio < READABLE
                        ? [
                              `${path}: --${text} on --${surface}, ${theme}: ${ratio.toFixed(2)}`,
                          ]
                        : []
                }),
            ),
        )
    })
    assert.deepEqual(unreadable, [])
})
