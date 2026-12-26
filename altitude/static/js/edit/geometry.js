export const MIN_CROP = 0.01

const EPSILON = 1e-6

export const WHOLE_FRAME = Object.freeze({ x: 0, y: 0, w: 1, h: 1 })

export function clamp(value, min = 0, max = 1) {
    return value < min ? min : value > max ? max : value
}

export function cropOf(recipe) {
    return recipe.crop ?? WHOLE_FRAME
}

export function effectRegion(recipe, { width, height, wholeFrame = false }) {
    if (!wholeFrame) {
        return { x: 0, y: 0, width, height }
    }
    const crop = cropOf(recipe)
    const x = Math.min(width - 1, Math.round(crop.x * width))
    const y = Math.min(height - 1, Math.round(crop.y * height))
    return {
        x,
        y,
        width: Math.max(1, Math.min(width - x, Math.round(crop.w * width))),
        height: Math.max(1, Math.min(height - y, Math.round(crop.h * height))),
    }
}

export function frameSize(uprightWidth, uprightHeight, recipe) {
    return recipe.rotate === 90 || recipe.rotate === 270
        ? { width: uprightHeight, height: uprightWidth }
        : { width: uprightWidth, height: uprightHeight }
}

export function turn(x, y, uprightWidth, uprightHeight, recipe) {
    let tx = x
    let ty = y
    if (recipe.rotate === 90) {
        tx = uprightHeight - y
        ty = x
    } else if (recipe.rotate === 180) {
        tx = uprightWidth - x
        ty = uprightHeight - y
    } else if (recipe.rotate === 270) {
        tx = y
        ty = uprightWidth - x
    }
    const { width, height } = frameSize(uprightWidth, uprightHeight, recipe)
    return [recipe.flipH ? width - tx : tx, recipe.flipV ? height - ty : ty]
}

export function turnBack(x, y, uprightWidth, uprightHeight, recipe) {
    const { width, height } = frameSize(uprightWidth, uprightHeight, recipe)
    const tx = recipe.flipH ? width - x : x
    const ty = recipe.flipV ? height - y : y
    if (recipe.rotate === 90) {
        return [ty, uprightHeight - tx]
    }
    if (recipe.rotate === 180) {
        return [uprightWidth - tx, uprightHeight - ty]
    }
    if (recipe.rotate === 270) {
        return [uprightWidth - ty, tx]
    }
    return [tx, ty]
}

export function frameToUpright(uprightWidth, uprightHeight, recipe) {
    const [ox, oy] = turnBack(0, 0, uprightWidth, uprightHeight, recipe)
    const [xx, xy] = turnBack(1, 0, uprightWidth, uprightHeight, recipe)
    const [yx, yy] = turnBack(0, 1, uprightWidth, uprightHeight, recipe)
    return [
        (xx - ox) / uprightWidth,
        (yx - ox) / uprightWidth,
        ox / uprightWidth,
        (xy - oy) / uprightHeight,
        (yy - oy) / uprightHeight,
        oy / uprightHeight,
    ]
}

export function createWarp(width, height, recipe) {
    const s = Math.max(width, height) / 2
    const theta = (recipe.straighten * Math.PI) / 180
    const cos = Math.cos(theta)
    const sin = Math.sin(theta)

    function forward(x, y) {
        const ux = (x - width / 2) / s
        const uy = (y - height / 2) / s
        return [
            (cos * ux - sin * uy) * s + width / 2,
            (sin * ux + cos * uy) * s + height / 2,
        ]
    }

    function inverse(x, y) {
        const qx = (x - width / 2) / s
        const qy = (y - height / 2) / s
        return [
            (cos * qx + sin * qy) * s + width / 2,
            (-sin * qx + cos * qy) * s + height / 2,
        ]
    }

    function covers(x, y) {
        const [sx, sy] = inverse(x, y)
        return sx >= 0 && sx <= width && sy >= 0 && sy <= height
    }

    return {
        moves: recipe.straighten !== 0,
        forward,
        inverse,
        covers,
        cos,
        sin,
    }
}

export function warp(x, y, width, height, recipe) {
    return createWarp(width, height, recipe).forward(x, y)
}

export function unwarp(x, y, width, height, recipe) {
    return createWarp(width, height, recipe).inverse(x, y)
}

export function outline(width, height, recipe) {
    const { forward } = createWarp(width, height, recipe)
    return [
        [0, 0],
        [width, 0],
        [width, height],
        [0, height],
    ].map(([x, y]) => {
        const [wx, wy] = forward(x, y)
        return [wx / width, wy / height]
    })
}

export function insideQuad(quad, x, y) {
    let sign = 0
    for (let i = 0; i < 4; i++) {
        const [x1, y1] = quad[i]
        const [x2, y2] = quad[(i + 1) % 4]
        const cross = (x2 - x1) * (y - y1) - (y2 - y1) * (x - x1)
        if (Math.abs(cross) < 1e-9) {
            continue
        }
        const s = Math.sign(cross)
        if (sign === 0) {
            sign = s
        } else if (s !== sign) {
            return false
        }
    }
    return true
}

export function validRect(rect, quad = null) {
    if (rect.w < MIN_CROP || rect.h < MIN_CROP) {
        return false
    }
    if (
        rect.x < -EPSILON ||
        rect.y < -EPSILON ||
        rect.x + rect.w > 1 + EPSILON ||
        rect.y + rect.h > 1 + EPSILON
    ) {
        return false
    }
    if (!quad) {
        return true
    }
    return (
        insideQuad(quad, rect.x, rect.y) &&
        insideQuad(quad, rect.x + rect.w, rect.y) &&
        insideQuad(quad, rect.x + rect.w, rect.y + rect.h) &&
        insideQuad(quad, rect.x, rect.y + rect.h)
    )
}

