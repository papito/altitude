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

test("Tree polling stops when there are no External folders, including after the last one disappears", () => {
    follower.follow(treeOf())
    pass(10 * LATER)
    assert.equal(reads, 0)

    follower.follow(treeOf("paused"))
    answer = treeOf()
    pass(10 * LATER)
    assert.equal(reads, 1)
})

test("A tree with External folders refreshes every minute, or every five seconds during a scan", () => {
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

test("After an action, the tree refreshes every five seconds for two minutes and then every minute", () => {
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

test("Detecting a tree change schedules an earlier refresh", () => {
    follower.follow(treeOf("paused"), { hasChanged: true })
    pass(SOON)
    assert.equal(reads, 1)
})

test("A hidden page stops polling and refreshes immediately when visible again", () => {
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

test("A failed refresh is retried after a minute", () => {
    follower.follow(treeOf("scanning"))
    follower.retry()
    pass(LATER - 1000)
    assert.equal(reads, 0)
    pass(1000)
    assert.equal(reads, 1)
})

test("A failed refresh is retried only while following a tree with an External folder", () => {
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

test("Stopping polling prevents future refreshes, including on visibility changes, until another request loads the tree", () => {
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
