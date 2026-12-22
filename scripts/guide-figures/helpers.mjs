/**
 * What scenes share: finding things on the page, the gestures and the checks. Move here whatever a second scene needs.
 */

const GRID = "#assets"
const PREVIEWS = `${GRID} .drag-drop`

// The pace of every drag: how long the button is held before the pointer moves, and how long the pointer rests at the end
const DRAG_LEAD_MS = 250
const DRAG_REST_MS = 400

/** Makes the figure show the top `height` pixels of the grid, without the toolbar over it */
export async function showGrid(stage, { height }) {
    const content = await stage.page.locator("#content").boundingBox()
    const grid = await stage.page.locator(GRID).boundingBox()
    // Skips the divider line at the left edge
    stage.clip = {
        x: content.x + 1,
        y: grid.y,
        width: content.width - 1,
        height,
    }
}

/** The grid's Previews in reading order, once it has loaded: `{ assetId, x, y, width, height }` each, in the page's pixels */
export async function previewsOf(page) {
    await page.waitForSelector(PREVIEWS)

    return page.locator(PREVIEWS).evaluateAll((elements) =>
        elements.map((element) => {
            const { x, y, width, height } = element.getBoundingClientRect()
            return { assetId: element.dataset.assetId, x, y, width, height }
        }),
    )
}

/** How many Previews the grid's first row holds */
export function columnsOf(previews) {
    return previews.filter(({ y }) => y === previews[0].y).length
}

/** The Preview at `index` in reading order, to click or hover */
export function previewAt(page, index) {
    return page.locator(PREVIEWS).nth(index)
}

/** The ids of the picked assets, in the grid's order */
export function pickedIds(page) {
    return page
        .locator(`${PREVIEWS}.selected`)
        .evaluateAll((elements) =>
            elements.map(({ dataset }) => dataset.assetId),
        )
}

/** Waits until the toolbar shows the picked count, which appears with the Batch ops */
export function waitForPickedCount(page) {
    return page.locator("#searchControl .selected-count").waitFor()
}

/** Presses where the pointer is and drags to a point in `ms`. The button stays held: the scene calls `stage.release()` */
export async function dragTo(stage, point, { ms }) {
    await stage.press()
    stage.wait(DRAG_LEAD_MS)
    await stage.moveTo(point, { ms })
    stage.wait(DRAG_REST_MS)
}

/** Whether two boxes overlap */
export function intersects(a, b) {
    return (
        a.x < b.x + b.width &&
        b.x < a.x + a.width &&
        a.y < b.y + b.height &&
        b.y < a.y + a.height
    )
}

/** Fails the figure's build with the message `otherwise` unless `holds` */
export function expect(holds, otherwise) {
    if (!holds) {
        throw new Error(otherwise)
    }
}
