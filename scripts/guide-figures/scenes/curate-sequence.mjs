import {
    click,
    closeCuration,
    eventually,
    expect,
    framesOf,
    middleOf,
    navCounts,
    openCuration,
    pressShortcut,
    previewsOf,
    sequencesLeft,
    showCurationStage,
} from "../helpers.mjs"

// The hash of the curate-sequence.md this was written from: the build fails once that file changes
export const proseHash = "6918d3c936fa"

export const view = "?view=triage"

export const hint =
    "{keep-left} or {keep-right} to keep a frame, {resolve} to move the rest to Trash"

export async function play(stage) {
    const { page } = stage
    await previewsOf(page)
    const before = await navCounts(page)
    const twoNewFrames = (shown) => (frames) =>
        frames.length === 2 &&
        frames.every(({ frame }) => !shown.includes(frame))
    const framesAfter = (shown) =>
        eventually(
            () => framesOf(page),
            twoNewFrames(shown.map(({ frame }) => frame)),
        )

    await openCuration(page)
    const skipped = await framesAfter([])
    await pressShortcut(stage, "next-sequence")
    const [left, right] = await framesAfter(skipped)
    const sequences = await sequencesLeft(page)
    await showCurationStage(stage, { below: 136 })
    expect(
        right?.problems.join() === "Blurry" && !left.isPick && !right.isPick,
        `the right frame is marked ${right?.problems.join(", ") || "with nothing"}, or a frame is marked Keep`,
    )

    const keep = middleOf(left.keep)
    await stage.pointAt({ x: keep.x, y: keep.y + 50 })
    await stage.capture()
    stage.wait(1200)

    await stage.moveTo(keep, { ms: 600 })
    await click(stage)
    const picks = await eventually(
        async () => (await framesOf(page)).map(({ isPick }) => isPick).join(),
        (marked) => marked === "true,false",
    )
    expect(
        picks === "true,false",
        "the click on Keep Left does not mark only the left frame",
    )
    await stage.capture()
    stage.wait(1400)

    await pressShortcut(stage, "resolve")
    const next = await framesAfter([left, right])
    expect(
        next.length === 2 && (await sequencesLeft(page)) === sequences - 1,
        "the stage does not show two other frames, or Curation does not count one Sequence fewer",
    )
    await stage.capture()
    stage.wait(2800)

    await pressShortcut(stage, "keep-right")
    await pressShortcut(stage, "keep-left")
    const marked = await eventually(
        () => framesOf(page),
        (frames) => frames.every(({ isPick }) => isPick),
    )
    expect(
        marked.every(({ isPick }) => isPick),
        "the Keep Left and Keep Right shortcuts do not mark both frames, but the hint says they do",
    )
    await closeCuration(page)
    const after = await eventually(
        () => navCounts(page),
        ({ trash }) => trash === before.trash + 1,
    )
    expect(
        after.triage === before.triage - 1 && after.trash === before.trash + 1,
        `Triage and the Trash went from ${before.triage} and ${before.trash} photos to ${after.triage} and ${after.trash}`,
    )
}
