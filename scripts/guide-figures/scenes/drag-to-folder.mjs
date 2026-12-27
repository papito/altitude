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
} from "../helpers.mjs"

export const proseHash = "c8848b002300"

const FROM = "Family Road Trip"
const TO = "Summer Vacation in Lake Tahoe"

export async function play(stage) {
    const { page } = stage
    await previewsOf(page)
    const counts = async () => ({
        from: await folderCount(page, FROM),
        to: await folderCount(page, TO),
    })
    const before = await counts()

    await openFolder(page, FROM, { count: before.from })
    const previews = await previewsOf(page)
    const dragged = previews[1]
    await showExplorerAndGrid(stage, { height: 480 })

    const name = await folderNameBox(page, TO)
    const end = { x: name.x + 60, y: middleOf(name).y }
    const picked = await pickedIds(page)
    expect(
        picked.length === 0,
        `${picked.length} photos are selected before the drag`,
    )

    await stage.pointAt(middleOf(dragged))
    await stage.capture()
    stage.wait(800)

    await dragPhotoTo(stage, end, { ms: 1600 })
    const held = {
        count: await draggedCount(page),
        folder: await dropFolder(page),
        photos: (await previewsOf(page)).length,
    }
    expect(
        held.count === null,
        `the dragged photo says that ${held.count} are moving`,
    )
    expect(
        held.folder === TO,
        `the drop would go to ${held.folder}, not to ${TO}`,
    )
    expect(
        held.photos === previews.length,
        "photos leave the grid before the button is released",
    )

    await stage.release()
    const left = await eventually(
        () => previewsOf(page),
        (photos) => photos.length === previews.length - 1,
    )
    expect(
        left.length === previews.length - 1 &&
            left.every(({ assetId }) => assetId !== dragged.assetId),
        `the grid holds ${left.length} photos: it should hold ${previews.length - 1}, without the moved one`,
    )
    const moved = ({ from, to }) =>
        from === before.from - 1 && to === before.to + 1
    const after = await eventually(counts, moved)
    expect(
        moved(after),
        `the folders went from ${before.from} and ${before.to} photos to ${after.from} and ${after.to}`,
    )

    await stage.capture()
    stage.wait(2800)
}
