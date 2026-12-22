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

test("Empty input and whitespace alone leave the folder list unfiltered", () => {
    assert.equal(filterTree("", []), null)
    assert.equal(filterTree("  \t　", ["paris"]), null)
})

test("Folder filtering matches each folder's own name across case and Unicode forms and distinguishes accents", () => {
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

test("With no matches, only the root folder is visible and nothing expands", () => {
    const { matches, shown, opened, whole } = filterTree("zzz", [])
    assert.equal(matches.size, 0)
    assert.deepEqual(shown, new Set(["root"]))
    assert.deepEqual(opened, new Set())
    assert.deepEqual(whole, new Set())
})

test("A deliberately kept folder and its expanded ancestors stay visible without counting as matches", () => {
    const { matches, shown, opened } = filterTree("road", ["paris", "family"])
    assert.deepEqual([...matches.keys()], ["road"])
    assert.deepEqual(
        shown,
        new Set(["root", "family", "trips", "y2020", "paris", "work", "road"]),
    )
    assert.deepEqual(opened, new Set(["root", "trips", "y2020", "work"]))
})

test("A matching folder shows all descendants, even when a descendant also matched", () => {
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

test("A kept folder shows its descendants unless it is the root folder", () => {
    assert.deepEqual(
        filterTree("road", ["y2020"]).whole,
        new Set(["y2020", "paris", "road", "photos"]),
    )
    const { shown, opened, whole } = filterTree("road", ["root"])
    assert.deepEqual(shown, new Set(["root", "work", "road"]))
    assert.deepEqual(opened, new Set(["root", "work"]))
    assert.deepEqual(whole, new Set(["road", "photos"]))
})

test("Visible branches never expand into an empty list regardless of the filter or kept folder", () => {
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

test("The root's slash never matches the filter, but a slash in a folder's name can", () => {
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

test("Highlighting marks the first match in the original name", () => {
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

test("Highlighting covers the entire source character when the match is part of it or its folded form", () => {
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

test("The folded name is reused as the filter text changes", (t) => {
    const filter = createFolderFilter(TREE)
    const normalize = t.mock.method(String.prototype, "normalize")
    partialMatchKey("zzz")
    const ofTheText = normalize.mock.callCount()

    normalize.mock.resetCalls()
    filter("zzz", [])
    assert.equal(normalize.mock.callCount(), ofTheText)
})