function lerpRect(from, to, t) {
    return {
        x: from.x + (to.x - from.x) * t,
        y: from.y + (to.y - from.y) * t,
        w: from.w + (to.w - from.w) * t,
        h: from.h + (to.h - from.h) * t,
    }
}

export function limitTransition(from, to, quad = null) {
    if (validRect(to, quad)) {
        return to
    }
    if (!validRect(from, quad)) {
        return from
    }
    let lo = 0
    let hi = 1
    for (let i = 0; i < 14; i++) {
        const mid = (lo + hi) / 2
        if (validRect(lerpRect(from, to, mid), quad)) {
            lo = mid
        } else {
            hi = mid
        }
    }
    return lerpRect(from, to, lo)
}

function scaleAbout(rect, cx, cy, scale) {
    return {
        x: cx - (cx - rect.x) * scale,
        y: cy - (cy - rect.y) * scale,
        w: rect.w * scale,
        h: rect.h * scale,
    }
}

export function shrinkToValid(rect, quad = null) {
    if (validRect(rect, quad)) {
        return rect
    }
    let cx = rect.x + rect.w / 2
    let cy = rect.y + rect.h / 2
    if (!validRect(scaleAbout(rect, cx, cy, 0.02), quad)) {
        cx = 0.5
        cy = 0.5
    }
    const base = {
        x: cx - rect.w / 2,
        y: cy - rect.h / 2,
        w: rect.w,
        h: rect.h,
    }
    let lo = 0.01
    let hi = 1
    for (let i = 0; i < 18; i++) {
        const mid = (lo + hi) / 2
        if (validRect(scaleAbout(base, cx, cy, mid), quad)) {
            lo = mid
        } else {
            hi = mid
        }
    }
    return scaleAbout(base, cx, cy, lo)
}

export function isPortrait(recipe, width, height) {
    return recipe.portrait ?? height > width
}

export function aspectRatio(recipe, width, height) {
    if (recipe.aspect === "free") {
        return null
    }
    const portrait = isPortrait(recipe, width, height)
    if (recipe.aspect === "original") {
        const ratio = width / height
        return portrait !== height > width ? 1 / ratio : ratio
    }
    const [long, short] = recipe.aspect.split(":").map(Number)
    return portrait ? short / long : long / short
}

function fractionRatio(ratio, width, height) {
    return (ratio * height) / width
}

export function fitMaxCentered(ratio, width, height, quad = null) {
    const k = fractionRatio(ratio ?? width / height, width, height)
    let w = 1
    let h = 1 / k
    if (h > 1) {
        h = 1
        w = k
    }
    return shrinkToValid({ x: 0.5 - w / 2, y: 0.5 - h / 2, w, h }, quad)
}

export function rectWithRatioAround(rect, ratio, width, height, quad = null) {
    const cx = rect.x + rect.w / 2
    const cy = rect.y + rect.h / 2
    const area = rect.w * rect.h
    const k = fractionRatio(ratio, width, height)
    let w = Math.sqrt(area * k)
    let h = Math.sqrt(area / k)
    if (w > 1) {
        w = 1
        h = w / k
    }
    if (h > 1) {
        h = 1
        w = h * k
    }
    return shrinkToValid(
        {
            x: clamp(cx - w / 2, 0, 1 - w),
            y: clamp(cy - h / 2, 0, 1 - h),
            w,
            h,
        },
        quad,
    )
}

export function editedSize(uprightWidth, uprightHeight, recipe) {
    const frame = frameSize(uprightWidth, uprightHeight, recipe)
    if (!recipe.crop) {
        return frame
    }
    return {
        width: Math.max(1, Math.round(recipe.crop.w * frame.width)),
        height: Math.max(1, Math.round(recipe.crop.h * frame.height)),
    }
}

export function outputSize(editedWidth, editedHeight, longEdge = null) {
    const long = Math.max(editedWidth, editedHeight)
    if (longEdge === null || longEdge >= long) {
        return { width: editedWidth, height: editedHeight }
    }
    const short = Math.max(
        1,
        Math.round((Math.min(editedWidth, editedHeight) * longEdge) / long),
    )
    return editedWidth >= editedHeight
        ? { width: longEdge, height: short }
        : { width: short, height: longEdge }
}

export function mapBox(box, recipe, uprightWidth, uprightHeight) {
    const { width, height } = frameSize(uprightWidth, uprightHeight, recipe)
    const { forward } = createWarp(width, height, recipe)
    const crop = cropOf(recipe)

    function toEdited(x, y) {
        const [tx, ty] = turn(x, y, uprightWidth, uprightHeight, recipe)
        const [wx, wy] = forward(tx, ty)
        return [(wx / width - crop.x) / crop.w, (wy / height - crop.y) / crop.h]
    }

    const center = toEdited(box.x + box.width / 2, box.y + box.height / 2)
    if (center[0] < 0 || center[0] > 1 || center[1] < 0 || center[1] > 1) {
        return null
    }

    const corners = [
        toEdited(box.x, box.y),
        toEdited(box.x + box.width, box.y),
        toEdited(box.x + box.width, box.y + box.height),
        toEdited(box.x, box.y + box.height),
    ]
    const xs = corners.map(([x]) => clamp(x, 0, 1))
    const ys = corners.map(([, y]) => clamp(y, 0, 1))
    const left = Math.min(...xs)
    const top = Math.min(...ys)
    return {
        x: left,
        y: top,
        width: Math.max(...xs) - left,
        height: Math.max(...ys) - top,
    }
}
