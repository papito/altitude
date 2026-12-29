import {
    addFields,
    click,
    closeDetail,
    detailFields,
    detailLayout,
    detailPeople,
    dockDetailPanel,
    eventually,
    expect,
    fieldInput,
    fieldSaveButton,
    fieldValue,
    imagesLoaded,
    middleOf,
    namePerson,
    openDetail,
    quickSearch,
    setFieldValues,
    showDetail,
    toggleDetailPanel,
} from "../helpers.mjs"

export const proseHash = "52d1c1081107"

export const viewport = { width: 960, height: 720 }

const PHOTO = "75-artist-looking-at-her-canvas"
const PERSON = "Lydia"
const PRINTS = "Number of prints"
const FIELDS = [
    {
        name: "Notes",
        fieldType: "text",
        value: "Artist looking at her canvas",
        shown: "Artist looking at her canvas",
    },
    {
        name: "Prints ordered",
        fieldType: "boolean",
        value: "true",
        shown: "Yes",
    },
    { name: PRINTS, fieldType: "number", value: "3", shown: "3" },
]

export async function play(stage) {
    const { page } = stage
    await addFields(page, FIELDS)
    await quickSearch(page, PHOTO, { count: 1 })
    await openDetail(page)
    await toggleDetailPanel(page)
    await setFieldValues(page, FIELDS)
    await namePerson(page, PERSON)
    await dockDetailPanel(page, "left")
    await closeDetail(page)
    await openDetail(page)

    const holdsValues = (fields) =>
        Object.keys(fields).length === FIELDS.length &&
        FIELDS.every(({ name, shown }) => fields[name] === shown)
    const fields = await eventually(() => detailFields(page), holdsValues)
    expect(
        holdsValues(fields),
        `the Fields section holds ${JSON.stringify(fields)}`,
    )
    const people = await eventually(
        () => detailPeople(page),
        (names) => names.length > 0,
    )
    expect(
        people.join() === PERSON,
        `the People section shows ${people.join(", ") || "no one"}, not ${PERSON}`,
    )
    await imagesLoaded(page)
    const { panel, image } = await detailLayout(page)
    expect(
        panel && panel.x + panel.width <= image.x,
        "the Detail panel is not open on the left of the photo",
    )
    const showPageBehind = await showDetail(stage)

    await stage.pointAt(middleOf(image))
    await stage.capture()
    stage.wait(800)

    const value = await fieldValue(page, PRINTS).boundingBox()
    await stage.moveTo({ x: value.x + 15, y: middleOf(value).y }, { ms: 900 })
    await click(stage)
    await fieldInput(page, PRINTS).waitFor()
    await stage.capture()
    stage.wait(600)

    await fieldInput(page, PRINTS).fill("4")
    const save = fieldSaveButton(page, PRINTS)
    expect(
        (await fieldInput(page, PRINTS).inputValue()) === "4" &&
            (await save.isVisible()),
        "the input does not hold 4 with a Save button",
    )
    await stage.capture()
    stage.wait(1000)

    await stage.moveTo(middleOf(await save.boundingBox()), { ms: 600 })
    await click(stage)
    await fieldValue(page, PRINTS).waitFor()
    expect(
        (await fieldValue(page, PRINTS).innerText()) === "4" &&
            Boolean((await detailLayout(page)).panel),
        "the row does not show 4, or Asset detail has closed",
    )
    await stage.capture()
    stage.wait(3000)

    await showPageBehind()
    await closeDetail(page)
    await openDetail(page)
    const saved = await eventually(
        () => detailFields(page),
        (held) => held[PRINTS] === "4",
    )
    expect(saved[PRINTS] === "4", `the photo has ${saved[PRINTS]} prints`)
}
