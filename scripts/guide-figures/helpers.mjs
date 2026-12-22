/**
 * What scenes share: finding things on the page, the gestures and the checks. Move here whatever a second scene needs.
 */

const CONTENT = "#content"
const GRID = "#assets"
const PREVIEWS = `${GRID} .drag-drop`
const DRAGGED_PREVIEW = `${PREVIEWS}.dragging`
const FOLDER_ROWS = "#rootFolderList .controls"
const PEOPLE = "#people .drag-drop"
// The one tile that the app has taken out of the list's flow
const DRAGGED_PERSON = `${PEOPLE}[style*="fixed"]`
const DIALOG = "#modalContent form"
const CURATION = "#curation"
const CURATION_STAGE = "#curationStage"
const CURATION_PANES = `${CURATION_STAGE} figure`

// The pace of every drag: how long the button is held before the pointer moves, and how long the pointer rests at the end
const DRAG_LEAD_MS = 250
const DRAG_REST_MS = 400
// How long the button is held in a click
const CLICK_MS = 150

// The keys of `Shortcuts.scala` that Playwright names differently
const KEY_NAMES = {
    mod: "ControlOrMeta",
    alt: "Alt",
    shift: "Shift",
    enter: "Enter",
    space: "Space",
    arrowleft: "ArrowLeft",
    arrowright: "ArrowRight",
    arrowup: "ArrowUp",
    arrowdown: "ArrowDown",
}

/** Makes the figure show the top `height` pixels of the grid, without the toolbar over it */
export async function showGrid(stage, { height }) {
    const content = await stage.page.locator(CONTENT).boundingBox()
    const grid = await stage.page.locator(GRID).boundingBox()
    // Skips the divider line at the left edge
    stage.clip = {
        x: content.x + 1,
        y: grid.y,
        width: content.width - 1,
        height,
    }
}

/** Makes the figure show the explorer and the grid beside it, `height` pixels down from the top of the grid */
export async function showExplorerAndGrid(stage, { height }) {
    const content = await stage.page.locator(CONTENT).boundingBox()
    const { y } = await stage.page.locator(GRID).boundingBox()
    stage.clip = { x: 0, y, width: content.x + content.width, height }
}

/** Makes the figure show the left `width` pixels of the page, `height` pixels down from `above` pixels over the first Person */
export async function showPeople(stage, { width, height, above }) {
    const first = await stage.page.locator(PEOPLE).first().boundingBox()
    stage.clip = { x: 0, y: first.y - above, width, height }
}

