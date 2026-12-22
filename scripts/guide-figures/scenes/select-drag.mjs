/**
 * Selecting several photos by dragging a box: the pointer presses beside the first photo, drags across two rows of the grid and
 * lets go, and the photos the box touches are selected. The app marks them on release, not while the box grows.
 */

const THUMBNAILS = "#assets .drag-drop"
// The last row is cut off, which says the grid goes on
const HEIGHT = 640

export const title = "Select several photos by dragging a box"
export const description =
    "The pointer presses in the empty space beside the first photo and drags a box across four photos. When it lets go, the four photos have a check mark and the buttons for selected photos appear above the grid."

// The other way to select, which the drag does not show
export const hint = {
    keys: ["Shift", "Click"],
    after: "to select one photo",
}

export async function play(stage) {
    const { page } = stage
    await page.waitForSelector(THUMBNAILS)

    const content = await page.locator("#content").boundingBox()
    // Without the line of the divider at its left edge
    stage.clip = {
        x: content.x + 1,
        y: content.y,
        width: content.width - 1,
        height: HEIGHT,
    }

    const thumbnails = await rectsOf(page)
    const { columns, first, last } = corners(thumbnails)
    // A drag draws a box from the empty space of the grid alone: over a photo it drags the photo
    const start = {
        x: (stage.clip.x + first.x) / 2,
        y: first.y + 10,
    }
    const end = {
        x: last.x + last.width * 0.62,
        y: last.y + last.height * 0.66,
    }

    await stage.pointAt(start)
    await stage.capture()
    stage.wait(800)

    await stage.press()
    stage.wait(250)
    await stage.moveTo(end, { ms: 1800 })
    stage.wait(400)

    const touched = thumbnails
        .filter((thumbnail) => intersects(thumbnail, stage.box))
        .map(({ assetId }) => assetId)
    expect(
        touched.length === 4 && columns > 2,
        "the box is not over two of three photos in each of two rows",
    )
    expect(
        (await selectedIds(page)).length === 0,
        "the app selects photos before the button is released: the figure's description says it does not",
    )

    await stage.release()
    await page.locator("#searchControl .selected-count").waitFor()
    const selected = await selectedIds(page)
    expect(
        selected.join() === touched.join(),
        `the box touches ${touched.length} photos and the app selected ${selected.length}, or others`,
    )

    await stage.capture()
    stage.wait(2800)

    // What the hint says, on a photo the box did not touch. The figure has ended, so it shows none of this
    await page
        .locator(THUMBNAILS)
        .nth(columns - 1)
        .click({ modifiers: ["Shift"] })
    expect(
        (await selectedIds(page)).length === selected.length + 1,
        "Shift+click does not select one photo, as the hint says it does",
    )
}

function rectsOf(page) {
    return page.locator(THUMBNAILS).evaluateAll((elements) =>
        elements.map((element) => {
            const { x, y, width, height } = element.getBoundingClientRect()
            return { assetId: element.dataset.assetId, x, y, width, height }
        }),
    )
}

/** The grid's first photo, and the second of its second row */
function corners(thumbnails) {
    const [first] = thumbnails
    const columns = thumbnails.filter(({ y }) => y === first.y).length

    return { columns, first, last: thumbnails[columns + 1] }
}

function selectedIds(page) {
    return page
        .locator(`${THUMBNAILS}.selected`)
        .evaluateAll((elements) =>
            elements.map(({ dataset }) => dataset.assetId),
        )
}

function intersects(a, b) {
    return (
        a.x < b.x + b.width &&
        b.x < a.x + a.width &&
        a.y < b.y + b.height &&
        b.y < a.y + a.height
    )
}

function expect(holds, otherwise) {
    if (!holds) {
        throw new Error(`select-drag: ${otherwise}`)
    }
}
