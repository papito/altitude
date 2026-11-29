/**
 * How Curation names a key press and tells a double click's second click
 * (`altitude/static/js/alpine/components/curation-input.js`). Run by `make test-js`.
 */
import { test } from "node:test"
import assert from "node:assert/strict"

import { createRepeatedClickGuard, curationKeyOf } from "../../altitude/static/js/alpine/components/curation-input.js"

const press = (key, code, shiftKey = false) => curationKeyOf({ key, code, shiftKey })

test("A letter is the letter it types, and on another script's layout the letter of its place", () => {
    assert.equal(press("a", "KeyA"), "a")
    assert.equal(press("A", "KeyA"), "a") // Caps Lock
    // AZERTY types A where QWERTY has Q: the letter typed wins
    assert.equal(press("a", "KeyQ"), "a")
    assert.equal(press("q", "KeyA"), "q")
    // Russian: ф at A's place, к at R's, я at Z's, д at L's; Greek ζ at Z's; Hebrew ר at R's
    assert.equal(press("ф", "KeyA"), "a")
    assert.equal(press("к", "KeyR"), "r")
    assert.equal(press("я", "KeyZ"), "z")
    assert.equal(press("д", "KeyL"), "l")
    assert.equal(press("ζ", "KeyZ"), "z")
    assert.equal(press("ר", "KeyR"), "r")
    // A Latin layout's own punctuation at a letter's place (Dvorak's ' at Q, ; at Z) is not that letter
    assert.equal(press("'", "KeyQ"), "'")
    assert.equal(press(";", "KeyZ"), ";")
    // Greek and Hebrew type ASCII at Q's place, so Q is dead there
    assert.equal(press(";", "KeyQ"), ";")
    assert.equal(press("/", "KeyQ"), "/")
    // A Latin letter with a diacritic is itself: Turkish F types ı at R's place, which is no R
    assert.equal(press("ı", "KeyR"), "ı")
    assert.equal(press("é", "KeyE"), "é")
})

test("Shift+1 and Shift+2 recycle, AZERTY's shifted digit picks, and Shift with any other key is nothing", () => {
    assert.equal(press("!", "Digit1", true), "shift+1")
    assert.equal(press("@", "Digit2", true), "shift+2")
    assert.equal(press("\"", "Digit2", true), "shift+2") // UK
    assert.equal(press("1", "Digit1", true), "1") // AZERTY
    assert.equal(press("1", "Digit1"), "1")
    assert.equal(press("&", "Digit1"), "&") // AZERTY, unshifted
    assert.equal(press("1", "Numpad1"), "1")

    assert.equal(press("Enter", "Enter", true), null)
    assert.equal(press("A", "KeyA", true), null)
    assert.equal(press(" ", "Space", true), null)
    assert.equal(press("ArrowLeft", "ArrowLeft", true), null)
    // Shift types "+" on US and UK boards, and with the 1 key on Swiss boards, where it is the Loupe's and not the recycle
    // chord
    assert.equal(press("+", "Equal", true), "+")
    assert.equal(press("+", "Digit1", true), "+")
    assert.equal(press("+", "BracketRight"), "+") // German, unshifted
})

test("The other keys are their names, lowercased", () => {
    assert.equal(press("Enter", "Enter"), "enter")
    assert.equal(press(" ", "Space"), " ")
    assert.equal(press("ArrowRight", "ArrowRight"), "arrowright")
    assert.equal(press("=", "Equal"), "=")
    assert.equal(press("-", "Minus"), "-")
    assert.equal(press("+", "NumpadAdd"), "+")
    assert.equal(press("-", "NumpadSubtract"), "-")
    assert.equal(press("Home", "Home"), "home")
    assert.equal(press("End", "End"), "end")
})

test("A double click's later clicks are dropped only after a first click on a write, wherever they land", () => {
    const drops = createRepeatedClickGuard()
    const click = (detail, { onWrite = false, onButton = true } = {}) => drops({ detail, onWrite, onButton })

    // Recycle, then the next Bundle's Recycle or Exit, whatever took its place under the pointer
    assert.equal(click(1, { onWrite: true }), false)
    assert.equal(click(2, { onWrite: true }), true)
    assert.equal(click(3), true)
    // A later click that lands on no button (the stage, a gap) is let through
    assert.equal(click(1, { onWrite: true }), false)
    assert.equal(click(2, { onButton: false }), false)

    // Next, Previous, a Keep toggle, Details, Pin: each click of a quick run counts
    assert.equal(click(1), false)
    assert.equal(click(2), false)
    assert.equal(click(3, { onWrite: true }), false)

    // A key press on a button (no `detail`) starts no run
    assert.equal(click(1, { onWrite: true }), false)
    assert.equal(click(0, { onWrite: true }), false)
    assert.equal(click(2), false)
})
