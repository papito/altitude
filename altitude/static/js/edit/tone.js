import { clamp } from "./geometry.js"

export const TABLE_SIZE = 4096

export const REFERENCE_LONG_EDGE = 3840

export const LUMA = Object.freeze([0.2126, 0.7152, 0.0722])

export function srgbToLinear(v) {
    return v <= 0.04045 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4)
}

export function linearToSrgb(l) {
    return l <= 0.0031308 ? 12.92 * l : 1.055 * Math.pow(l, 1 / 2.4) - 0.055
}

export function whiteBalanceGains(recipe) {
    const t = recipe.temperature / 100
    const tint = recipe.tint / 100
    const r = (1 + 0.28 * t) * (1 + 0.08 * tint)
    const g = 1 - 0.2 * tint
    const b = (1 - 0.28 * t) * (1 + 0.08 * tint)
    const luminance = LUMA[0] * r + LUMA[1] * g + LUMA[2] * b
    return [r / luminance, g / luminance, b / luminance]
}

export function smoothstep(t) {
    const x = clamp(t)
    return x * x * (3 - 2 * x)
}

export function tone(value, recipe) {
    const blackPoint = (-0.1 * recipe.blacks) / 100
    const whitePoint = 1 - (0.15 * recipe.whites) / 100
    let v = (value - blackPoint) / (whitePoint - blackPoint)

    const x = clamp(v)
    v += 0.95 * (recipe.shadows / 100) * x * (1 - x) * (1 - x)

    if (recipe.highlights < 0) {
        const u = Math.max(0, v - 0.45)
        const shoulder = v - u + u / (1 + 1.6 * u)
        v += (shoulder - v) * (-recipe.highlights / 100)
    } else if (recipe.highlights > 0) {
        v += 0.3 * (recipe.highlights / 100) * smoothstep((v - 0.35) / 0.65)
    }

    if (recipe.gamma !== 0 && v > 0) {
        v = Math.pow(v, 1 / Math.pow(2, recipe.gamma / 100))
    }

    if (recipe.contrast !== 0) {
        const c = recipe.contrast / 100
        const cx = clamp(v)
        const s =
            c > 0
                ? 0.5 - 0.5 * Math.cos(Math.PI * cx)
                : Math.acos(1 - 2 * cx) / Math.PI
        v = cx + 0.85 * Math.abs(c) * (s - cx)
    }

    return clamp(v)
}

export function createCurve(points) {
    const xs = points.map((p) => p[0])
    const ys = points.map((p) => p[1])
    const n = xs.length
    const secants = []
    for (let i = 0; i < n - 1; i++) {
        secants.push((ys[i + 1] - ys[i]) / Math.max(1e-6, xs[i + 1] - xs[i]))
    }
    const m = new Array(n)
    m[0] = secants[0]
    m[n - 1] = secants[n - 2]
    for (let i = 1; i < n - 1; i++) {
        m[i] =
            secants[i - 1] * secants[i] <= 0
                ? 0
                : (secants[i - 1] + secants[i]) / 2
    }
    for (let i = 0; i < n - 1; i++) {
        if (secants[i] === 0) {
            m[i] = 0
            m[i + 1] = 0
            continue
        }
        const alpha = m[i] / secants[i]
        const beta = m[i + 1] / secants[i]
        const s = alpha * alpha + beta * beta
        if (s > 9) {
            const t = 3 / Math.sqrt(s)
            m[i] = t * alpha * secants[i]
            m[i + 1] = t * beta * secants[i]
        }
    }

    return (x) => {
        if (x <= xs[0]) {
            return ys[0]
        }
        if (x >= xs[n - 1]) {
            return ys[n - 1]
        }
        let seg = 0
        while (seg < n - 2 && x > xs[seg + 1]) {
            seg++
        }
        const h = xs[seg + 1] - xs[seg]
        const t = (x - xs[seg]) / h
        const t2 = t * t
        const t3 = t2 * t
        return clamp(
            (2 * t3 - 3 * t2 + 1) * ys[seg] +
                (t3 - 2 * t2 + t) * h * m[seg] +
                (-2 * t3 + 3 * t2) * ys[seg + 1] +
                (t3 - t2) * h * m[seg + 1],
        )
    }
}

export function curveLut(points, size = 256) {
    const curve = createCurve(points)
    const lut = new Float32Array(size)
    for (let i = 0; i < size; i++) {
        lut[i] = curve(i / (size - 1))
    }
    return lut
}

