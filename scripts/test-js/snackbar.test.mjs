/**
 * The snackbar's messages (`altitude/static/js/common/snackbar.js`): which one shows, for how long, and what an action
 * such as Undo does. Run by `make test-js`.
 */
import { beforeEach, test } from "node:test"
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

test("The second click of a double click leaves the next message's action alone", (t) => {
    const clock = mockClock(t)
    const ran = []
    const click = (detail) =>
        snackbar.act(snackbar.shown[0].id, { type: "click", detail })
    for (const name of ["Sam", "Pat"]) {
        showSuccessSnackBar(`${name} kept`, { label: "Undo", run: () => ran.push(name) })
    }
    // A press as soon as the message shows is taken for a stray one too
    clock.pass(1000)

    click(1)
    click(2)

    assert.deepEqual(ran, ["Sam"])
    assert.equal(shown(), "Pat kept")
})

test("A message with an action replaces an equal one, and its own action runs", () => {
    const ran = []
    showSuccessSnackBar("Kept as different", { label: "Undo", run: () => ran.push("first") })
    showSuccessSnackBar("Kept as different", { label: "Undo", run: () => ran.push("second") })

    assert.deepEqual(kept(), [["Kept as different", 1]])
    snackbar.act(snackbar.items[0].id)
    assert.deepEqual(ran, ["second"])
})

test("Messages take turns in the order they came, each for its full time", (t) => {
    const clock = mockClock(t)
    showSuccessSnackBar("People merged")
    showInfoSnackBar("Backup started")
    showSuccessSnackBar("Kept as different", undo)

    for (const [message, lifetime] of [
        ["People merged", 3000],
        ["Backup started", 6000],
        ["Kept as different", 10000],
    ]) {
        clock.pass(lifetime - 1)
        assert.equal(shown(), message)
        clock.pass(1)
    }
    assert.deepEqual(kept(), [])
})

test("A repeat is counted on the message it equals, which gets its full time again", (t) => {
    const clock = mockClock(t)
    showSuccessSnackBar("People merged")
    clock.pass(2000)
    showSuccessSnackBar("People merged")
    assert.deepEqual(kept(), [["People merged", 2]])

    clock.pass(2999)
    assert.equal(shown(), "People merged")
    clock.pass(1)
    assert.deepEqual(kept(), [])
})

test("An error shows first until dismissed, and the message it interrupted then gets the rest of its time", (t) => {
    const clock = mockClock(t)
    showSuccessSnackBar("People merged")
    clock.pass(1000)
    showErrorSnackBar("Error moving assets")
    showErrorSnackBar("Error moving folder")
    assert.equal(shown(), "Error moving assets")

    clock.pass(60000)
    snackbar.dismiss(snackbar.shown[0].id)
    assert.equal(shown(), "Error moving folder")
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
