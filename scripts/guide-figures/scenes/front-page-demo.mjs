import {
    addFields,
    click,
    closeDetail,
    closeDetailButton,
    contentBox,
    cropBox,
    cropButton,
    cropTopLeft,
    detailField,
    detailFields,
    detailLayout,
    detailPanelButton,
    dockDetailPanel,
    dragPhotoTo,
    dropLocation,
    editDoneButton,
    editPanelButton,
    eventually,
    expect,
    fieldInput,
    fieldOption,
    folderCount,
    folderNameBox,
    gridLoaded,
    hideKeyLegends,
    imagesLoaded,
    locationCount,
    locationRow,
    middleOf,
    navCounts,
    noticesGone,
    openDetail,
    previewAt,
    previewsOf,
    savedCrop,
    savedNoticeShown,
    showDetailAlone,
    showInTiles,
    sortTriage,
    tileOf,
    toggleDetailPanel,
    waitForPreviews,
} from "../helpers.mjs"

export const proseHash = "46a6804fa1e7"

export const maxBytes = 3_000_000

const FOLDER = "Sophie’s Graduation"
const FOLDER_LOCATION = "Central Park"
const LOCATION = "The Family Cabin"
const NOTE =
    "The horse nearby was seriously obnoxious, never again this location."
const FIELDS = [
    {
        name: "Occasion",
        fieldType: "keyword",
        presets: ["Wedding", "Graduation", "Birthday"],
    },
    {
        name: "Priority",
        fieldType: "number",
        presets: Array.from({ length: 10 }, (_, i) => String(i + 1)),
    },
    { name: "Notes", fieldType: "text" },
]

const REST_MS = 1500
const MOVE_MS = 900
const DRAG_MS = 1200
const CROPPED_SHARE = 0.1

export async function setUp(page) {
    await sortTriage(page)
    await addFields(page, FIELDS)
    await showInTiles(page, ["fileName", "folderPath", "location"])
    await openDetail(page)
    await toggleDetailPanel(page)
    await dockDetailPanel(page, "left")
    await toggleDetailPanel(page)
    await closeDetail(page)
}