export function channelValue(v, channel, recipe, curve = null) {
    const gain = whiteBalanceGains(recipe)[channel]
    const toned = tone(
        linearToSrgb(srgbToLinear(v) * gain * Math.pow(2, recipe.exposure)),
        recipe,
    )
    return (curve ?? createCurve(recipe.curve))(toned)
}

export function tables(recipe) {
    const curve = createCurve(recipe.curve)
    const gains = whiteBalanceGains(recipe)
    const exposure = Math.pow(2, recipe.exposure)
    return gains.map((gain) => {
        const table = new Float32Array(TABLE_SIZE)
        for (let i = 0; i < TABLE_SIZE; i++) {
            const linear = srgbToLinear(i / (TABLE_SIZE - 1)) * gain * exposure
            table[i] = curve(tone(linearToSrgb(linear), recipe))
        }
        return table
    })
}

export function tableTexels(recipe) {
    const [red, green, blue] = tables(recipe)
    const texels = new Float32Array(TABLE_SIZE * 4)
    for (let i = 0; i < TABLE_SIZE; i++) {
        texels[i * 4] = red[i]
        texels[i * 4 + 1] = green[i]
        texels[i * 4 + 2] = blue[i]
        texels[i * 4 + 3] = 1
    }
    return texels
}

export function lookup(table, v) {
    const f = clamp(v) * (TABLE_SIZE - 1)
    const i = Math.floor(f)
    return i >= TABLE_SIZE - 1
        ? table[TABLE_SIZE - 1]
        : table[i] + (table[i + 1] - table[i]) * (f - i)
}

export function saturate(r, g, b, recipe) {
    const y = LUMA[0] * r + LUMA[1] * g + LUMA[2] * b
    const chroma = Math.max(r, g, b) - Math.min(r, g, b)
    const vib = recipe.vibrance / 100
    const k =
        (1 + recipe.saturation / 100) *
        (1 + vib * (vib > 0 ? 1 - Math.min(1, 1.6 * chroma) : 1))
    return [y + (r - y) * k, y + (g - y) * k, y + (b - y) * k]
}

export function claritySigma(width, height) {
    return 0.015 * Math.min(width, height)
}

export function sharpenSigma(width, height) {
    return Math.max(0.4, (0.8 * Math.max(width, height)) / REFERENCE_LONG_EDGE)
}

export function grainCell(width, height) {
    return Math.max(1, rawGrainCell(width, height))
}

export function grainScale(width, height) {
    return Math.min(1, rawGrainCell(width, height))
}

function rawGrainCell(width, height) {
    return (1.75 * Math.max(width, height)) / REFERENCE_LONG_EDGE
}

export function gaussianHalfKernel(sigma) {
    // The size OpenCV picks for a float image: with another, the blur differs
    // from the server's
    const size = Math.round(sigma * 8 + 1) | 1
    const radius = (size - 1) / 2
    const weights = []
    let sum = 0
    for (let i = 0; i < size; i++) {
        const x = i - radius
        const t = Math.exp((-0.5 * x * x) / (sigma * sigma))
        weights.push(t)
        sum += t
    }
    return Float32Array.from(weights.slice(radius), (w) => w / sum)
}

export function vignetteWeight(x, y, width, height) {
    const dx = (x - width / 2) / (width / 2)
    const dy = (y - height / 2) / (height / 2)
    return smoothstep((Math.sqrt((dx * dx + dy * dy) / 2) - 0.39375) / 0.65625)
}

export function hash(x, y) {
    let h = (Math.imul(x, 374761393) + Math.imul(y, 668265263)) | 0
    h = Math.imul(h ^ (h >>> 13), 1274126177)
    return ((h ^ (h >>> 16)) >>> 0) / 4294967295
}

export function grainNoise(x, y, cell) {
    const gx = x / cell
    const gy = y / cell
    const x0 = Math.floor(gx)
    const y0 = Math.floor(gy)
    const fx = gx - x0
    const fy = gy - y0
    return (
        (hash(x0, y0) * (1 - fx) + hash(x0 + 1, y0) * fx) * (1 - fy) +
        (hash(x0, y0 + 1) * (1 - fx) + hash(x0 + 1, y0 + 1) * fx) * fy -
        0.5
    )
}
