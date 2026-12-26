import {
    aspectRatio,
    clamp,
    fitMaxCentered,
    frameSize,
    isPortrait,
    outline,
    rectWithRatioAround,
    shrinkToValid,
    validRect,
    WHOLE_FRAME,
} from "./geometry.js"
import {
    defaults,
    MAX_CURVE_POINTS,
    MIN_CURVE_POINTS,
    MIN_CURVE_SPACING,
    normalize,
    normalizeCrop,
    SECTIONS,
} from "./recipe.js"

const CURVE_STEPS = 1000

export const CURVE_ADD_DISTANCE = 0.02

export const CURVE_REMOVE_MARGIN = 0.12

export const LEVEL_MIN_LENGTH = 12

const ROUNDING_INSET = 0.0001

function frameOf(recipe, upright) {
    return frameSize(upright.width, upright.height, recipe)
}

export function outlineIfKept(recipe, upright) {
    if (!recipe.keepInside) {
        return null
    }
    const { width, height } = frameOf(recipe, upright)
    return outline(width, height, recipe)
}

function isWholeFrame(rect) {
    return rect.x === 0 && rect.y === 0 && rect.w === 1 && rect.h === 1
}

export function storedCrop(rect, quad = null) {
    let crop = normalizeCrop(rect)
    if (quad && !validRect(crop, quad)) {
        crop = normalizeCrop({
            x: rect.x + ROUNDING_INSET,
            y: rect.y + ROUNDING_INSET,
            w: rect.w - 2 * ROUNDING_INSET,
            h: rect.h - 2 * ROUNDING_INSET,
        })
    }
    return isWholeFrame(crop) ? null : crop
}

export function cropRect(recipe) {
    return recipe.crop ?? WHOLE_FRAME
}

export function refit(recipe, upright) {
    const edit = normalize(recipe)
    const { width, height } = frameOf(edit, upright)
    const quad = outlineIfKept(edit, upright)
    const rect = edit.cropFitted
        ? fitMaxCentered(aspectRatio(edit, width, height), width, height, quad)
        : shrinkToValid(cropRect(edit), quad)
    return normalize({ ...edit, crop: storedCrop(rect, quad) })
}

export function withSlider(recipe, key, value, upright) {
    const edit = normalize({ ...normalize(recipe), [key]: value })
    return key === "straighten" ? refit(edit, upright) : edit
}

export function sliderDrag(start, key, upright) {
    const edit = normalize(start)
    return (value) => withSlider(edit, key, value, upright)
}

export function withCurve(recipe, points) {
    return normalize({ ...normalize(recipe), curve: points })
}

export function withAspect(recipe, aspect, upright) {
    const edit = normalize({ ...normalize(recipe), aspect })
    return reshapedToAspect(edit, upright)
}

function reshapedToAspect(edit, upright) {
    if (edit.cropFitted) {
        return refit(edit, upright)
    }
    const { width, height } = frameOf(edit, upright)
    const ratio = aspectRatio(edit, width, height)
    if (ratio === null) {
        return edit
    }
    const quad = outlineIfKept(edit, upright)
    const rect = rectWithRatioAround(cropRect(edit), ratio, width, height, quad)
    return normalize({ ...edit, crop: storedCrop(rect, quad) })
}

export function swappedOrientation(recipe, upright) {
    const base = normalize(recipe)
    const { width, height } = frameOf(base, upright)
    const edit = normalize({
        ...base,
        portrait: !isPortrait(base, width, height),
    })
    if (edit.aspect !== "free" || edit.cropFitted) {
        return reshapedToAspect(edit, upright)
    }

    const crop = cropRect(edit)
    const widthPx = crop.h * height
    const heightPx = crop.w * width
    const quad = outlineIfKept(edit, upright)
    const rect = rectWithRatioAround(
        { ...crop, w: widthPx / width, h: heightPx / height },
        widthPx / heightPx,
        width,
        height,
        quad,
    )
    return normalize({ ...edit, crop: storedCrop(rect, quad) })
}

export function rotated(recipe, direction, upright) {
    const edit = normalize(recipe)
    const oneFlip = edit.flipH !== edit.flipV
    const step = direction > 0 !== oneFlip ? 90 : 270
    const c = edit.crop
    const crop =
        c === null
            ? null
            : direction > 0
              ? { x: 1 - c.y - c.h, y: c.x, w: c.h, h: c.w }
              : { x: c.y, y: 1 - c.x - c.w, w: c.h, h: c.w }
    return refit(
        {
            ...edit,
            rotate: (edit.rotate + step) % 360,
            crop,
            portrait: edit.portrait === null ? null : !edit.portrait,
        },
        upright,
    )
}

