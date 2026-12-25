/**
 * What the migration page makes of the statuses that its feed sends (`altitude/static/js/migration/status-view.js`): the time
 * left in a step, the steps in the moments between two of the server's messages, and what a failure left. Run by
 * `make test-js`.
 */
import { test } from "node:test"
import assert from "node:assert/strict"

import { viewOf } from "../../altitude/static/js/migration/status-view.js"

const NOW = Date.UTC(2026, 11, 24, 14, 12)
const secondsAgo = (seconds) => NOW - seconds * 1000

const step = (key, more = {}) => ({
    key,
    version: 3,
    message: { title: key, detail: null },
    state: "waiting",
    done: 0,
    total: null,
    started_at: null,
    ended_at: null,
    resumed_at: null,
    resumed_from: null,
    ...more,
})
const running = (more) => step("running", { state: "running", ...more })
const viewOfSteps = (state, ...steps) =>
    viewOf({ state, now: NOW, snapshot: null, steps })
const rowsOf = (view) => view.groups.flatMap((group) => group.steps)
const timeLeftIn = (more) =>
    rowsOf(viewOfSteps("running", running(more)))[0].timeLeft

test("The time left follows the speed of the step since it began or last resumed", () => {
    const begun = { started_at: secondsAgo(100), done: 1000 }
    const cases = {
        "at 10 items a second": [{ ...begun, total: 7000 }, "10 minutes"],
        "over an hour": [{ ...begun, total: 79_000 }, "2 hours 10 minutes"],
        "resumed, at 20 items a second": [
            {
                ...begun,
                total: 7000,
                resumed_at: secondsAgo(20),
                resumed_from: 600,
            },
            "5 minutes",
        ],
    }

    for (const [name, [more, left]] of Object.entries(cases)) {
        assert.match(timeLeftIn(more), new RegExp(`\\b${left}\\b`), name)
    }
})

test("The time left is hidden until the step has run for ten seconds and saved a batch", () => {
    const measured = { started_at: secondsAgo(10), done: 200, total: 9000 }
    assert.notEqual(timeLeftIn(measured), "")

    const cases = {
        "too early": { ...measured, started_at: secondsAgo(9) },
        "nothing saved": { ...measured, done: 0 },
        "nothing saved since the step resumed": {
            ...measured,
            started_at: secondsAgo(500),
            resumed_at: secondsAgo(60),
            resumed_from: 200,
        },
        "items not counted yet": { ...measured, done: 0, total: null },
    }
    for (const [name, more] of Object.entries(cases)) {
        assert.equal(timeLeftIn(more), "", name)
    }
})

test("The time left never reaches zero or goes negative while the step runs", () => {
    const begun = { started_at: secondsAgo(100), total: 1000 }
    // The step can find more items than it had counted
    const lefts = [990, 1000, 1200].map((done) =>
        timeLeftIn({ ...begun, done }),
    )

    assert.equal(new Set(lefts).size, 1)
    assert.match(lefts[0], /\S/)
    assert.doesNotMatch(lefts[0], /\d/)
})

test("The mark of each step fits the state of the upgrade, also between two steps", () => {
    const finished = step("finished", {
        state: "finished",
        started_at: secondsAgo(60),
        ended_at: secondsAgo(50),
    })
    const failed = step("failed", {
        state: "failed",
        started_at: secondsAgo(50),
    })
    const cases = {
        "between two steps": ["running", step("next"), "running"],
        "just before a failed step goes on": ["running", failed, "running"],
        "a failed step": ["failed", failed, "failed"],
        "a failure between two steps": ["failed", step("next"), "waiting"],
        "the app starts, and the last message was missed": [
            "starting",
            running({ started_at: secondsAgo(50) }),
            "finished",
        ],
    }

    for (const [name, [state, next, mark]] of Object.entries(cases)) {
        const rows = rowsOf(viewOfSteps(state, finished, next))
        assert.deepEqual(
            rows.map((row) => row.mark),
            ["finished", mark],
            name,
        )
    }
})

test("After a failure the page says that work is saved, or that nothing was changed, only if that is true", () => {
    const failedCopy = step("copy", { version: null, state: "failed" })
    const copy = step("copy", { version: null, state: "finished" })
    const failed = (done) => step("failed", { state: "failed", done, total: 9 })
    const cases = {
        "the copy failed": [[failedCopy, step("next")], false, true],
        "a step failed after the copy": [[copy, failed(0)], true, false],
        "no copy, and nothing saved": [[failed(0)], false, false],
        "no copy, and a batch saved": [[failed(2)], true, false],
        "the steps never came": [[], false, false],
    }

    for (const [name, [steps, isSaved, isUntouched]] of Object.entries(cases)) {
        const view = viewOfSteps("failed", ...steps)
        assert.equal(/\bsaved\b/.test(view.failure), isSaved, name)
        assert.equal(view.isUntouched, isUntouched, name)
    }
})
