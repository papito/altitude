/**
 * The Histogram's SVG paths drawn from bin arrays (`altitude/static/js/common/histogram.js`). Run by `make test-js`.
 */
import { test } from "node:test"
import assert from "node:assert/strict"

import {
    areaPath,
    binTop,
    channelPaths,
    linePath,
    NO_PATHS,
    onSharedScale,
    percentLabel,
    pointsOf,
} from "../../altitude/static/js/common/histogram.js"

test("Histogram bins reach the top at the highest byte value and the baseline at zero", () => {
    assert.equal(binTop(255), 0)
    assert.equal(binTop(0), 16)
    assert.equal(binTop(127.5), 8)
})

test("Each color channel forms a closed shape through one point per bin, and luminance forms an open line", () => {
    const bins = [0, 255, 51, 0]
    assert.equal(areaPath(bins), "M0,16L0,16L21.33,0L42.67,12.8L64,16L64,16Z")
    assert.equal(linePath(bins), "M0,16L21.33,0L42.67,12.8L64,16")
    const paths = channelPaths({
        luminance: bins,
        red: bins,
        green: bins,
        blue: bins,
    })
    assert.equal(paths.luminance, linePath(bins))
    assert.equal(paths.blue, areaPath(bins))
})

test("The points span the box whatever the number of bins, and a lone bin sits on its left edge", () => {
    assert.equal(pointsOf(new Uint8Array(64).fill(255)).split("L").at(-1), "64,0")
    assert.equal(pointsOf([255]), "0,0")
})

test("A missing Histogram produces an empty path for each channel", () => {
    assert.deepEqual(NO_PATHS, { luminance: "", red: "", green: "", blue: "" })
})

test("An exposure fraction is displayed as a percentage to one decimal, with missing values left blank", () => {
    assert.equal(percentLabel(0.142), "14.2%")
    assert.equal(percentLabel("0.08"), "8.0%")
    assert.equal(percentLabel(undefined), "")
    assert.equal(percentLabel(null), "")
})

test("Two Histograms share the taller one's scale and shrink the shorter one accordingly", () => {
    const bytes = Uint8Array.from([0, 128, 255])
    // A peak of 0.1 beside one of 0.2 is drawn at half its height
    assert.deepEqual([...onSharedScale(bytes, 0.1, [0.1, 0.2])], [0, 64, 128])
    assert.deepEqual([...onSharedScale(bytes, 0.2, [0.1, 0.2])], [0, 128, 255])
    // Alone, or beside an equal or unmeasured one, a Histogram is drawn as it is
    assert.equal(onSharedScale(bytes, 0.1, [0.1]), bytes)
    assert.equal(onSharedScale(bytes, 0.1, [0.1, 0.1]), bytes)
    assert.equal(onSharedScale(bytes, 0.1, []), bytes)
})
