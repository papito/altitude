import {
    columnsOf,
    dragTo,
    expect,
    intersects,
    pickedIds,
    previewAt,
    previewsOf,
    showResults,
    waitForPickedCount,
} from "../helpers.mjs"

// The hash of the select-drag.md this was written from: the build fails once that file changes
export const proseHash = "161881f5ec46"

export const hint = {
    keys: ["Shift", "Click"],
    after: "to select one photo",
}

export async function play(stage) {
    const { page } = stage
    const previews = await previewsOf(page)
    await showResults(stage, { height: 640 })

    const columns = columnsOf(previews)
    const first = previews[0]
    const secondOfSecondRow = previews[columns + 1]
    const start = {
        x: (stage.clip.x + first.x) / 2,
        y: first.y + 10,
    }
    const end = {
        x: secondOfSecondRow.x + secondOfSecondRow.width * 0.62,
        y: secondOfSecondRow.y + secondOfSecondRow.height * 0.66,
    }

    await stage.pointAt(start)
    await stage.capture()
    stage.wait(800)

    await dragTo(stage, end, { ms: 1800 })

    const touched = previews
        .filter((preview) => intersects(preview, stage.box))
        .map(({ assetId }) => assetId)
    expect(
        touched.length === 4 && columns > 2,
        "the box does not touch four photos, or the grid has fewer than three columns",
    )
    expect(
        (await pickedIds(page)).length === 0,
        "the app selects photos before the button is released",
    )

    await stage.release()
    await waitForPickedCount(page)
    const picked = await pickedIds(page)
    expect(
        picked.join() === touched.join(),
        `the photos selected (${picked.length}) are not the ones the box touches (${touched.length})`,
    )

    await stage.capture()
    stage.wait(2800)

    await previewAt(page, columns - 1).click({ modifiers: ["Shift"] })
    expect(
        (await pickedIds(page)).length === picked.length + 1,
        "Shift+click does not select one photo, but the hint says it does",
    )
}
