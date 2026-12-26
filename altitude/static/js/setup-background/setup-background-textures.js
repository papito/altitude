const TAU = 2 * Math.PI
const TILE = 128

function tilePattern(ctx, draw) {
    const tile = new OffscreenCanvas(TILE, TILE)
    draw(tile.getContext("2d"))
    return ctx.createPattern(tile, "repeat")
}

function fillCell(c, pattern, w, h) {
    c.fillStyle = pattern
    c.fillRect(0, 0, w, h)
}

function rules(c, step, offset, color, width, down = false) {
    c.strokeStyle = color
    c.lineWidth = width
    c.beginPath()
    for (let at = offset + 0.5; at < TILE; at += step) {
        if (down) {
            c.moveTo(at, 0)
            c.lineTo(at, TILE)
        } else {
            c.moveTo(0, at)
            c.lineTo(TILE, at)
        }
    }
    c.stroke()
}

function diagonals(c, step, color, width) {
    c.strokeStyle = color
    c.lineWidth = width
    c.beginPath()
    for (let k = -TILE; k < TILE; k += step) {
        c.moveTo(k, 0)
        c.lineTo(k + TILE, TILE)
    }
    c.stroke()
}

function dot(c, x, y, radius, color) {
    c.fillStyle = color
    c.beginPath()
    c.arc(x, y, radius, 0, TAU)
    c.fill()
}

function stripCrops(ctx, ink) {
    const bands = tilePattern(ctx, (c) => {
        c.fillStyle = ink.dark(0.1)
        for (let y = 0; y < TILE; y += 32) {
            c.fillRect(0, y, TILE, 16)
        }
    })
    const headland = ink.light(0.1)
    return {
        name: "strip crops",
        paint(c, w, h) {
            fillCell(c, bands, w, h)
            c.strokeStyle = headland
            c.lineWidth = 6
            c.strokeRect(3, 3, w - 6, h - 6)
        },
    }
}

function centrePivot(ink) {
    const corners = ink.dark(0.12)
    const circle = ink.light(0.05)
    const rings = ink.dark(0.1)
    const arm = ink.dark(0.3)
    return {
        name: "centre pivot",
        paint(c, w, h, seed) {
            const cx = w / 2
            const cy = h / 2
            const radius = Math.min(w, h) * 0.47
            c.fillStyle = corners
            c.beginPath()
            c.rect(0, 0, w, h)
            c.moveTo(cx + radius, cy)
            c.arc(cx, cy, radius, 0, TAU)
            c.fill("evenodd")
            c.fillStyle = circle
            c.beginPath()
            c.arc(cx, cy, radius, 0, TAU)
            c.fill()
            c.strokeStyle = rings
            c.lineWidth = 1
            c.beginPath()
            for (let r = 8; r < radius; r += 8) {
                c.moveTo(cx + r, cy)
                c.arc(cx, cy, r, 0, TAU)
            }
            c.stroke()
            const angle = seed % TAU
            c.strokeStyle = arm
            c.lineWidth = 2
            c.beginPath()
            c.moveTo(cx, cy)
            c.lineTo(
                cx + radius * Math.cos(angle),
                cy + radius * Math.sin(angle),
            )
            c.stroke()
        },
    }
}

export function buildFieldTextures(ctx, ink) {
    const tiled = (name, draw) => {
        const pattern = tilePattern(ctx, draw)
        return { name, paint: (c, w, h) => fillCell(c, pattern, w, h) }
    }
    return [
        tiled("furrows across", (c) => {
            rules(c, 8, 0, ink.dark(0.16), 1)
            rules(c, 8, 4, ink.light(0.08), 1)
        }),
        tiled("furrows down", (c) => {
            rules(c, 8, 0, ink.dark(0.16), 1, true)
            rules(c, 8, 4, ink.light(0.08), 1, true)
        }),
        tiled("furrows diagonal", (c) => diagonals(c, 8, ink.dark(0.14), 1)),
        tiled("crop rows", (c) => {
            for (let y = 4; y < TILE; y += 8) {
                for (let x = 2; x < TILE; x += 4) {
                    dot(c, x, y, 1, ink.dark(0.2))
                }
            }
        }),
        tiled("tramlines", (c) => {
            rules(c, 4, 0, ink.dark(0.06), 1, true)
            rules(c, 64, 20, ink.dark(0.22), 1, true)
            rules(c, 64, 23, ink.dark(0.22), 1, true)
        }),
        stripCrops(ctx, ink),
        tiled("orchard", (c) => {
            for (let y = 8; y < TILE; y += 16) {
                for (let x = 8; x < TILE; x += 16) {
                    dot(c, x - 2, y + 2, 3, ink.dark(0.15))
                    dot(c, x, y, 3, ink.dark(0.3))
                }
            }
        }),
        tiled("pasture", (c) => {
            for (let i = 0; i < 24; i++) {
                const x = Math.random() * TILE
                const y = Math.random() * TILE
                const rx = 10 + Math.random() * 18
                const ry = 10 + Math.random() * 18
                c.fillStyle = i % 2 ? ink.dark(0.07) : ink.light(0.07)
                for (const dx of [-TILE, 0, TILE]) {
                    for (const dy of [-TILE, 0, TILE]) {
                        c.beginPath()
                        c.ellipse(x + dx, y + dy, rx, ry, 0, 0, TAU)
                        c.fill()
                    }
                }
            }
        }),
        tiled("contours", (c) => {
            c.strokeStyle = ink.dark(0.14)
            c.lineWidth = 1.5
            c.beginPath()
            for (let y = 0; y < TILE; y += 16) {
                c.moveTo(0, y)
                for (let x = 1; x <= TILE; x++) {
                    c.lineTo(x, y + 3 * Math.sin((TAU * x) / 64))
                }
            }
            c.stroke()
        }),
        centrePivot(ink),
    ]
}
