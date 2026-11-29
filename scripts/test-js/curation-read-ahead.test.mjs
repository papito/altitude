/**
 * Curation's read-ahead of the next set (`altitude/static/js/alpine/components/curation-read-ahead.js`): each set is read once,
 * and the loads of a set's opening frames run on once it is on show. Run by `make test-js`.
 */
import { test } from "node:test"
import assert from "node:assert/strict"

import { createReadAhead, stopImages } from "../../altitude/static/js/alpine/components/curation-read-ahead.js"

const LIFETIME_MS = 60_000

/**
 * A read-ahead over reads the test answers by hand, a clock it sets, and preloads that answer an image per set, `{ src }` as an
 * `Image` has it
 */
function setUp() {
    const reads = []
    const loads = []
    let time = 0
    const readAhead = createReadAhead({
        read: (sequenceId) =>
            new Promise((resolve, reject) => {
                reads.push({ sequenceId, resolve, reject })
            }),
        preload: (html) => {
            const image = { src: `original of ${html}` }
            loads.push(image)
            return [image]
        },
        lifetimeMs: LIFETIME_MS,
        now: () => time,
    })
    return {
        readAhead,
        reads,
        loads,
        advance: (ms) => {
            time += ms
        },
    }
}

// Lets the promise callbacks queued so far run
const settled = () => new Promise((resolve) => setImmediate(resolve))

test("A set read ahead is taken once, with the loads of its opening frames", async () => {
    const { readAhead, reads } = setUp()
    const started = readAhead.start("a")
    assert.equal(readAhead.holds("a"), true)
    reads[0].resolve("<set a>")
    await started

    const taken = await readAhead.take("a")
    assert.equal(taken.html, "<set a>")
    assert.deepEqual(taken.images, [{ src: "original of <set a>" }])
    assert.equal(await readAhead.take("a"), null)
    assert.equal(reads.length, 1)
})

test("A set taken from the read-ahead keeps its opening loads running when the next set is read ahead", async () => {
    const { readAhead, reads } = setUp()
    const first = readAhead.start("a")
    reads[0].resolve("<set a>")
    await first
    const { images } = await readAhead.take("a")

    // The walk shows `a` and reads the next row ahead at once, before `a`'s panes have bound their sources
    const second = readAhead.start("b")
    assert.equal(images[0].src, "original of <set a>")
    reads[1].resolve("<set b>")
    await second
    assert.equal(images[0].src, "original of <set a>")
})

test("A move that overtakes a read still on its way waits for it rather than read the set again", async () => {
    const { readAhead, reads } = setUp()
    const started = readAhead.start("a").catch(() => {})
    const taking = readAhead.take("a")
    reads[0].resolve("<set a>")

    const taken = await taking
    await started
    assert.equal(taken?.html, "<set a>")
    // The taker shows the set, whose panes load its frames: the read-ahead starts no loads of its own for it
    assert.deepEqual(taken.images, [])
    assert.equal(reads.length, 1)
})

test("A move overtaken while it waits for a read still on its way gives up at once, as its own read would", async () => {
    const { readAhead, reads } = setUp()
    const started = readAhead.start("a").catch(() => {})
    const move = new AbortController()
    const taking = readAhead.take("a", move.signal)

    // The later move aborts the overtaken one's signal; the read-ahead's own read never answers meanwhile
    move.abort()
    await assert.rejects(taking, { name: "AbortError" })
    assert.equal(reads.length, 1)

    reads[0].resolve("<set a>")
    await started
    assert.equal(readAhead.holds("a"), false)
})

test("A Sequence read ahead with too few frames left is taken as such, not read again", async () => {
    const { readAhead, reads } = setUp()
    const started = readAhead.start("a")
    reads[0].resolve(null)
    await started

    assert.deepEqual(await readAhead.take("a"), { html: null, images: [] })
    assert.equal(reads.length, 1)
})

test("A set read ahead longer ago than its lifetime is not taken, and its loads stop", async () => {
    const { readAhead, reads, loads, advance } = setUp()
    const started = readAhead.start("a")
    reads[0].resolve("<set a>")
    await started
    advance(LIFETIME_MS)

    assert.equal(await readAhead.take("a"), null)
    assert.equal(readAhead.holds("a"), false)
    assert.equal(loads[0].src, "")
})

test("Another row's set, a failed read and a forgotten one are not taken", async () => {
    const { readAhead, reads, loads } = setUp()
    const first = readAhead.start("a")
    reads[0].resolve("<set a>")
    await first
    assert.equal(await readAhead.take("b"), null)
    assert.equal(readAhead.holds("a"), true)

    const failing = readAhead.start("b")
    reads[1].reject(new Error("offline"))
    await assert.rejects(failing)
    assert.equal(await readAhead.take("b"), null)

    // A write to `c`'s Sequence while its read is on its way: the late answer is dropped, and starts no loads
    const late = readAhead.start("c")
    readAhead.forget("b")
    assert.equal(readAhead.holds("c"), true)
    readAhead.forget("c")
    reads[2].resolve("<set c>")
    await late
    await settled()
    assert.equal(loads.length, 1)
    assert.equal(await readAhead.take("c"), null)
})

test("Forgetting every set stops the loads of the one read ahead", async () => {
    const { readAhead, reads, loads } = setUp()
    const started = readAhead.start("a")
    reads[0].resolve("<set a>")
    await started

    // The loads are the read-ahead's own until a taker holds them
    readAhead.forget()
    assert.equal(loads[0].src, "")
    assert.equal(await readAhead.take("a"), null)
})

test("Stopping images empties their sources", () => {
    const images = [{ src: "one" }, { src: "two" }]
    stopImages(images)
    assert.deepEqual(images, [{ src: "" }, { src: "" }])
})