export function flipped(recipe, axis, upright) {
    const edit = normalize(recipe)
    const c = edit.crop
    const changes =
        axis === "h"
            ? {
                  flipH: !edit.flipH,
                  crop: c && { ...c, x: 1 - c.x - c.w },
              }
            : {
                  flipV: !edit.flipV,
                  crop: c && { ...c, y: 1 - c.y - c.h },
              }
    return refit({ ...edit, ...changes, straighten: -edit.straighten }, upright)
}

export function withKeepInside(recipe, keepInside, upright) {
    return refit({ ...normalize(recipe), keepInside }, upright)
}

export function withCrop(recipe, rect, upright) {
    const edit = normalize(recipe)
    return normalize({
        ...edit,
        cropFitted: false,
        crop: storedCrop(rect, outlineIfKept(edit, upright)),
    })
}

export function resetSection(recipe, sectionId, upright) {
    const edit = normalize(recipe)
    const base = defaults()
    const section = SECTIONS.find((s) => s.id === sectionId)
    const reset = { ...edit }
    for (const key of section.keys) {
        reset[key] = base[key]
    }
    reset.keepInside = edit.keepInside
    return sectionId === "cropRotate" ? refit(reset, upright) : normalize(reset)
}

export function resetAll(recipe, upright) {
    return SECTIONS.reduce(
        (edit, section) => resetSection(edit, section.id, upright),
        normalize(recipe),
    )
}

export function levelStraighten(straighten, dx, dy) {
    if (Math.hypot(dx, dy) < LEVEL_MIN_LENGTH) {
        return null
    }
    let angle = (Math.atan2(dy, dx) * 180) / Math.PI
    if (angle > 90) {
        angle -= 180
    } else if (angle <= -90) {
        angle += 180
    }
    if (Math.abs(angle) > 45) {
        angle = angle > 0 ? angle - 90 : angle + 90
    }
    return clamp(straighten - angle, -45, 45)
}

export function draggedStraighten(startStraighten, center, from, to) {
    const before = Math.atan2(from.y - center.y, from.x - center.x)
    const after = Math.atan2(to.y - center.y, to.x - center.x)
    let delta = ((after - before) * 180) / Math.PI
    if (delta > 180) {
        delta -= 360
    } else if (delta < -180) {
        delta += 360
    }
    return clamp(startStraighten + delta, -45, 45)
}

function curveRounded(value) {
    return Math.round(value * CURVE_STEPS) / CURVE_STEPS
}

export function addCurvePoint(curve, x, y) {
    const px = curveRounded(clamp(x))
    const py = curveRounded(clamp(y))
    if (
        curve.length >= MAX_CURVE_POINTS ||
        curve.some(([cx]) => Math.abs(cx - px) < CURVE_ADD_DISTANCE)
    ) {
        return null
    }
    const points = [...curve.map((p) => [...p]), [px, py]].sort(
        (a, b) => a[0] - b[0],
    )
    return { curve: points, index: points.findIndex(([cx]) => cx === px) }
}

export function moveCurvePoint(curve, index, x, y) {
    const last = curve.length - 1
    const points = curve.map((p) => [...p])
    const ends = index === 0 || index === last
    const lo = index === 0 ? 0 : points[index - 1][0] + MIN_CURVE_SPACING
    const hi = index === last ? 1 : points[index + 1][0] - MIN_CURVE_SPACING
    points[index] = [
        ends ? points[index][0] : curveRounded(clamp(x, lo, hi)),
        curveRounded(clamp(y)),
    ]
    return points
}

export function isRemovableCurvePoint(curve, index) {
    return (
        index > 0 && index < curve.length - 1 && curve.length > MIN_CURVE_POINTS
    )
}

export function removeCurvePoint(curve, index) {
    return isRemovableCurvePoint(curve, index)
        ? curve.filter((_, i) => i !== index).map((p) => [...p])
        : curve.map((p) => [...p])
}

export function isOffCurveBox(x, y) {
    return (
        x < -CURVE_REMOVE_MARGIN ||
        x > 1 + CURVE_REMOVE_MARGIN ||
        y < -CURVE_REMOVE_MARGIN ||
        y > 1 + CURVE_REMOVE_MARGIN
    )
}

export function aspectLabel(aspect, portrait) {
    if (aspect === "original") {
        return "Original"
    }
    if (aspect === "free") {
        return "Free"
    }
    const [long, short] = aspect.split(":")
    return portrait ? `${short}:${long}` : `${long}:${short}`
}
