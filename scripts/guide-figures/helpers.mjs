const CONTENT = "#content"
const GRID = "#assets"
const PREVIEWS = `${GRID} .drag-drop`
const DRAGGED_PREVIEW = `${PREVIEWS}.dragging`
const FOLDER_ROWS = "#rootFolderList .controls"
const PEOPLE = "#people .drag-drop"
const DRAGGED_PERSON = `${PEOPLE}[style*="fixed"]`
const DIALOG = "#modalContent form"
const CURATION = "#curation"
const CURATION_STAGE = "#curationStage"
const CURATION_PANES = `${CURATION_STAGE} figure`

const DRAG_LEAD_MS = 250
const DRAG_REST_MS = 400
const CLICK_MS = 150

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

export async function showGrid(stage, { height }) {
    const content = await stage.page.locator(CONTENT).boundingBox()
    const grid = await stage.page.locator(GRID).boundingBox()
    stage.clip = {
        x: content.x + 1,
        y: grid.y,
        width: content.width - 1,
        height,
    }
}

export async function showExplorerAndGrid(stage, { height }) {
    const content = await stage.page.locator(CONTENT).boundingBox()
    const { y } = await stage.page.locator(GRID).boundingBox()
    stage.clip = { x: 0, y, width: content.x + content.width, height }
}

export async function showPeople(stage, { width, height, above }) {
    const first = await stage.page.locator(PEOPLE).first().boundingBox()
    stage.clip = { x: 0, y: first.y - above, width, height }
}

export async function showCurationStage(stage, { below }) {
    const { x, y, width, height } = await stage.page
        .locator(CURATION_STAGE)
        .boundingBox()
    stage.clip = { x, y, width, height: height + below }
    stage.root = CURATION
}

export async function previewsOf(page) {
    await page.waitForSelector(PREVIEWS)

    return page.locator(PREVIEWS).evaluateAll((elements) =>
        elements.map((element) => {
            const { x, y, width, height } = element.getBoundingClientRect()
            return { assetId: element.dataset.assetId, x, y, width, height }
        }),
    )
}

export function columnsOf(previews) {
    return previews.filter(({ y }) => y === previews[0].y).length
}

export function previewAt(page, index) {
    return page.locator(PREVIEWS).nth(index)
}

export function pickedIds(page) {
    return page
        .locator(`${PREVIEWS}.selected`)
        .evaluateAll((elements) =>
            elements.map(({ dataset }) => dataset.assetId),
        )
}

export function waitForPickedCount(page) {
    return page.locator("#searchControl .selected-count").waitFor()
}

export async function dragTo(stage, point, { ms }) {
    await stage.press()
    stage.wait(DRAG_LEAD_MS)
    await stage.moveTo(point, { ms })
    stage.wait(DRAG_REST_MS)
}

export function dragPhotoTo(stage, point, { ms }) {
    return carryTo(stage, point, { ms, carrying: DRAGGED_PREVIEW })
}

export function dragPersonTo(stage, point, { ms }) {
    return carryTo(stage, point, { ms, carrying: DRAGGED_PERSON })
}

async function carryTo(stage, point, { ms, carrying }) {
    await stage.press()
    stage.wait(DRAG_LEAD_MS)
    await stage.moveTo(point, { ms, carrying })
    await stage.capture()
    stage.wait(DRAG_REST_MS)
}

export async function click(stage) {
    await stage.press()
    stage.wait(CLICK_MS)
    await stage.release()
}

export async function pressShortcut(stage, id) {
    const [keys] = (await stage.shortcutKeys())[id]
    await stage.page.keyboard.press(
        keys
            .split(" ")
            .map((key) => KEY_NAMES[key] ?? key)
            .join("+"),
    )
}

export function middleOf({ x, y, width, height }) {
    return { x: x + width / 2, y: y + height / 2 }
}

export async function draggedCount(page) {
    const badge = page.locator(`${DRAGGED_PREVIEW} .drag-count-badge`)
    return (await badge.count()) ? Number(await badge.innerText()) : null
}

export function folderRow(page, name) {
    return page.locator(FOLDER_ROWS).filter({
        has: page.getByText(name, { exact: true }),
    })
}

export function folderNameBox(page, name) {
    return folderRow(page, name).locator(".folder-name").boundingBox()
}

export async function folderCount(page, name) {
    const count = await folderRow(page, name)
        .locator(".asset-count")
        .innerText()
    return Number(count.replace(/\D/g, ""))
}

export async function openFolder(page, name, { count }) {
    await folderRow(page, name).locator(".folder-name").click()
    await page.waitForFunction(
        ([previews, expected]) =>
            document.querySelectorAll(previews).length === expected,
        [PREVIEWS, count],
    )
}

export async function dropFolder(page) {
    const target = page.locator(`${FOLDER_ROWS}.drop-target .folder-name`)
    return (await target.count()) ? target.innerText() : null
}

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

export async function openCuration(page) {
    await page.locator("#curateSequences").click()
    await page.locator(CURATION_STAGE).waitFor()
}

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

export async function sequencesLeft(page) {
    const left = await page.locator(`${CURATION} > header .count`).innerText()
    return Number(left.match(/\d+/)?.[0] ?? 0)
}

export async function closeCuration(page) {
    await page.keyboard.press("Escape")
    await page.locator(CURATION).waitFor({ state: "hidden" })
}

export async function navCounts(page) {
    const count = async (entry) => {
        const counts = await page.locator(`${entry} .count`).allTextContents()
        return Number(counts[0] ?? 0)
    }

    return { triage: await count("nav .triage"), trash: await count("#trash") }
}

export function intersects(a, b) {
    return (
        a.x < b.x + b.width &&
        b.x < a.x + a.width &&
        a.y < b.y + b.height &&
        b.y < a.y + a.height
    )
}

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

export function expect(holds, otherwise) {
    if (!holds) {
        throw new Error(otherwise)
    }
}
