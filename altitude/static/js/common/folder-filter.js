import { partialMatchKey } from "./name-key.js"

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

const characters = new Intl.Segmenter(undefined, { granularity: "grapheme" })

// Unicode folding can change a name's length and join characters, so an index
// in the folded name is not a place in the name
function matchedPart(name, typed) {
    const cuts = Array.from(characters.segment(name), ({ index }) => index)
    cuts.push(name.length)
    const matchesBetween = (start, end) =>
        partialMatchKey(name.slice(cuts[start], cuts[end])).includes(typed)

    const end = fewest(cuts.length - 1, (count) => matchesBetween(0, count))
    const length = fewest(end, (count) => matchesBetween(end - count, end))

    return { start: cuts[end - length], end: cuts[end] }
}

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
