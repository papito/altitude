/**
 * The snackbar's messages (`altitude/static/js/common/snackbar.js`): which one shows, for how long, and what an action
 * such as Undo does. Run by `make test-js`.
 */
import { afterEach, beforeEach, test } from "node:test"
import assert from "node:assert/strict"

import { standInForBrowser } from "./stand-ins.mjs"

standInForBrowser()
// With reduced motion a dismissed message is gone at once
let isMotionReduced
globalThis.matchMedia = () => ({ matches: isMotionReduced })
const FADE_MS = 150
globalThis.getComputedStyle = () => ({ getPropertyValue: () => `${FADE_MS}ms` })

const { Alpine } = await import("../../altitude/static/js/lib/alpine.esm.min.js")
const { Const } = await import("../../altitude/static/js/constants.js")
const {
    createSnackbarStore,
    showErrorSnackBar,
    showInfoSnackBar,
    showSuccessSnackBar,
    showWarningSnackBar,
} = await import("../../altitude/static/js/common/snackbar.js")

let snackbar

beforeEach(() => {
    isMotionReduced = true
    Alpine.store(Const.state.snackbar, createSnackbarStore())
    snackbar = Alpine.store(Const.state.snackbar)
})

// The module's timer outlives a test, and clearing it would break the next test's mocked clock
afterEach(() => snackbar.items.forEach(({ id }) => snackbar.dismiss(id)))

const kept = () => snackbar.items.map(({ message, count }) => [message, count])
const shown = () => snackbar.shown[0]?.message
const undo = { label: "Undo", run() {} }

/** `pass` moves both the timers and `performance.now()` */
function mockClock(t) {
    let now = 0
    t.mock.method(performance, "now", () => now)
    t.mock.timers.enable({ apis: ["setTimeout"] })
    return {
        pass(ms) {
            now += ms
            t.mock.timers.tick(ms)
        },
    }
}

for (const [type, show] of [
    ["success", showSuccessSnackBar],
    ["warning", showWarningSnackBar],
    ["error", showErrorSnackBar],
]) {
    test(`The action of a ${type} runs once and dismisses it`, () => {
        let runs = 0
        show("Kept as different", { label: "Undo", run: () => runs++ })
        const [{ id }] = snackbar.items

        snackbar.act(id)
        snackbar.act(id)

        assert.equal(runs, 1)
        assert.deepEqual(kept(), [])
    })
}

test("A press made for one message does not run the action of another that takes its place", (t) => {
    const clock = mockClock(t)
    const ran = []
    // As the box's `x-effect` does after every change
    const syncBox = () => snackbar.syncBox({ matches: () => true })
    const show = (name) => {
        showSuccessSnackBar(`${name} kept`, { label: "Undo", run: () => ran.push(name) })
        syncBox()
    }
    const click = (detail) => {
        snackbar.act(snackbar.shown[0].id, { type: "click", detail })
        syncBox()
    }
    show("Sam")
    clock.pass(1000)

    show("Pat")
    clock.pass(499)
    click(1)
    assert.deepEqual(ran, [])

    clock.pass(1)
    click(1)
    clock.pass(500)
    click(2)
    assert.deepEqual(ran, ["Pat"])
    assert.equal(shown(), "Sam kept")
})

test("Equal messages are counted together only without an Undo; each one with an Undo is kept with its own", () => {
    const ran = []
    for (const name of ["first", "second"]) {
        showSuccessSnackBar("Asset moved", { label: "Undo", run: () => ran.push(name) })
        showSuccessSnackBar("Asset moved")
    }
    assert.deepEqual(kept(), [["Asset moved", 1], ["Asset moved", 1], ["Asset moved", 2]])

    snackbar.dismiss(snackbar.shown[0].id)
    snackbar.act(snackbar.shown[0].id)
    snackbar.act(snackbar.shown[0].id)
    assert.deepEqual(ran, ["second", "first"])
})

