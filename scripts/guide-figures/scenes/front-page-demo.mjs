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
    detailPeople,
    detailPanelButton,
    dockDetailPanel,
    dragPhotoTo,
    dragTo,
    draggedCount,
    dropLocation,
    editDoneButton,
    editPanelButton,
    eventually,
    expect,
    fieldValue,
    fieldOption,
    folderCount,
    folderNameBox,
    gridLoaded,
    hasTab,
    hideKeyLegends,
    imagesLoaded,
    intersects,
    latestVersion,
    locationCount,
    locationRow,
    middleOf,
    namedPeople,
    navCounts,
    noticesGone,
    openDetail,
    openFolder,
    personChangeButton,
    personNameInput,
    personRenameOption,
    personRow,
    pickedIds,
    previewAt,
    previewsOf,
    setFieldValues,
    showDetailAlone,
    showEmptyFields,
    showInTiles,
    sortTriage,
    tileOf,
    toggleDetailPanel,
    turnOffFeature,
    waitForPickedCount,
    waitForPreviews,
} from "../helpers.mjs"

export const proseHash = "be484f53ac6f"

export const maxBytes = 3_000_000

const FOLDER = "Sophie’s Graduation"
const FOLDER_LOCATION = "Central Park"
const LOCATION = "The Family Cabin"
const PERSON = "Lydia"
const NOTE =
    "The horse nearby was seriously obnoxious, never again this location."
const FIELDS = [
    {
        name: "Occasion",
        fieldType: "keyword",
        color: "red",
        presets: ["Wedding", "Graduation", "Birthday"],
    },
    {
        name: "Priority",
        fieldType: "number",
        color: "orange",
        presets: Array.from({ length: 10 }, (_, i) => String(i + 1)),
    },
    { name: "Notes", fieldType: "text" },
]

const REST_MS = 1000
const MOVE_MS = 700
const DRAG_MS = 700
const CROPPED_SHARE = 0.1
const PICKED = 6

export async function setUp(page) {
    await sortTriage(page)
    await turnOffFeature(page, "albums")
    await addFields(page, FIELDS)
    await showInTiles(page, ["fileName", "folderPath", "location"])
    await openFolder(page, FOLDER, { count: await folderCount(page, FOLDER) })
    await openDetail(page)
    await toggleDetailPanel(page)
    await dockDetailPanel(page, "left")
    await setFieldValues(page, [{ name: "Notes", value: NOTE }])
    await showEmptyFields(page)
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
    expect(!(await hasTab(page, "albums")), "the explorer has an Albums tab")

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
    await page.locator("#imageDetailStage > img").waitFor()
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
    const noted = await values({ Notes: NOTE })
    expect(noted.Notes === NOTE, `the Notes Field holds ${noted.Notes}`)
    expect(
        (await personRow(page).count()) === 1 &&
            (await namedPeople(page)) === 0,
        "the photo does not show one person with no name",
    )
    await rest()

    await tap(personRow(page))
    await personChangeButton(page).waitFor()
    await rest()
    await tap(personChangeButton(page))
    await personNameInput(page).fill(PERSON)
    await personRenameOption(page).waitFor()
    await rest()
    await tap(personRenameOption(page))
    const people = await eventually(
        () => detailPeople(page),
        (names) => names.join() === PERSON,
    )
    expect(people.join() === PERSON, `the photo's people are ${people}`)
    await noticesGone(page)
    await rest()

    const choose = async (field, preset) => {
        await tap(fieldValue(page, field))
        const option = fieldOption(page, field, preset)
        await option.waitFor()
        await rest()
        await tap(option)
        await values({ [field]: preset })
        await rest()
    }
    await choose("Occasion", "Graduation")
    await choose("Priority", "8")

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

    const original = await latestVersion(page, assetId)
    await tap(editDoneButton(page))
    await editDoneButton(page).and(page.locator(":disabled")).waitFor()
    const isCropped = (latest) =>
        latest.version === original.version + 1 &&
        ["uprightWidth", "uprightHeight"].every(
            (side) => Math.abs(latest[side] / original[side] - 0.9) < 0.01,
        )
    const latest = await eventually(
        () => latestVersion(page, assetId),
        isCropped,
    )
    expect(
        isCropped(latest),
        `the latest version is ${JSON.stringify(latest)}`,
    )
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
                .src.includes("?c="),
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

    const previews = await previewsOf(page)
    const first = previews[0]
    const last = previews[PICKED - 1]
    await stage.moveTo(
        { x: first.x + first.width * 0.3, y: first.y + first.height * 0.3 },
        { ms: MOVE_MS },
    )
    await page.keyboard.down("Shift")
    await dragTo(
        stage,
        { x: last.x + last.width * 0.6, y: last.y + last.height * 0.6 },
        { ms: DRAG_MS },
    )
    const touched = previews
        .filter((preview) => intersects(preview, stage.box))
        .map((preview) => preview.assetId)
    expect(
        touched.join() ===
            previews
                .slice(0, PICKED)
                .map((preview) => preview.assetId)
                .join(),
        `the box touches ${touched.length} photos, not the first ${PICKED}`,
    )
    await stage.release()
    await page.keyboard.up("Shift")
    await waitForPickedCount(page)
    const picked = await pickedIds(page)
    expect(
        picked.join() === touched.join(),
        `the photos selected (${picked.length}) are not the ones the box touches (${touched.length})`,
    )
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
    const moving = await draggedCount(page)
    expect(
        moving === PICKED,
        `the dragged photo says that ${moving} are moving`,
    )
    const target = await dropLocation(page)
    expect(target === LOCATION, `the drop would go to ${target}`)
    await stage.release()

    const after = await eventually(
        () => locationCount(page, LOCATION),
        (now) => now === before + PICKED,
    )
    expect(after === before + PICKED, `${LOCATION} holds ${after} photos`)
    const named = await eventually(
        () => tile.innerText(),
        (now) => now.includes(LOCATION),
    )
    expect(
        named.includes(LOCATION) && !named.includes(FOLDER_LOCATION),
        `the tile reads ${named}`,
    )
    await noticesGone(page)
    await rest()
}
