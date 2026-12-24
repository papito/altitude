/**
 * What the page does as the progress feed tells of the Library's files (`altitude/static/js/listeners/library-files.js`):
 * the notice, and the images that did not load (`common/failed-images.js`). Run by `make test-js`.
 */
import { beforeEach, mock, test } from "node:test"
import assert from "node:assert/strict"

import { StandInElement, standInForBrowser } from "./stand-ins.mjs"

const FAILED = "data-app-image-failed"
const PAUSE_MS = 5000

mock.timers.enable({ apis: ["setTimeout"] })
const turn = () => new Promise(setImmediate)

class StandInImage extends StandInElement {
    tagName = "IMG"
    isConnected = true
    requests = 0

    constructor(url) {
        super()
        this.attributes.set("src", url)
    }

    setAttribute(name, value) {
        super.setAttribute(name, value)
        this.requests += name === "src" ? 1 : 0
    }

    removeAttribute(name) {
        this.attributes.delete(name)
    }

    hasAttribute(name) {
        return this.attributes.has(name)
    }

    toggleAttribute(name, isOn) {
        isOn ? this.attributes.set(name, "") : this.attributes.delete(name)
    }
}

let images
let notice
let asked
let shownAgain

standInForBrowser({
    page: {
        querySelectorAll: () =>
            images.filter((image) => image.hasAttribute(FAILED)),
        querySelector: () => notice,
    },
})
globalThis.htmx = { trigger: (_, event) => asked.push(event) }

const { markFailedImages } =
    await import("../../altitude/static/js/common/failed-images.js")
const { followFilesState, forgetFilesState } =
    await import("../../altitude/static/js/listeners/library-files.js")

markFailedImages()

/** The image's request ends, which the page hears on the document as well */
function settle(image, type) {
    const event = Object.defineProperty(new Event(type), "target", {
        value: image,
    })
    document.dispatchEvent(event)
    image.dispatchEvent(new Event(type))
}

const tell = (state) =>
    followFilesState(state, { showMediaAgain: () => shownAgain++ })
const requested = () => images.reduce((sum, { requests }) => sum + requests, 0)

/** Lets the pause after a failure pass */
function pause() {
    mock.timers.tick(PAUSE_MS)
    return turn()
}

function failedImages(count) {
    const failed = Array.from(
        { length: count },
        (_, i) => new StandInImage(`/content/r/library/preview/${i}`),
    )
    failed.forEach((image) => settle(image, "error"))
    return failed
}

beforeEach(() => {
    images = []
    asked = []
    shownAgain = 0
    const reason = { replaceChildren() {} }
    notice = { hidden: true, querySelector: () => reason }
    forgetFilesState()
    document.hidden = false
    mock.timers.tick(PAUSE_MS)
})

test("Only the Library's images are marked as failed, and one that loads after all loses its mark", () => {
    const [image] = failedImages(1)
    const glyph = new StandInImage("/static/images/a.svg")
    settle(glyph, "error")
    assert.deepEqual(
        [image, glyph].map((el) => el.hasAttribute(FAILED)),
        [true, false],
    )

    settle(image, "load")
    assert.equal(image.hasAttribute(FAILED), false)
})

test("Once the files can be reached, each failed image is requested once more, six at a time", async () => {
    images = failedImages(20)
    images[7].isConnected = false
    tell("unreachable")
    assert.equal(requested(), 0)

    tell("reachable")
    assert.equal(shownAgain, 1)
    for (const before of [6, 12, 18]) {
        await turn()
        // Without the one that has left the page
        assert.equal(requested(), before)
        // Half of them fail again, which is no reason to ask a third time
        const out = images.filter((image) => image.requests && !image.isSettled)
        out.forEach((image, i) => {
            image.isSettled = true
            settle(image, i % 2 ? "load" : "error")
        })
    }
    await turn()
    assert.equal(requested(), 19)
    assert.ok(images.every(({ requests }) => requests <= 1))
})

test("An image that fails while the files can be reached is requested once more, and a new connection does not ask again", async () => {
    tell("reachable")
    images = failedImages(1)
    await turn()
    assert.equal(requested(), 0)
    await pause()
    assert.equal(requested(), 1)

    settle(images[0], "error")
    await pause()
    for (let i = 0; i < 3; i++) {
        forgetFilesState()
        tell("reachable")
        await pause()
    }
    assert.equal(requested(), 1)

    // An outage is a reason to ask for it again
    tell("unreachable")
    tell("reachable")
    await turn()
    assert.equal(requested(), 2)
})

test("An outage that came and went unheard still ends with its images requested", async () => {
    const unheard = {
        "the connection is lost": () => forgetFilesState(),
        "the tab is hidden": () => (document.hidden = true),
    }
    for (const [why, begin] of Object.entries(unheard)) {
        tell("reachable")
        // Before the outage, and requested again in it
        images = failedImages(1)
        await pause()
        begin()
        settle(images[0], "error")
        images.push(...failedImages(1))
        await pause()
        assert.deepEqual([why, requested()], [why, 1])

        document.hidden = false
        forgetFilesState()
        tell("reachable")
        await turn()
        assert.deepEqual(
            [why, images.map(({ requests }) => requests)],
            [why, [2, 1]],
        )
        forgetFilesState()
    }
})

test("On the page of a Library on This server, no state requests or shows anything", async () => {
    notice = null
    images = failedImages(2)
    for (const state of ["reachable", "unreachable", "reachable"]) {
        forgetFilesState()
        tell(state)
        await pause()
    }
    assert.deepEqual([requested(), shownAgain, asked], [0, 0, []])
})

test("The notice shows in an outage alone, and asks for its reason once for each", () => {
    const cases = [
        ["not_checked", true, 0],
        ["reachable", true, 0],
        ["unreachable", false, 1],
        ["unreachable", false, 1],
        ["not_checked", true, 1],
        ["unreachable", false, 2],
        ["reachable", true, 2],
    ]
    for (const [state, isHidden, times] of cases) {
        tell(state)
        assert.deepEqual(
            [state, notice.hidden, asked.length],
            [state, isHidden, times],
        )
    }
})
