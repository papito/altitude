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
const QUICK_SEARCH = "nav input"
const DETAIL = "#imageDetailModalContainer"
const BEHIND_DETAIL = "nav, main"
const DETAIL_IMAGE = "#imageDetailStage > img"
const DETAIL_PANEL = "#detailPanel"
const DETAIL_PANEL_TOGGLE = "[data-app-detail-panel-toggle]"
const DETAIL_KEYS = "#detailKeys"
const DETAIL_FIELDS = "#detailPanelFields form"
const EMPTY_FIELDS_TOGGLE = "[data-app-empty-fields-toggle]"
const DETAIL_PEOPLE = `${DETAIL_PANEL} [data-person-id]`
const EDIT_PANEL = "#editPanel"
const EDIT_PANEL_TOGGLE = "[data-app-edit-panel-toggle]"
const EDIT_BAR = "#editBar"
const CROP = "#cropRect"
const KEY_LEGENDS = ".panel-keys"
const LOCATION_ROWS = "#locationList .controls"
const SHOWN_FIELDS_KEY = "gridMetadataFields"
const DOCK_MENU = "#detailDockSideMenuHost"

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
    await waitForPreviews(page, count)
}

export function waitForPreviews(page, count) {
    return page.waitForFunction(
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

export async function quickSearch(page, text, { count }) {
    const input = page.locator(QUICK_SEARCH).first()
    await input.fill(text)
    await input.press("Enter")
    await waitForPreviews(page, count)
}

export async function openDetail(page) {
    await previewAt(page, 0).locator("img").click()
    await page.locator(DETAIL_IMAGE).waitFor()
    await imagesLoaded(page)
    await page.evaluate(() => document.activeElement.blur())
}

export async function closeDetail(page) {
    await page.keyboard.press("Escape")
    await page.locator(DETAIL_IMAGE).waitFor({ state: "hidden" })
}

export async function toggleDetailPanel(page) {
    const panel = page.locator(DETAIL_PANEL)
    const state = (await panel.isVisible()) ? "hidden" : "visible"
    await page.locator(DETAIL_PANEL_TOGGLE).click()
    await panel.waitFor({ state })
}

export async function dockDetailPanel(page, side) {
    await page.locator(`${DOCK_MENU} button`).first().click()
    await page.locator(`[data-app-detail-dock-side="${side}"]`).click()
}

export async function showDetail(stage) {
    const hidden = await stage.page.addStyleTag({
        content: `${BEHIND_DETAIL} { visibility: hidden; } ${DETAIL} { visibility: visible; }`,
    })
    const detail = await stage.page.locator(DETAIL).boundingBox()
    const keys = await stage.page.locator(DETAIL_KEYS).boundingBox()
    stage.clip = { ...detail, height: keys.y - detail.y }
    stage.root = DETAIL
    return () => hidden.evaluate((style) => style.remove())
}

export async function detailLayout(page) {
    await imagesLoaded(page)
    return {
        panel: (await page.locator(DETAIL_PANEL).isVisible())
            ? await page.locator(DETAIL_PANEL).boundingBox()
            : null,
        image: await page.locator(DETAIL_IMAGE).boundingBox(),
    }
}

export async function addFields(page, fields) {
    for (const { name, fieldType, color, presets = [] } of fields) {
        await send(
            page,
            "POST",
            `/htmx/custom-fields/r/${libraryOf(page)}/add`,
            {
                name,
                fieldType,
                color,
                isMultiple: "false",
                hasPresets: String(presets.length > 0),
                presets: JSON.stringify(presets.map((text) => ({ text }))),
            },
        )
    }
}

export function turnOffFeature(page, feature) {
    return send(page, "POST", `/htmx/settings/r/${libraryOf(page)}/features`, {
        [`feature.${feature}.enabled`]: "false",
    })
}

export function hasTab(page, feature) {
    return page.locator(`#${feature}Tab`).isVisible()
}

export async function setFieldValues(page, fields) {
    await page
        .locator(DETAIL_FIELDS)
        .nth(fields.length - 1)
        .waitFor({ state: "attached" })
    const assetId = await page
        .locator("#detailPanelFields")
        .getAttribute("data-app-asset-id")

    for (const { name, value } of fields) {
        const fieldId = await detailField(page, name).getAttribute(
            "data-app-custom-field-id",
        )
        await send(
            page,
            "PUT",
            `/htmx/asset/r/${libraryOf(page)}/asset/${assetId}/value`,
            { fieldId, value },
        )
    }
}

export async function showEmptyFields(page) {
    await page.locator(EMPTY_FIELDS_TOGGLE).click()
    await page.locator(DETAIL_FIELDS).first().waitFor()
}

export function detailField(page, name) {
    return page.locator(
        `${DETAIL_FIELDS}[data-app-detail-field-name="${name}"]`,
    )
}

export function fieldValue(page, name) {
    return detailField(page, name).locator("[data-app-detail-field-edit]")
}

export function fieldInput(page, name) {
    return detailField(page, name).locator("input")
}

export function fieldOption(page, name, preset) {
    return detailField(page, name).locator(
        `[role="option"][data-option-label="${preset}"]`,
    )
}

export function fieldSaveButton(page, name) {
    return detailField(page, name).getByRole("button", { name: "Save" })
}

export function detailFields(page) {
    return page
        .locator(DETAIL_FIELDS)
        .evaluateAll((forms) =>
            Object.fromEntries(
                forms.map((form) => [
                    form.dataset.appCustomFieldName,
                    form
                        .querySelector('[aria-pressed="true"]')
                        ?.textContent.trim() ??
                        form.querySelector("[data-option-label]")?.dataset
                            .optionLabel ??
                        form.querySelector("textarea, input").value,
                ]),
            ),
        )
}

export async function namePerson(page, name) {
    const person = page.locator(DETAIL_PEOPLE)
    await person.waitFor()
    const personId = await person.getAttribute("data-person-id")
    await send(
        page,
        "PUT",
        `/htmx/people/r/${libraryOf(page)}/p/${personId}/rename`,
        { name },
    )
}

export function personRow(page) {
    return page.locator(`${DETAIL_PEOPLE} [data-app-face-row]`)
}

export function personChangeButton(page) {
    return page.locator(`${DETAIL_PEOPLE} [data-app-face-change]`)
}

export function personNameInput(page) {
    return page.locator(`${DETAIL_PEOPLE} .face-combobox input`)
}

export function personRenameOption(page) {
    return page.locator(`${DETAIL_PEOPLE} .face-listbox .create`)
}

export function namedPeople(page) {
    return page.locator(`${DETAIL_PEOPLE}[data-person-named]`).count()
}

export function detailPeople(page) {
    return page
        .locator(DETAIL_PEOPLE)
        .evaluateAll((people) =>
            people.map(({ dataset }) => dataset.personName),
        )
}

function libraryOf(page) {
    return new URL(page.url()).pathname.split("/")[2]
}

async function send(page, method, path, body) {
    const refusal = await page.evaluate(
        async ([method, path, body]) => {
            const response = await fetch(path, {
                method,
                headers: { "Content-Type": "application/json" },
                body: JSON.stringify(body),
            })
            return response.ok
                ? null
                : `${response.status}: ${(await response.text()).slice(0, 300)}`
        },
        [method, path, body],
    )
    expect(!refusal, `${method} ${path} answered ${refusal}`)
}

export function imagesLoaded(page, part = DETAIL) {
    return page.waitForFunction(
        (part) =>
            [...document.querySelectorAll(`${part} img`)]
                .filter((image) => image.checkVisibility())
                .every((image) => image.complete && image.naturalWidth > 0),
        part,
    )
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

export function gridLoaded(page) {
    return imagesLoaded(page, GRID)
}

export async function sortTriage(page) {
    const library = libraryOf(page)
    const home = `${new URL(page.url()).origin}/r/${library}`

    for (;;) {
        await page.goto(`${home}?view=triage`)
        if (!(await navCounts(page)).triage) {
            break
        }

        const assetIds = (await previewsOf(page)).map(({ assetId }) => assetId)
        await send(page, "PUT", `/api/asset/r/${library}/sort`, { assetIds })
    }

    await page.goto(home)
}

export function showInTiles(page, fields) {
    return page.evaluate(
        ([key, names]) => localStorage.setItem(key, JSON.stringify(names)),
        [SHOWN_FIELDS_KEY, fields],
    )
}

export function tileOf(page, assetId) {
    return page.locator(`${PREVIEWS}[data-asset-id="${assetId}"]`).locator("..")
}

export function contentBox(page) {
    return page.locator(CONTENT).boundingBox()
}

export function hideKeyLegends(page) {
    return page.addStyleTag({
        content: `${KEY_LEGENDS} { visibility: hidden; }`,
    })
}

export async function showDetailAlone(stage) {
    const hidden = await stage.page.addStyleTag({
        content: `${BEHIND_DETAIL} { visibility: hidden; } ${DETAIL} { visibility: visible; }`,
    })
    const { root } = stage
    stage.root = DETAIL

    return async () => {
        stage.root = root
        await hidden.evaluate((style) => style.remove())
    }
}

export function detailPanelButton(page) {
    return page.locator(DETAIL_PANEL_TOGGLE)
}

export function editPanelButton(page) {
    return page.locator(EDIT_PANEL_TOGGLE)
}

export function closeDetailButton(page) {
    return page.locator(`${DETAIL} > .modal-box > .modal-toolbar .close-modal`)
}

export function cropButton(page) {
    return page
        .locator(EDIT_PANEL)
        .getByRole("button", { name: "Crop", exact: true })
}

export function cropBox(page) {
    return page.locator(CROP)
}

export function cropTopLeft(page) {
    return page.locator(`${CROP} .crop-handle.n.w`)
}

export function editDoneButton(page) {
    return page.locator(EDIT_BAR).getByRole("button", { name: /^Done/ })
}

export function latestVersion(page, assetId) {
    return page.evaluate(
        async (path) => {
            const response = await fetch(path, {
                headers: { Accept: "application/json" },
            })
            return (await response.json()).latestVersion
        },
        `/htmx/asset/r/${libraryOf(page)}/modals/asset-detail/${assetId}`,
    )
}

export function locationRow(page, name) {
    return page.locator(LOCATION_ROWS).filter({
        has: page.getByText(name, { exact: true }),
    })
}

export async function locationCount(page, name) {
    const count = await locationRow(page, name)
        .locator(".asset-count")
        .innerText()
    return Number(count.replace(/\D/g, ""))
}

export async function dropLocation(page) {
    const target = page.locator(`${LOCATION_ROWS}.drop-target .location-name`)
    return (await target.count()) ? target.innerText() : null
}

export function noticesGone(page) {
    return page.locator("#snackbar .snackbar").first().waitFor({
        state: "hidden",
    })
}
