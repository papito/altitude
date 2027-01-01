/**
 * What the Duplicates page sends for a set, and what it does with the sets that a read answers
 * (`altitude/static/js/alpine/components/duplicate-sets.js`). Run by `make test-js`.
 */
import { test } from "node:test"
import assert from "node:assert/strict"
import {
    choiceOf,
    landed,
    stayingIn,
    suggested,
} from "../../altitude/static/js/alpine/components/duplicate-sets.js"

/** A set of these copies, the largest first, each named with those that it matches: `{ A: "B C" }` */
const set = (matches, more = {}) => {
    const copies = Object.entries(matches).map(([id, others]) => ({
        id,
        matches: others.split(" "),
    }))
    return {
        copies,
        keepId: copies[0].id,
        isSelected: false,
        html: "",
        ...more,
    }
}
const pair = (one, other, more) => set({ [one]: other, [other]: one }, more)
const CHAIN = { A: "B", B: "A C", C: "B" }

test("Only the copies that match the kept one are sent to Trash, and the others stay", () => {
    for (const [keepId, trashIds, staying] of [
        ["A", ["B"], ["C"]],
        ["B", ["A", "C"], []],
        ["C", ["B"], ["A"]],
    ]) {
        const marked = set(CHAIN, { keepId })
        assert.deepEqual(choiceOf(marked), { keepId, trashIds })
        assert.deepEqual(stayingIn(marked), staying)
    }
    // Take all largest, where the user marked another
    assert.deepEqual(choiceOf(suggested(set(CHAIN, { keepId: "C" }))), {
        keepId: "A",
        trashIds: ["B"],
    })
})

test("A read of the whole list keeps the mark and the pick of a set that is the same, and of no other", () => {
    const same = pair("A", "B", { keepId: "B", isSelected: true })
    const dismissedInPart = set(
        { C: "D E", D: "C E", E: "C D" },
        { keepId: "E", isSelected: true, html: "former" },
    )
    const grown = pair("F", "G", { keepId: "G", isSelected: true })
    const gone = pair("H", "I", { isSelected: true })
    const now = [
        set({ F: "G J", G: "F", J: "F" }),
        set({ C: "D E", D: "C", E: "C" }, { html: "now" }),
        pair("A", "B"),
    ]

    const [first, second, third] = landed(
        [same, dismissedInPart, grown, gone],
        now,
        { isWhole: true },
    )

    assert.deepEqual(first, now[0])
    assert.deepEqual(second, { ...now[1], keepId: "E", isSelected: true })
    // The very set on show, so that its box stays in the page
    assert.equal(third, same)
})

test("A later page replaces every set on show that shares a photo with one of its sets", () => {
    const [untouched, one, other] = [
        pair("A", "B"),
        pair("C", "D"),
        pair("E", "F"),
    ]
    const joined = set({ C: "F", F: "C G", G: "F" })
    const added = pair("X", "Y")

    assert.deepEqual(
        landed([one, untouched, other], [joined, added], { isWhole: false }),
        [untouched, joined, added],
    )
})
