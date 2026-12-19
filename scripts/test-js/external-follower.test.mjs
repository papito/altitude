/**
 * When the folder tree is read again while it has an External folder (`js/common/external-follower.js`): often while one scans and
 * after a change, now and then otherwise, never without one, and never for a page that nobody sees. The time is the suite's. Run
 * by `make test-js`.
 */
import { beforeEach, mock, test } from "node:test"
import assert from "node:assert/strict"

globalThis.document = Object.assign(new EventTarget(), { hidden: false })
const { createExternalFollower } =
    await import("../../altitude/static/js/common/external-follower.js")

const SOON = 5_000
const LATER = 60_000

let reads
let follower
let answer

const treeOf = (...statuses) => ({
    children: [
        { id: "own" },
        ...statuses.map((externalFolderStatus) => ({ externalFolderStatus })),
    ],
})

/** Lets the time pass in steps of a second, so that each read's answer sets the next one's time */
function pass(ms) {
    for (let passed = 0; passed < ms; passed += 1000) {
        mock.timers.tick(1000)
    }
}

beforeEach(() => {
    mock.timers.reset()
    mock.timers.enable({ apis: ["setTimeout", "Date"], now: 1_000_000 })
    document.hidden = false
    reads = 0
    answer = treeOf("available")
    follower = createExternalFollower({
        read: () => {
            reads++
            follower.follow(answer)
        },
    })
})

test("A tree with no External folder is never read again, and one that has lost its last is not either", () => {
    follower.follow(treeOf())
    pass(10 * LATER)
    assert.equal(reads, 0)

    follower.follow(treeOf("paused"))
    answer = treeOf()
    pass(10 * LATER)
    assert.equal(reads, 1)
})

test("One with an External folder is read once a minute, and every 5 seconds while one of them scans", () => {
    follower.follow(treeOf("available", "unavailable"))
    pass(LATER - 1000)
    assert.equal(reads, 0)
    pass(1000)
    assert.equal(reads, 1)

    answer = treeOf("available", "scanning")
    pass(LATER)
    assert.equal(reads, 2)
    pass(3 * SOON)
    assert.equal(reads, 5)

    answer = treeOf("available")
    pass(SOON)
    assert.equal(reads, 6)
    pass(LATER - 1000)
    assert.equal(reads, 6)
})

test("After an action it is read every 5 seconds for 2 minutes, as the scans that follow go on, and then once a minute", () => {
    follower.follow(treeOf("available"))
    follower.expectChanges()
    follower.follow(treeOf("available"))
    pass(120_000)
    assert.equal(reads, 24)
    pass(LATER - 1000)
    assert.equal(reads, 24)
    pass(1000)
    assert.equal(reads, 25)
})

test("A change that a read finds has it read soon again", () => {
    follower.follow(treeOf("paused"), { hasChanged: true })
    pass(SOON)
    assert.equal(reads, 1)
})

test("A hidden page asks for nothing, and once it is on show it catches up at once", () => {
    follower.follow(treeOf("scanning"))
    document.hidden = true
    pass(10 * LATER)
    assert.equal(reads, 0)

    document.dispatchEvent(new Event("visibilitychange"))
    assert.equal(reads, 0)
    document.hidden = false
    document.dispatchEvent(new Event("visibilitychange"))
    assert.equal(reads, 1)
    document.dispatchEvent(new Event("visibilitychange"))
    assert.equal(reads, 1)
})

test("A read that failed is tried again a minute later", () => {
    follower.follow(treeOf("scanning"))
    follower.retry()
    pass(LATER - 1000)
    assert.equal(reads, 0)
    pass(1000)
    assert.equal(reads, 1)
})

test("A read that failed is tried again only while a tree with an External folder is followed", () => {
    // Before any tree was read, after one with none, and after it was told to stop
    follower.retry()
    follower.follow(treeOf())
    follower.retry()
    follower.follow(treeOf("scanning"))
    follower.stop()
    follower.retry()
    pass(10 * LATER)
    assert.equal(reads, 0)
})

test("Once it was told to stop it reads nothing, on show again or not, until a tree is read another way", () => {
    follower.follow(treeOf("scanning"))
    follower.stop()
    pass(10 * LATER)
    document.hidden = true
    document.hidden = false
    document.dispatchEvent(new Event("visibilitychange"))
    assert.equal(reads, 0)

    follower.follow(treeOf("scanning"))
    pass(SOON)
    assert.equal(reads, 1)
})