export async function play(stage) {
    const { page } = stage
    const rest = async () => {
        await stage.capture()
        stage.wait(REST_MS)
    }
    const tap = async (target) => {
        await stage.moveTo(middleOf(await target.boundingBox()), {
            ms: MOVE_MS,
        })
        await click(stage)
    }
    const values = (wanted) =>
        eventually(
            () => detailFields(page),
            (held) =>
                Object.entries(wanted).every(
                    ([name, value]) => held[name] === value,
                ),
        )

    await previewsOf(page)
    await gridLoaded(page)
    await hideKeyLegends(page)
    stage.clip = { x: 0, y: 0, ...page.viewportSize() }
    expect((await navCounts(page)).triage === 0, "Triage is not empty")

    await stage.pointAt(middleOf(await contentBox(page)))
    await rest()

    const count = await folderCount(page, FOLDER)
    const name = await folderNameBox(page, FOLDER)
    await stage.moveTo(middleOf(name), { ms: MOVE_MS })
    await click(stage)
    await waitForPreviews(page, count)
    await gridLoaded(page)
    await rest()

    const [{ assetId }] = await previewsOf(page)
    const tile = tileOf(page, assetId)
    const firstImage = previewAt(page, 0).locator("img")
    const uncropped = await firstImage.boundingBox()
    await tap(firstImage)
    await page.locator("#imageDetailStage img").waitFor()
    await imagesLoaded(page)
    const showWholePage = await showDetailAlone(stage)
    await rest()

    await tap(detailPanelButton(page))
    await detailField(page, "Notes").waitFor()
    const { panel, image } = await detailLayout(page)
    expect(
        panel && panel.x + panel.width <= image.x,
        "the Detail panel is not open on the left of the photo",
    )
    await rest()

    const choose = async (field, preset) => {
        await tap(fieldInput(page, field))
        const option = fieldOption(page, field, preset)
        await option.waitFor()
        await rest()
        await tap(option)
        await values({ [field]: preset })
        await rest()
    }
    await choose("Occasion", "Graduation")
    await choose("Priority", "8")

    await tap(detailField(page, "Notes").locator("textarea"))
    await detailField(page, "Notes").locator("textarea").fill(NOTE)
    await rest()
    const save = detailField(page, "Notes").getByRole("button", {
        name: "Save",
    })
    await tap(save)
    await save.waitFor({ state: "hidden" })
    await savedNoticeShown(page, "Notes")
    await noticesGone(page)
    await rest()

    const held = await values({
        Occasion: "Graduation",
        Priority: "8",
        Notes: NOTE,
    })
    expect(
        held.Occasion === "Graduation" &&
            held.Priority === "8" &&
            held.Notes === NOTE,
        `the Fields hold ${JSON.stringify(held)}`,
    )

    await tap(detailPanelButton(page))
    await page.locator("#detailPanel").waitFor({ state: "hidden" })
    await rest()

    await tap(editPanelButton(page))
    await cropButton(page).waitFor()
    await rest()

    await tap(cropButton(page))
    await cropBox(page).waitFor()
    await rest()

    const frame = await cropBox(page).boundingBox()
    const handle = middleOf(await cropTopLeft(page).boundingBox())
    await stage.moveTo(handle, { ms: MOVE_MS })
    await stage.press()
    await stage.moveTo(
        {
            x: handle.x + frame.width * CROPPED_SHARE,
            y: handle.y + frame.height * CROPPED_SHARE,
        },
        { ms: DRAG_MS, captureEvery: 5 },
    )
    await stage.release()
    await rest()

    await tap(editDoneButton(page))
    await editDoneButton(page).waitFor({ state: "hidden" })
    const isCropped = (crop) =>
        crop &&
        [crop.x, crop.y].every((start) => Math.abs(start - 0.1) < 0.01) &&
        [crop.w, crop.h].every((size) => Math.abs(size - 0.9) < 0.01)
    const crop = await eventually(() => savedCrop(page, assetId), isCropped)
    expect(isCropped(crop), `the saved crop is ${JSON.stringify(crop)}`)
    await rest()

    await tap(closeDetailButton(page))
    await closeDetailButton(page).waitFor({ state: "hidden" })
    await showWholePage()
    const isShorter = (box) =>
        Math.abs(box.width / box.height - uncropped.width / uncropped.height) <
        0.05
    await eventually(() => firstImage.boundingBox(), isShorter)
    await page.waitForFunction(
        (assetId) =>
            document
                .querySelector(`#assets [data-asset-id="${assetId}"] img`)
                .src.includes("rev"),
        assetId,
    )
    await gridLoaded(page)
    const text = await tile.innerText()
    expect(
        [FOLDER, FOLDER_LOCATION, ".jpg"].every((part) => text.includes(part)),
        `the tile reads ${text}`,
    )
    await rest()

    await tap(page.locator("#locationsTab"))
    await locationRow(page, LOCATION).waitFor()
    await rest()

    const before = await locationCount(page, LOCATION)
    const row = await locationRow(page, LOCATION)
        .locator(".location-name")
        .boundingBox()
    await stage.moveTo(middleOf(await firstImage.boundingBox()), {
        ms: MOVE_MS,
    })
    await dragPhotoTo(
        stage,
        { x: row.x + 60, y: middleOf(row).y },
        { ms: DRAG_MS },
    )
    const target = await dropLocation(page)
    expect(target === LOCATION, `the drop would go to ${target}`)
    await stage.release()

    const after = await eventually(
        () => locationCount(page, LOCATION),
        (now) => now === before + 1,
    )
    expect(after === before + 1, `${LOCATION} holds ${after} photos`)
    const named = await eventually(
        () => tile.innerText(),
        (now) => now.includes(LOCATION),
    )
    expect(
        named.includes(LOCATION) && named.includes(FOLDER_LOCATION),
        `the tile reads ${named}`,
    )
    await noticesGone(page)
    await rest()
}
