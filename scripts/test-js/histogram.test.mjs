/**
 * The Histogram's SVG paths drawn from bin arrays (`altitude/static/js/common/histogram.js`). Run by `make test-js`.
 */
import { test } from "node:test"
import assert from "node:assert/strict"

import {
    channelPaths,
    onSharedScale,
    percentLabel,
} from "../../altitude/static/js/common/histogram.js"

test("Each lane plots its own bins with square-root heights and fills to the baseline", () => {
    const paths = channelPaths({
        luminance: [0, 255, 51, 0],
        red: [63.75, 255, 0],
        green: new Uint8Array(64).fill(255),
        blue: [255],
    })
    assert.equal(paths.luminance.line, "M0,16L21.33,0L42.67,8.84L64,16")
    assert.equal(paths.red.line, "M0,8L32,0L64,16")
    assert.equal(paths.green.line.split("L").at(-1), "64,0")
    assert.equal(paths.blue.line, "M0,0")
    for (const { line, area } of Object.values(paths)) {
        assert.equal(area, `${line}L64,16H0Z`)
    }
})

test("An empty lane draws neither a line nor a fill", () => {
    const paths = channelPaths({ luminance: [], red: [], green: [], blue: [] })
    assert.deepEqual(paths.blue, { line: "", area: "" })
})

test("An exposure fraction is displayed as a percentage to one decimal, with missing values left blank", () => {
    assert.equal(percentLabel(0.142), "14.2%")
    assert.equal(percentLabel("0.08"), "8.0%")
    assert.equal(percentLabel(undefined), "")
    assert.equal(percentLabel(null), "")
})

test("Two Histograms share the taller one's scale and shrink the shorter one accordingly", () => {
    const bytes = Uint8Array.from([0, 128, 255])
    // A peak of 0.1 beside one of 0.2 halves the bin values before plotting
    assert.deepEqual([...onSharedScale(bytes, 0.1, [0.1, 0.2])], [0, 64, 128])
    assert.deepEqual([...onSharedScale(bytes, 0.2, [0.1, 0.2])], [0, 128, 255])
    // Alone, or beside an equal or unmeasured one, a Histogram is drawn as it is
    assert.equal(onSharedScale(bytes, 0.1, [0.1]), bytes)
    assert.equal(onSharedScale(bytes, 0.1, [0.1, 0.1]), bytes)
    assert.equal(onSharedScale(bytes, 0.1, []), bytes)
})
