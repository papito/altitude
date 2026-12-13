/**
 * Which folders the text typed over the Move to folder dialog's tree shows
 * (`altitude/static/js/common/folder-filter.js`): the matches with the part of each name that matched, the folders on
 * show with them, the branches opened down to them, and the branches that open to all they hold. Run by `make test-js`.
 */
import { test } from "node:test"
import assert from "node:assert/strict"

import { createFolderFilter } from "../../altitude/static/js/common/folder-filter.js"
import { partialMatchKey } from "../../altitude/static/js/common/name-key.js"

const folder = (id, name, parentId) => ({ id, name, parentId })

const TREE = [
    folder("root", "/"),
    folder("family", "Family", "root"),
    folder("trips", "Trips", "root"),
    folder("y2019", "2019", "trips"),
    folder("day", "Day trip", "y2019"),
    folder("y2020", "2020", "trips"),
    folder("paris", "Paris", "y2020"),
    folder("packing", "Packing", "trips"),
    folder("work", "Work", "root"),
    folder("road", "Road trip", "work"),
    folder("photos", "Photos", "road"),
    folder("office", "Office", "work"),
    folder("desks", "Desks", "office"),
]

const filterTree = createFolderFilter(TREE)

/** The parts of `names`, folders of the root folder, that `text` marks; null for a name that does not match */
function marked(text, ...names) {
    const filter = createFolderFilter([
        folder("root", "/"),
        ...names.map((name) => folder(name, name, "root")),
    ])
    const { matches } = filter(text, [])
    return names.map((name) => {
        const part = matches.get(name)
        return part ? name.slice(part.start, part.end) : null
    })
}

test("Nothing typed, or blanks alone, is no filter", () => {
    assert.equal(filterTree("", []), null)
    assert.equal(filterTree("  \t　", ["paris"]), null)
})

test("A folder matches by its own name alone, in any case or Unicode form, and an accent tells names apart", () => {
    const matchesOf = (text) => [...filterTree(text, []).matches.keys()]
    assert.deepEqual(matchesOf("TRIP"), ["trips", "day", "road"])
    assert.deepEqual(matchesOf(" Road "), ["road"])
    assert.deepEqual(matchesOf("trips / 2019"), [])

    const composed = "Été"
    const decomposed = "Été"
    assert.deepEqual(marked("ét", composed, decomposed, "Ete"), [
        "Ét",
        "Ét",
        null,
    ])
    // A word typed as far as a sigma in its middle, which reads as a final one there
    assert.deepEqual(marked("σοφοσ", "Σοφοσάκης"), ["Σοφοσ"])
    assert.deepEqual(marked("album", "Ａlbum 1"), ["Ａlbum"])
})

test("The folders on show are the matches and those above them, which alone are opened", () => {
    const { shown, opened } = filterTree("road", [])
    assert.deepEqual(shown, new Set(["root", "work", "road"]))
    assert.deepEqual(opened, new Set(["root", "work"]))
})

test("With no match the root folder alone is on show, and nothing is opened", () => {
    const { matches, shown, opened, whole } = filterTree("zzz", [])
    assert.equal(matches.size, 0)
    assert.deepEqual(shown, new Set(["root"]))
    assert.deepEqual(opened, new Set())
    assert.deepEqual(whole, new Set())
})

test("A kept folder is on show with those above it, opened, and is no match", () => {
    const { matches, shown, opened } = filterTree("road", ["paris", "family"])
    assert.deepEqual([...matches.keys()], ["road"])
    assert.deepEqual(
        shown,
        new Set(["root", "family", "trips", "y2020", "paris", "work", "road"]),
    )
    assert.deepEqual(opened, new Set(["root", "trips", "y2020", "work"]))
})

