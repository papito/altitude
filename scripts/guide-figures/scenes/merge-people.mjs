import {
    click,
    dragPersonTo,
    eventually,
    expect,
    middleOf,
    openDialog,
    openPeopleWithUnmatched,
    peopleOf,
    previewsOf,
    showPeople,
} from "../helpers.mjs"

// The hash of the merge-people.md this was written from: the build fails once that file changes
export const proseHash = "62142fd349b2"

export async function play(stage) {
    const { page } = stage
    await previewsOf(page)
    await openPeopleWithUnmatched(page)
    const [dragged, other] = await peopleOf(page, 2)
    await showPeople(stage, { width: 890, height: 480, above: 12 })
    expect(
        dragged.photos === 1 && other.photos > 1,
        `the first two people are in ${dragged.photos} and ${other.photos} photos, not in one and in more than one`,
    )

    await stage.pointAt(middleOf(dragged.face))
    await stage.capture()
    stage.wait(800)

    await dragPersonTo(stage, middleOf(other.face), { ms: 1200 })
    expect(
        (await openDialog(page)) === null,
        "a dialog opens before the button is released",
    )

    await stage.release()
    const dialog = await eventually(() => openDialog(page), Boolean)
    expect(
        dialog?.people.join() === [dragged.name, other.name].join(),
        `the dialog shows ${dialog?.people.join(" and ")}, not ${dragged.name} and ${other.name}`,
    )
    await stage.capture()
    stage.wait(1600)

    await stage.moveTo(middleOf(dialog.action), { ms: 900 })
    await click(stage)
    await eventually(
        () => openDialog(page),
        (open) => open === null,
    )
    const [first] = await eventually(
        () => peopleOf(page, 1),
        ([person]) => person?.personId === other.personId,
    )
    expect(
        first?.personId === other.personId &&
            first.photos === dragged.photos + other.photos,
        `the list starts with ${first?.name} in ${first?.photos} photos, not with ${other.name} in ${dragged.photos + other.photos}`,
    )

    await stage.capture()
    stage.wait(2800)
}
