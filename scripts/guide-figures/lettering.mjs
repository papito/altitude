/**
 * Words as outlines, for what the overlay writes: the fonts a figure embeds hold only the letters the page shows, and an <img> may
 * not count on the reader's.
 */
import { readFile } from "node:fs/promises"
import { createRequire } from "node:module"

import * as fontkit from "fontkit"
import wawoff2 from "wawoff2"

const require = createRequire(import.meta.url)

/** A font of @fontsource by its package's name, uncompressed */
export async function fontBytes(name, weight) {
    const compressed = await readFile(fontFile(name, weight))
    return Buffer.from(await wawoff2.decompress(compressed))
}

export function fontFile(name, weight) {
    return require.resolve(
        `@fontsource/${name}/files/${name}-latin-${weight}-normal.woff2`,
    )
}

/**
 * Inter in the given weights, as `(text, { size, weight }) => { width, path }`: the path's baseline starts at 0,0, with the font's
 * own kerning
 */
export async function interLettering(weights) {
    const fonts = new Map()
    for (const weight of weights) {
        fonts.set(weight, fontkit.create(await fontBytes("inter", weight)))
    }

    return (text, { size, weight }) => {
        const font = fonts.get(weight)
        const scale = size / font.unitsPerEm
        const { glyphs, positions } = font.layout(text)

        let x = 0
        const outlines = glyphs.map((glyph, index) => {
            if (glyph.id === 0) {
                throw new Error(
                    `Inter's Latin set does not have all of "${text}"`,
                )
            }

            const { xAdvance, xOffset, yOffset } = positions[index]
            // A font's y goes up, a picture's down
            const outline = glyph.path
                .scale(scale, -scale)
                .translate(x + xOffset * scale, -yOffset * scale)
                .toSVG()
            x += xAdvance * scale

            return outline
        })

        return { width: x, path: outlines.join("") }
    }
}