test("A match opens to all it holds, at any depth, also where the filter opened it down to a match inside it", () => {
    const { shown, opened, whole } = filterTree("trip", [])
    // Opened by the filter, Trips shows 2019 alone, down to Day trip
    assert.deepEqual(
        shown,
        new Set(["root", "trips", "y2019", "day", "work", "road"]),
    )
    assert.deepEqual(opened, new Set(["root", "trips", "y2019", "work"]))
    // Work is above a match and in none, so it never shows Office
    assert.deepEqual(
        whole,
        new Set([
            "trips",
            "y2019",
            "day",
            "y2020",
            "paris",
            "packing",
            "road",
            "photos",
        ]),
    )
})

test("A kept folder opens to all it holds, as a match does, but for the root folder, which holds everything", () => {
    assert.deepEqual(
        filterTree("road", ["y2020"]).whole,
        new Set(["y2020", "paris", "road", "photos"]),
    )
    const { shown, opened, whole } = filterTree("road", ["root"])
    assert.deepEqual(shown, new Set(["root", "work", "road"]))
    assert.deepEqual(opened, new Set(["root", "work"]))
    assert.deepEqual(whole, new Set(["road", "photos"]))
})

test("No branch on show opens onto nothing, whatever is typed and kept", () => {
    const holds = (id, ids) =>
        TREE.some((each) => each.parentId === id && ids.has(each.id))
    for (const text of ["trip", "road", "2", "office", "zzz"]) {
        for (const { id: kept } of TREE) {
            const { shown, opened, whole } = filterTree(text, [kept])
            for (const id of shown) {
                assert.equal(opened.has(id), holds(id, shown), `${id}: ${text}`)
                assert.ok(id === "root" || opened.has(id) || whole.has(id))
            }
        }
    }
})

test("The root folder is never a match: its / is no name, and a folder's own can hold one", () => {
    assert.equal(filterTree("/", []).matches.size, 0)

    const filter = createFolderFilter([
        folder("root", "/"),
        folder("band", "AC/DC", "root"),
        folder("live", "Live", "band"),
    ])
    const { matches, whole } = filter("/", [])
    assert.deepEqual(matches, new Map([["band", { start: 2, end: 3 }]]))
    assert.deepEqual(whole, new Set(["band", "live"]))
})

test("The marked part is the first that matched, placed in the name as written", () => {
    assert.deepEqual(marked("an", "Banana", "AN an"), ["an", "AN"])
    assert.deepEqual(
        createFolderFilter([
            folder("root", "/"),
            folder("a", "Weiß ½ STRASSE", "root"),
        ])("strasse", []).matches.get("a"),
        { start: 7, end: 14 },
    )
    // A space in the middle is part of what is typed, and those around a name are part of the name
    assert.deepEqual(marked("a b", "ha bit"), ["a b"])
    assert.deepEqual(marked("ab", "  ab "), ["ab"])
})

test("A character is marked whole where what is typed is a part of it, or of what it folds to", () => {
    assert.deepEqual(marked("weis", "Weiß"), ["Weiß"])
    assert.deepEqual(marked("ss", "Weißsee"), ["ß"])
    assert.deepEqual(marked("sse", "Weißsee"), ["ßse"])
    assert.deepEqual(marked("2", "1½ km"), ["½"])
    // An x under a circumflex, which no one character is
    assert.deepEqual(marked("x", "ax̂b"), ["x̂"])
    assert.deepEqual(marked("\u{1F469}", "\u{1F469}‍\u{1F467} 1"), [
        "\u{1F469}‍\u{1F467}",
    ])
    assert.deepEqual(marked("\u{1F4F7}", "a\u{1F4F7}b"), ["\u{1F4F7}"])
    // Two letters that fold to one syllable
    assert.deepEqual(marked("가", "aㄱㅏb"), ["ㄱㅏ"])
})

test("A name is folded once, and not again as the text changes", (t) => {
    const filter = createFolderFilter(TREE)
    const normalize = t.mock.method(String.prototype, "normalize")
    partialMatchKey("zzz")
    const ofTheText = normalize.mock.callCount()

    normalize.mock.resetCalls()
    filter("zzz", [])
    assert.equal(normalize.mock.callCount(), ofTheText)
})