test("The newest message shows first, and the one it interrupted then gets the rest of its time", (t) => {
    const clock = mockClock(t)
    showSuccessSnackBar("People merged")
    clock.pass(1000)
    showInfoSnackBar("Backup started")
    clock.pass(2000)
    showSuccessSnackBar("Kept as different", undo)

    for (const [message, timeLeft] of [
        ["Kept as different", 10000],
        ["Backup started", 4000],
        ["People merged", 2000],
    ]) {
        clock.pass(timeLeft - 1)
        assert.equal(shown(), message)
        clock.pass(1)
    }
    assert.deepEqual(kept(), [])
})

for (const [where, others] of [
    ["on show", []],
    ["behind a newer one", [["Backup started", 1]]],
]) {
    test(`A repeat of a message ${where} is counted with it, and shows first for its full time`, (t) => {
        const clock = mockClock(t)
        showSuccessSnackBar("People merged")
        clock.pass(2000)
        others.forEach(([message]) => showInfoSnackBar(message))
        showSuccessSnackBar("People merged")
        assert.deepEqual(kept(), [...others, ["People merged", 2]])

        clock.pass(2999)
        assert.equal(shown(), "People merged")
        clock.pass(1)
        assert.deepEqual(kept(), others)
    })
}

test("An error shows first until dismissed, and the message it interrupted then gets the rest of its time", (t) => {
    const clock = mockClock(t)
    showSuccessSnackBar("People merged")
    clock.pass(1000)
    showErrorSnackBar("Error moving assets")
    showErrorSnackBar("Error moving folder")
    showErrorSnackBar("Error moving assets")
    showInfoSnackBar("Backup started")
    assert.equal(shown(), "Error moving assets")

    clock.pass(60000)
    snackbar.dismiss(snackbar.shown[0].id)
    assert.equal(shown(), "Error moving folder")
    snackbar.dismiss(snackbar.shown[0].id)
    assert.equal(shown(), "Backup started")
    snackbar.dismiss(snackbar.shown[0].id)

    clock.pass(1999)
    assert.equal(shown(), "People merged")
    clock.pass(1)
    assert.deepEqual(kept(), [])
})

test("A message that arrives while the last one fades takes its place at once and has its full time", (t) => {
    isMotionReduced = false
    const clock = mockClock(t)
    showSuccessSnackBar("People merged")
    snackbar.dismiss(snackbar.shown[0].id)
    clock.pass(FADE_MS - 1)
    assert.deepEqual(kept(), [["People merged", 1]])

    showSuccessSnackBar("People merged")
    assert.deepEqual(kept(), [["People merged", 1]])
    clock.pass(2999)
    assert.equal(snackbar.shown[0].leaving, false)
    clock.pass(1)
    clock.pass(FADE_MS)
    assert.deepEqual(kept(), [])
})

for (const [what, hold, release] of [
    ["the pointer is on it", () => snackbar.pause("pointer"), () => snackbar.resume("pointer")],
    [
        "its list is open",
        () => snackbar.onListToggle({ newState: "open" }),
        () => snackbar.onListToggle({ newState: "closed" }),
    ],
]) {
    test(`A message's time pauses while ${what}`, (t) => {
        const clock = mockClock(t)
        showSuccessSnackBar("People merged")
        clock.pass(1000)
        hold()
        clock.pass(60000)
        assert.equal(shown(), "People merged")

        release()
        clock.pass(1999)
        assert.equal(shown(), "People merged")
        clock.pass(1)
        assert.deepEqual(kept(), [])
    })
}

test("Three errors and three other messages are kept, and a fourth drops the oldest of its kind", () => {
    for (const n of [1, 2, 3, 4]) {
        showErrorSnackBar(`Error ${n}`)
        showWarningSnackBar(`Warning ${n}`)
    }

    assert.deepEqual(
        snackbar.listed.map(({ message }) => message),
        ["Warning 4", "Error 4", "Warning 3", "Error 3", "Warning 2", "Error 2"],
    )
})
