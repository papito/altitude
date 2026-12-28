/**
 * Tests which assets of the grid are visible, and whether every match is
 * (`altitude/static/js/search-results/visible-area.js`), using boxes given by their top and bottom edges. Run by `make test-js`.
 */
import { test } from "node:test"
import assert from "node:assert/strict"
import { visibleIn } from "../../altitude/static/js/search-results/visible-area.js"

/** A thumbnail 100 px high */
const box = (assetId, top) => ({ assetId, top, bottom: top + 100 })

/** A pane from 0 to 500, whose first 50 px the title and the toolbar cover, over a grid with every match loaded */
const visible = ({ thumbnails, ...rest }) =>
    visibleIn({
        paneBottom: 500,
        stickyBottom: 50,
        headers: [],
        thumbnails,
        total: new Set(thumbnails.map(({ assetId }) => assetId)).size,
        isPageLeft: false,
        ...rest,
    })

for (const [what, given, expected] of [
    ["80% above the pane's bottom edge", { thumbnails: [box("A", 420)] }, "A"],
    ["79% above the pane's bottom edge", { thumbnails: [box("A", 421)] }, ""],
    ["80% below the toolbar", { thumbnails: [box("A", 30)] }, "A"],
    ["79% below the toolbar", { thumbnails: [box("A", 29)] }, ""],
    [
        "under a stuck group header",
        {
            headers: [{ top: 50, bottom: 90 }],
            thumbnails: [box("A", 60), box("B", 200)],
        },
        "B",
    ],
    [
        "above a group header that is not stuck",
        {
            headers: [{ top: 200, bottom: 240 }],
            thumbnails: [box("A", 60), box("B", 250)],
        },
        "A B",
    ],
    [
        "with one of two cells on screen",
        { thumbnails: [box("A", 100), box("A", 600)] },
        "A",
    ],
    [
        "with both cells on screen",
        { thumbnails: [box("A", 100), box("A", 300)] },
        "A",
    ],
]) {
    test(`Visible assets: ${what}`, () => {
        assert.equal(visible(given).assetIds.join(" "), expected)
    })
}

const onScreen = [box("A", 100), box("B", 300)]

for (const [what, given, expected] of [
    ["every match is on screen", {}, true],
    [
        "a loaded thumbnail is off screen",
        { thumbnails: [...onScreen, box("C", 600)] },
        false,
    ],
    ["a page is left to load", { isPageLeft: true }, false],
    ["fewer assets are loaded than were found", { total: 3 }, false],
]) {
    test(`Everything is ${expected ? "" : "not "}visible when ${what}`, () => {
        assert.equal(
            visible({ thumbnails: onScreen, ...given }).isEverything,
            expected,
        )
    })
}
