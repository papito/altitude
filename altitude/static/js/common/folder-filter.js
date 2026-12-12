import { partialMatchKey } from "./name-key.js"

/**
 * Which folders of a tree a typed text shows. It reads no DOM, so the tests run it under Node.
 *
 * `folders` is the whole tree, each folder after the one above it, the root folder first: `{ id, name, parentId }`. Their names
 * are folded here, once. The function answered is called with each change of the text and the IDs of the kept folders, those never
 * left out of sight. It answers null for a text that is blank once folded, which is no filter, and otherwise:
 *
 * - `matches`: a Map, in the tree's order, from the ID of each folder whose own name contains the text to the part of the name
 *   that matched, `{ start, end }` as `String.slice` takes them.
 * - `shown`: the IDs of the folders on show: the matches, the kept ones and every folder above either, always the root folder.
 * - `opened`: the IDs of those above a match or a kept folder, the branches to open. A match is not opened for being one.
 * - `whole`: the IDs of the matches, the kept folders and all that is inside one, at any depth, on show or not.
 *
 * Opened by the filter, a branch lists its folders in `shown` alone, also where it is a match with another one inside it. Opened
 * by the user, a branch in `whole` lists every folder it holds, and any other still those in `shown`. The folders listed so are
 * in `whole` themselves, so each opens the same way, and no branch on show opens onto nothing.
 *
 * The root folder is neither a match nor kept: it is on show whatever is typed, its "/" is the tree's way to write it and not a
 * name, and everything being inside it, every branch would be in `whole`. A typed "/" finds the folders with one in their name.
 */
export function createFolderFilter(folders) {
    const [root, ...others] = folders.map(({ id, name, parentId }) => ({
        id,
        name,
        parentId,
        key: partialMatchKey(name),
    }))
    const upwards = others.toReversed()

    return (text, keptIds) => {
        const typed = partialMatchKey(text)
        if (typed === "") {
            return null
        }

        const kept = new Set(keptIds)
        const matches = new Map()
        const whole = new Set()
        for (const { id, name, parentId, key } of others) {
            if (key.includes(typed)) {
                matches.set(id, matchedPart(name, typed))
            }
            if (matches.has(id) || kept.has(id) || whole.has(parentId)) {
                whole.add(id)
            }
        }

        const shown = new Set([root.id])
        const opened = new Set()
        for (const { id, parentId } of upwards) {
            if (matches.has(id) || kept.has(id) || opened.has(id)) {
                shown.add(id)
                opened.add(parentId)
            }
        }

        return { matches, shown, opened, whole }
    }
}

/** Splits a text into what a reader takes for one character: a letter with its combining marks, an emoji of several code points */
const characters = new Intl.Segmenter(undefined, { granularity: "grapheme" })

/**
 * The first part of `name` that folds to something containing `typed`, which the whole name does. Folding changes a name's length
 * and can join characters, so a place in the key is none in the name, and the part is found by folding pieces of the name: up to
 * the first character that completes the typed text, then back to the last it can start at.
 *
 * The part is of whole characters, so it can be more than what was typed: all of "ß" for an "s", and all of a letter with its
 * mark for either of them, where Unicode has no single character for the two.
 */
function matchedPart(name, typed) {
    const cuts = Array.from(characters.segment(name), ({ index }) => index)
    cuts.push(name.length)
    const matchesBetween = (start, end) =>
        partialMatchKey(name.slice(cuts[start], cuts[end])).includes(typed)

    const end = fewest(cuts.length - 1, (count) => matchesBetween(0, count))
    const length = fewest(end, (count) => matchesBetween(end - count, end))

    return { start: cuts[end - length], end: cuts[end] }
}

/** The least count, from 1, that is `enough`, as `most` is and as every count above an enough one is, by halving */
function fewest(most, enough) {
    let low = 1
    let high = most
    while (low < high) {
        const middle = Math.floor((low + high) / 2)
        if (enough(middle)) {
            high = middle
        } else {
            low = middle + 1
        }
    }

    return high
}