/** Makes the figure show Curation's stage and, under it, `below` pixels of the strip of thumbnails and faces */
export async function showCurationStage(stage, { below }) {
    const { x, y, width, height } = await stage.page
        .locator(CURATION_STAGE)
        .boundingBox()
    stage.clip = { x, y, width, height: height + below }
    stage.root = CURATION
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

/** `dragTo` from a photo of the grid, which the app shrinks and moves with the pointer */
export function dragPhotoTo(stage, point, { ms }) {
    return carryTo(stage, point, { ms, carrying: DRAGGED_PREVIEW })
}

/** `dragTo` from a Person of the People tab, whose tile the app moves with the pointer */
export function dragPersonTo(stage, point, { ms }) {
    return carryTo(stage, point, { ms, carrying: DRAGGED_PERSON })
}

// Captures the page on arrival, when the app marks the drop target
async function carryTo(stage, point, { ms, carrying }) {
    await stage.press()
    stage.wait(DRAG_LEAD_MS)
    await stage.moveTo(point, { ms, carrying })
    await stage.capture()
    stage.wait(DRAG_REST_MS)
}

/** Clicks where the pointer is */
export async function click(stage) {
    await stage.press()
    stage.wait(CLICK_MS)
    await stage.release()
}

/** Presses the account's keys of the shortcut with this ID (`Shortcuts.scala`) */
export async function pressShortcut(stage, id) {
    const [keys] = (await stage.shortcutKeys())[id]
    await stage.page.keyboard.press(
        keys
            .split(" ")
            .map((key) => KEY_NAMES[key] ?? key)
            .join("+"),
    )
}

/** The middle of a box */
export function middleOf({ x, y, width, height }) {
    return { x: x + width / 2, y: y + height / 2 }
}

/** The number on the dragged photo's badge: how many photos are moving; null without a badge, as for an unselected photo */
export async function draggedCount(page) {
    const badge = page.locator(`${DRAGGED_PREVIEW} .drag-count-badge`)
    return (await badge.count()) ? Number(await badge.innerText()) : null
}

/** A folder's row in the explorer */
export function folderRow(page, name) {
    return page.locator(FOLDER_ROWS).filter({
        has: page.getByText(name, { exact: true }),
    })
}

/** Where a folder's name is in its row, as a box */
export function folderNameBox(page, name) {
    return folderRow(page, name).locator(".folder-name").boundingBox()
}

/** How many photos the explorer says a folder holds */
export async function folderCount(page, name) {
    const count = await folderRow(page, name)
        .locator(".asset-count")
        .innerText()
    return Number(count.replace(/\D/g, ""))
}

/** Opens a folder from the explorer and waits for its `count` photos */
export async function openFolder(page, name, { count }) {
    await folderRow(page, name).locator(".folder-name").click()
    await page.waitForFunction(
        ([previews, expected]) =>
            document.querySelectorAll(previews).length === expected,
        [PREVIEWS, count],
    )
}

/** The name of the folder marked as the drop target, or null */
export async function dropFolder(page) {
    const target = page.locator(`${FOLDER_ROWS}.drop-target .folder-name`)
    return (await target.count()) ? target.innerText() : null
}

/** Opens the People tab with Unmatched on, and waits for its list */
export async function openPeopleWithUnmatched(page) {
    await page.locator("#peopleTab").click()
    await page.locator(PEOPLE).first().waitFor()
    const listed = await page.locator(PEOPLE).count()
    await page.locator("#peopleBucket-main-unmatched").click()
    await page.waitForFunction(
        ([people, before]) => document.querySelectorAll(people).length > before,
        [PEOPLE, listed],
    )
}

/** The first `count` people of the People tab: `{ personId, name, photos, face }` each, `face` the box of its picture */
export function peopleOf(page, count) {
    return page.locator(PEOPLE).evaluateAll(
        (tiles, wanted) =>
            tiles.slice(0, wanted).map((tile) => {
                const [, name, photos] = tile
                    .querySelector(".name a")
                    .textContent.match(/^\s*(.*?)\s*\((\d+)\)\s*$/)
                const { x, y, width, height } = tile
                    .querySelector("img")
                    .getBoundingClientRect()

                return {
                    personId: tile.dataset.personId,
                    name,
                    photos: Number(photos),
                    face: { x, y, width, height },
                }
            }),
        count,
    )
}

/** The open dialog, or null: `{ title, people, action }`, `people` the names in the order shown, `action` its button's box */
export async function openDialog(page) {
    const dialog = page.locator(DIALOG)
    if (!(await dialog.isVisible())) {
        return null
    }

    return {
        title: await dialog.getAttribute("data-app-modal-title"),
        people: (
            await dialog.locator(".person-info > div").allInnerTexts()
        ).map((name) => name.trim()),
        action: await dialog.locator('button[type="submit"]').boundingBox(),
    }
}

/** Opens Curation on every Sequence, from Triage */
export async function openCuration(page) {
    await page.locator("#curateSequences").click()
    await page.locator(CURATION_STAGE).waitFor()
}

/**
 * The frames on Curation's stage whose pictures have loaded, the left one first: `{ frame, isPick, problems, keep }` each,
 * `frame` its file's name and `keep` the box of its Keep button
 */
export function framesOf(page) {
    return page.locator(CURATION_PANES).evaluateAll((panes) =>
        panes
            .filter((pane) => {
                const image = pane.querySelector("img")
                return image.checkVisibility() && image.complete
            })
            .map((pane) => {
                const chips = [
                    ...pane.querySelectorAll(".curation-chip"),
                ].filter((chip) => chip.checkVisibility())
                const { x, y, width, height } = pane
                    .querySelector("button[aria-pressed]:not(.histogram)")
                    .getBoundingClientRect()

                return {
                    frame: pane.querySelector("img").alt,
                    isPick: chips.some((chip) => chip.matches(".keep")),
                    problems: chips
                        .filter((chip) => !chip.matches(".keep"))
                        .map((chip) => chip.textContent.trim()),
                    keep: { x, y, width, height },
                }
            }),
    )
}

/** How many Sequences Curation says are left */
export async function sequencesLeft(page) {
    const left = await page.locator(`${CURATION} > header .count`).innerText()
    return Number(left.match(/\d+/)?.[0] ?? 0)
}

/** Closes Curation with Esc, which no account can change */
export async function closeCuration(page) {
    await page.keyboard.press("Escape")
    await page.locator(CURATION).waitFor({ state: "hidden" })
}

/** What the nav counts: `{ triage, trash }` */
export async function navCounts(page) {
    // An empty Trash has no count
    const count = async (entry) => {
        const counts = await page.locator(`${entry} .count`).allTextContents()
        return Number(counts[0] ?? 0)
    }

    return { triage: await count("nav .triage"), trash: await count("#trash") }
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

/**
 * Calls `read()` until `holds(value)` or five seconds have passed, and returns the last value: the app takes time to answer a
 * drop, a click or a key
 */
export async function eventually(read, holds) {
    const deadline = Date.now() + 5000

    for (;;) {
        const value = await read()
        if (holds(value) || Date.now() > deadline) {
            return value
        }

        await new Promise((resolve) => setTimeout(resolve, 100))
    }
}

/** Fails the figure's build with the message `otherwise` unless `holds` */
export function expect(holds, otherwise) {
    if (!holds) {
        throw new Error(otherwise)
    }
}
