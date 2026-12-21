/**
 * How a key press is read as the keys of a shortcut, written for people, and matched to the account's shortcuts
 * (`altitude/static/js/common/shortcut-keys.js`). Run by `make test-js`.
 */
import { test } from "node:test"
import assert from "node:assert/strict"

import {
    heldModifiersOf,
    keysOf,
    keysText,
    shortcutOf,
} from "../../altitude/static/js/common/shortcut-keys.js"

const press = (key, code, modifiers = {}) => ({
    key,
    code,
    ctrlKey: false,
    metaKey: false,
    altKey: false,
    shiftKey: false,
    getModifierState: (name) => name === "AltGraph" && Boolean(modifiers.altGraph),
    ...modifiers,
})
const keys = (key, code, modifiers) => keysOf(press(key, code, modifiers))

test("Letter shortcuts use the typed letter, or the key position on a layout using another script", () => {
    assert.equal(keys("a", "KeyA"), "a")
    assert.equal(keys("A", "KeyA"), "a") // Caps Lock
    // AZERTY types A where QWERTY has Q: the letter typed wins
    assert.equal(keys("a", "KeyQ"), "a")
    assert.equal(keys("q", "KeyA"), "q")
    // Russian: ф at A's place, к at R's, я at Z's; Greek ζ at Z's; Hebrew ר at R's
    assert.equal(keys("ф", "KeyA"), "a")
    assert.equal(keys("к", "KeyR"), "r")
    assert.equal(keys("я", "KeyZ"), "z")
    assert.equal(keys("ζ", "KeyZ"), "z")
    assert.equal(keys("ר", "KeyR"), "r")
    // A Latin layout's own punctuation at a letter's place (Dvorak's ' at Q, ; at Z) is not that letter
    assert.equal(keys("'", "KeyQ"), "'")
    assert.equal(keys(";", "KeyZ"), ";")
    // A Latin letter with a diacritic is itself: Turkish F types ı at R's place, which is no R
    assert.equal(keys("ı", "KeyR"), "ı")
    assert.equal(keys("é", "KeyE"), "é")
})

test("Modifiers follow a fixed order, Ctrl and Cmd are equivalent, and a modifier alone matches nothing", () => {
    assert.equal(keys("z", "KeyZ", { ctrlKey: true }), "mod z")
    assert.equal(keys("z", "KeyZ", { metaKey: true, shiftKey: true }), "mod shift z") // a Mac's Cmd+Shift+Z
    assert.equal(keys("Z", "KeyZ", { ctrlKey: true, shiftKey: true }), "mod shift z")
    assert.equal(keys("я", "KeyZ", { ctrlKey: true }), "mod z")
    assert.equal(keys("A", "KeyA", { shiftKey: true }), "shift a")
    assert.equal(keys("Enter", "Enter", { shiftKey: true }), "shift enter")
    for (const key of ["Shift", "Control", "Meta", "Alt", "AltGraph", "CapsLock"]) {
        assert.equal(keys(key, key), null)
    }
    assert.deepEqual(heldModifiersOf(press("Shift", "ShiftLeft", { shiftKey: true, metaKey: true })), ["mod", "shift"])
})

test("Alt uses a letter key's position, while AltGr uses the character it types", () => {
    assert.equal(keys("π", "KeyP", { altKey: true }), "alt p") // a Mac's Option+P
    assert.equal(keys("®", "KeyR", { altKey: true }), "alt r")
    assert.equal(keys("Dead", "KeyE", { altKey: true }), "alt e") // Option+E starts an accent
    assert.equal(keys("Dead", "Quote"), null)
    // Windows reports AltGr as Ctrl+Alt: German AltGr+ß types \
    assert.equal(keys("\\", "Minus", { ctrlKey: true, altKey: true, altGraph: true }), "\\")
})

test("Shift uses the key position for digits, the typed digit on AZERTY and the typed symbol for punctuation", () => {
    assert.equal(keys("!", "Digit1", { shiftKey: true }), "shift 1")
    assert.equal(keys("\"", "Digit2", { shiftKey: true }), "shift 2") // UK
    assert.equal(keys("+", "Digit1", { shiftKey: true }), "shift 1") // Swiss
    assert.equal(keys("1", "Digit1", { shiftKey: true }), "1") // AZERTY
    assert.equal(keys("&", "Digit1"), "&") // AZERTY, unshifted
    assert.equal(keys("1", "Numpad1"), "1")
    assert.equal(keys("+", "Equal", { shiftKey: true }), "+")
    assert.equal(keys("?", "Slash", { shiftKey: true }), "?")
    assert.equal(keys("+", "BracketRight"), "+") // German, unshifted
    assert.equal(keys("+", "NumpadAdd"), "+")
})

test("Other keys use their lowercase names", () => {
    assert.equal(keys(" ", "Space"), "space")
    assert.equal(keys("Enter", "Enter"), "enter")
    assert.equal(keys("ArrowRight", "ArrowRight"), "arrowright")
    assert.equal(keys("F5", "F5"), "f5")
    assert.equal(keys("-", "Minus"), "-")
    assert.equal(keys("Escape", "Escape"), "escape")
})

test("Shortcut labels use readable key names", () => {
    assert.equal(keysText("mod shift z"), "Ctrl/Cmd+Shift+Z")
    assert.equal(keysText("alt arrowleft"), "Alt+←")
    assert.equal(keysText("space"), "Space")
    assert.equal(keysText("\\"), "\\")
    assert.equal(keysText("f5"), "F5")
    assert.equal(keysText(""), "")
})

test("A keypress first matches its keys, then its typed symbol if Ctrl and Cmd are absent", () => {
    const bindings = {
        "show-original": ["\\"],
        "loupe-up": ["+", "="],
        "recycle-left": ["shift 1"],
        undo: ["mod z"],
        redo: ["mod shift z", "mod y"],
    }
    const ids = Object.keys(bindings)
    const of = (event) => shortcutOf(event, ids, bindings)

    assert.equal(of(press("z", "KeyZ", { metaKey: true })), "undo")
    assert.equal(of(press("y", "KeyY", { ctrlKey: true })), "redo")
    assert.equal(of(press("=", "Equal")), "loupe-up")
    // A layout that types \ with Shift and Option (a German Mac), or with AltGr on Windows
    assert.equal(of(press("\\", "Digit7", { shiftKey: true, altKey: true })), "show-original")
    assert.equal(of(press("\\", "Minus", { ctrlKey: true, altKey: true, altGraph: true })), "show-original")
    assert.equal(of(press("\\", "Backslash", { metaKey: true })), null)
    // On a Swiss board Shift+1 types "+": the digit with Shift wins
    assert.equal(of(press("+", "Digit1", { shiftKey: true })), "recycle-left")
    assert.equal(of(press("+", "BracketRight")), "loupe-up")
    assert.equal(of(press("Shift", "ShiftLeft", { shiftKey: true })), null)
    assert.equal(of(press("m", "KeyM")), null)
})
