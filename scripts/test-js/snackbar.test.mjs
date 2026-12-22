/**
 * The snackbar's messages with an action (`altitude/static/js/common/snackbar.js`), such as Undo. Run by `make test-js`.
 */
import { beforeEach, test } from "node:test"
import assert from "node:assert/strict"

import { standInForBrowser } from "./stand-ins.mjs"

standInForBrowser()
// Fades take no time, so a dismissed message is gone at once
globalThis.matchMedia = () => ({ matches: true })

const { Alpine } = await import("../../altitude/static/js/lib/alpine.esm.min.js")
const { Const } = await import("../../altitude/static/js/constants.js")
const { createSnackbarStore, showSuccessSnackBar } =
    await import("../../altitude/static/js/common/snackbar.js")

let snackbar

beforeEach(() => {
    Alpine.store(Const.state.snackbar, createSnackbarStore())
    snackbar = Alpine.store(Const.state.snackbar)
})

const shown = () => snackbar.items.map(({ message, count }) => [message, count])

test("A message's action runs once and dismisses it", () => {
    let runs = 0
    showSuccessSnackBar("Kept as different", { label: "Undo", run: () => runs++ })
    const [{ id }] = snackbar.items

    snackbar.act(id)
    snackbar.act(id)

    assert.equal(runs, 1)
    assert.deepEqual(shown(), [])
})

test("A message with an action replaces an equal one, and its own action runs", () => {
    const ran = []
    showSuccessSnackBar("Kept as different", { label: "Undo", run: () => ran.push("first") })
    showSuccessSnackBar("Kept as different", { label: "Undo", run: () => ran.push("second") })

    assert.deepEqual(shown(), [["Kept as different", 1]])
    snackbar.act(snackbar.items[0].id)
    assert.deepEqual(ran, ["second"])
})

test("A message without an action counts its repeats and goes after 3 seconds, and one with an action stays for 10", (t) => {
    t.mock.timers.enable({ apis: ["setTimeout"] })
    showSuccessSnackBar("People merged")
    showSuccessSnackBar("People merged")
    showSuccessSnackBar("Kept as different", { label: "Undo", run() {} })
    assert.deepEqual(shown(), [
        ["People merged", 2],
        ["Kept as different", 1],
    ])

    t.mock.timers.tick(3000)
    assert.deepEqual(shown(), [["Kept as different", 1]])
    t.mock.timers.tick(6999)
    assert.deepEqual(shown(), [["Kept as different", 1]])
    t.mock.timers.tick(1)
    assert.deepEqual(shown(), [])
})
