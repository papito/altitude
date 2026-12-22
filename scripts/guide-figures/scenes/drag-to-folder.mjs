import {
    dragPhotoTo,
    draggedCount,
    dropFolder,
    eventually,
    expect,
    folderCount,
    folderNameBox,
    middleOf,
    openFolder,
    pickedIds,
    previewAt,
    previewsOf,
    showExplorerAndGrid,
    waitForPickedCount,
} from "../helpers.mjs"

// The hash of the drag-to-folder.md this was written from: the build fails once that file changes
export const proseHash = "f2ee2d486d58"

const FROM = "Family Road Trip"
const TO = "Summer Vacation in Lake Tahoe"
const MOVED = 3

export async function play(stage) {
    const { page } = stage
    await previewsOf(page)
    const counts = async () => ({
        from: await folderCount(page, FROM),
        to: await folderCount(page, TO),
    })
    const before = await counts()

    await openFolder(page, FROM, { count: before.from })
    for (let index = 0; index < MOVED; index++) {
        await previewAt(page, index).click({ modifiers: ["Shift"] })
    }
    await waitForPickedCount(page)
    const previews = await previewsOf(page)
    const picked = await pickedIds(page)
    await showExplorerAndGrid(stage, { height: 480 })

    const name = await folderNameBox(page, TO)
    const end = { x: name.x + 60, y: middleOf(name).y - 20 }
    expect(
        picked.length === MOVED && picked.includes(previews[1].assetId),
        `${picked.length} photos are selected, not ${MOVED} with the dragged one among them`,
    )

    await stage.pointAt(middleOf(previews[1]))
    await stage.capture()
    stage.wait(800)

    await dragPhotoTo(stage, end, { ms: 1600 })
    const held = {
        count: await draggedCount(page),
        folder: await dropFolder(page),
        photos: (await previewsOf(page)).length,
    }
    expect(
        held.count === MOVED,
        `the dragged photo says that ${held.count} are moving, not ${MOVED}`,
    )
    expect(
        held.folder === TO,
        `the drop would go to ${held.folder}, not to ${TO}`,
    )
    expect(
        held.photos === before.from,
        "photos leave the grid before the button is released",
    )

    await stage.release()
    const left = await eventually(
        () => previewsOf(page),
        (photos) => photos.length === before.from - MOVED,
    )
    expect(
        left.length === before.from - MOVED &&
            left.every(({ assetId }) => !picked.includes(assetId)),
        `the grid holds ${left.length} photos: it should hold ${before.from - MOVED}, and none of the moved ones`,
    )
    const moved = ({ from, to }) =>
        from === before.from - MOVED && to === before.to + MOVED
    const after = await eventually(counts, moved)
    expect(
        moved(after),
        `the folders went from ${before.from} and ${before.to} photos to ${after.from} and ${after.to}`,
    )

    await stage.capture()
    stage.wait(2800)
}
