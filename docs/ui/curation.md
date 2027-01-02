# Curation modal

The server's side is [Curation](../sequences.md#curation). The component is `js/alpine/components/curation*.js`. `js/`
paths are under `altitude/static/`, templates under `altitude/views/`.

## Do

- **Never recycle a frame on a guess.** Resolve keeps the Picks, and with none it does nothing.
- **Always show two different frames**, the compared-against one on the left. Whatever sets `focusedId` passes over
  `pinnedId` (`neighbourOf`, `stageOf`), and the compared-against frame's own thumbnail does nothing.
- **Leave no set on show once its outcome may be saved**, or it could be acted on twice. Read what is to be shown
  through `reading`, and write through `postWrite`. A failed read, and a write that got no answer, a 502 or a 504
  (`isOutcomeUnknown`), show the unread state, and after such a write the close searches the grid again. Any other error
  answer saved nothing: the set stays, under a snackbar.
- **Run an action in `exclusively` and a move in `move`.** Neither starts while the other is out, and actions run one at
  a time.
- **After an `await`, check `isClosed` before touching the state.** A queue read also checks its token
  (`nextMoveToken`): the latest move wins, and an overtaken one shows and reports nothing.
- **Give every request `Const.http.requestTimeoutMs`**, or one that is never answered leaves Curation busy for good
  (**Requests and a refused session**, `docs/ui/wiring.md`).
- **Update the grid from the answer's `recycled` IDs.** The server can recycle fewer frames than requested.
- **Put `data-app-click-once` on a control that writes, and on no other.** The write replaces what is under the pointer,
  so a double click would act twice. Elsewhere each quick click counts.
- **Swap the set only through `replaceSetHost`.**
- **Name frames and rows by `data-frame-id`, `data-column-frame-id` and `data-rail-sequence-id`**, never by
  `data-asset-id` or `data-app-sequence-id`. The grid stays in the document beneath, and `removeCurateButtons` would
  delete a rail row (**DOM Addressing Convention**, `docs/ui/wiring.md`).
- **Restate no server constant in the client.** The fragment carries them: the opening frames, the live count, the
  measurement's levels and box.
- **Keep the panes' height still while frames are compared.** What comes and goes with a Pick or with focus holds its
  room while empty (`.vacant`, `min-height`), and what takes another's place shares its room (`.same-place`). A label
  that changes with a Pick must not change how the footer wraps: the footer holds the room of Resolve's longest label,
  so a longer one goes there too. Only a photo of another shape changes its pane's height.
- **Name a frame on a button by its side, Left or Right, never by its file** (`curation-stage.js`). A Pick off the stage
  has no side, so count it. A file name shown elsewhere is cut with an ellipsis and given whole in a `title`.
- **Put a rule that needs no DOM into a tested module**, a `curation-*.js` that ESLint keeps DOM-free or
  `common/loupe.js`. The component has no automated test, so check the rest in the browser.

## Ways in

Dispatch `Const.events.curateRequested` on or through `document.body`, from a control offered only to holders of Curate
own or Curate all. Its detail says what opens:

- Nothing: the queue.
- `sequenceId`: that Sequence with every eligible frame, even when the search on show finds only some. With
  `resumeDetail` (the Detail panel's link), the close returns to Asset detail.
- `assetIds`: two or more picked assets in Triage or Browse, through `batchCurateRequested`, which refuses more than
  `MAX_SELECTION`. In Browse it also takes Trash, and nowhere is it offered with Triage off
  (`RequestContext.curatesIn`). The all state has no IDs, so it is not offered there (**Selection**,
  `docs/ui/wiring.md`).

A modified click on the Detail panel's link opens `?curate=<sequenceId>` in a new tab. Keep `openCurationInLocation`
beside the page's first `runSearch()` (`index.scala.html`): it must read the URL before the search's response replaces
it.

## State, stage and queue

- What a binding reads is component data on the shell's root (`x-data="curation"`), which outlives each set. The rest
  stays in the closure of `curation()`: some of it is a byte per pixel, which Alpine must not make reactive.
- Give a Sequence rail row no Alpine binding (`paintRail`, `paintQueueRow` write to it), so a long queue stays cheap.
- The compared-against frame (`pinnedId`) can be replaced but not cleared, by design: that would lose the comparison with
  no way back.
- A reused `<img>` paints the old picture until the new one is in. So a pane hides what it shows while `isPaneLoading`,
  and never shows one frame under another's name.
- A Face's box is in upright pixels, while `asset.width` and `height` are the file header's. Measure a box against the
  shown image's `naturalWidth` and `naturalHeight`.
- A queue row is done once its set is resolved, even if nothing changed or the server still queues it (a Sequence
  bigger than the window).
- A finished set leaves no screen of its own. The next open set shows. With none left, or off the queue, Curation closes
  (`finish`), and the last outcome's Undo moves to a snackbar over the results. Exit shows no such snackbar.
- A `move` that finds no open row stays on the set on show, without wrapping. With no set on show, it wraps as `readSet`
  does after an outcome.

## Writes

A new write follows `resolve`: `exclusively`, `postWrite`, a return if `isClosed`, then `recycledIds` and
`clearedSequenceIds` (what the session leaves changed, net of its Undos), the one undo entry (of the last write that
changed something), `readAhead.forget` for the Sequence, `announceChanged()` (a move announces nothing), and the set
read again, the next one, or the close.

Recycling a stage frame takes a Pick too.

**Two limits in order.** `Const.http.requestTimeoutMs` must stay longer than `Const.Curation.WRITE_LIMIT`, or a write
could commit after the client gave it up (**Write timeouts**, `docs/concurrency.md`). `curation-writes.test.mjs`
compares the client's with its own 45 s, so change that with `WRITE_LIMIT`.

## The close

- Put what a close does in `onClosed`, not `exit()`: Esc and another modal taking over end there too.
- The close never waits for a write that is out, so its search may run before the commit. `curationWriteSettled` reads
  the grid and the counts again once that write settles, and after the snackbar's Undo.
- A write whose new counts the grid's cells cannot tell has the grid search again: by `cellsCannotTell`
  (`js/listeners/curation.js`) or the modal's `searchesAgain`.

## Layout

- The strip under the stage has a group for the Contenders and for each Bundle. Every frame has a cell for each Person, a
  dash where the Person is missing, all of one height, or a Person's crops leave their row.
- The frames' order in the strip is the order they are stepped through, and is `CurationSet.railFrames`.
- The strip shrinks, scrolling, before the photos do. The stage must still be able to shrink, or a header tall with long
  shortcuts pushes the footer out of a low window.
- A pane takes its photo's shape (`--photo-ratio`, set once the photo loads) as far as the height allows, so the file name
  and the problems stand at the photo's own edges.
- The compare label centers between its buttons and the photo's far edge, or the pane's where that is too narrow
  (`comparisonShift`). Move it with `translate` only: a change to its room would change the measurement.
- The two figures share their rows (`subgrid`), so a wrapped caption does not make one photo lower. The right one mirrors
  the left: Keep outside, Trash inside.
- The compared-against photo has a green mark outside each of its four edges, at the photo's edge and not the pane's
  (`--photo-width`, set by `fitStage`). Both photos hold the room of the lower mark. The others stand in the gaps around
  the photo, so keep those wider than a mark.
- The Histograms stand at the two ends of the strip, each under its own side's buttons, and share the width that the strip
  leaves. The strip alone sets the height of that row: a Histogram's own size must not count (`contain: size`), or it
  takes room from the photos.
- Size nothing for the default keys: an account's shortcuts can be any width.
- A shortcut of more than two keys is not written on its button (`ShortcutHints.onButton`). The Keys panel lists every
  row of Curation's, so a new key needs nothing there. While the panel is open, Curation ignores
  its keys, and Escape closes the panel before Curation (`closeKeys`).

## Keys and focus

- A new key is a row of `Shortcuts.rows` (`altitude/src/altitude/core/models/Shortcuts.scala`) and an ID in
  `js/common/shortcuts.js`. It joins `CURATION_SHORTCUTS` and the `once` map of `handleKey`, which ignores repeats: only
  the arrows and the Loupe's steps repeat, or a held key would resolve set after set.
- Tell a registry shortcut by `pressedShortcut` and a fixed key by `keysOf`, never by `event.key` or `event.code` alone:
  layouts differ.
- Enter and Space belong to a focused button or link. So a pointer click hands focus back to `#curation`
  (`refocusAfterPointer`), or the next Enter would press the clicked button again.
- The step buttons at the ends, and Resolve with no frame to keep, are `aria-disabled`, not `disabled`, which would lose
  the focus: the next Enter could then resolve.
- The step buttons pass over the compared-against frame, but the place between them counts it.
- Call `keepFocusInside` on every change of the set: the focused control may have left with the old fragment or been
  disabled.
- The Sequence rail is one Tab stop with a roving `tabindex`. Arrows move focus only, and a press moves the walk. A done
  row is `aria-disabled`, not `disabled`, so it stays focusable.
- The focused frame and the current row are `aria-current`, a switch is `aria-pressed`. A mark on a button is an icon
  with `role="img"` and an `aria-label`, so the button's name says it.

## Loupe, Histogram strips and Clipping

Keep these modules free of Curation: the Edit panel uses the last two (**Edit panel**, `docs/ui/detail.md`).

- **Loupe** (`attachLoupe`, `js/common/loupe.js`). Its host calls `refresh()` after anything that changes the pixels
  under a resting pointer (a transform, a resize, a load once Alpine shows the image), and `detach()` when the images
  go. It sizes the lens in CSS with no `display` rule, which would beat `hidden`, and hides the lens while its pane
  loads.
- **Histogram strips** (`includes/histogram`). A strip is the Clipping blink's switch: the Alpine component around it
  provides `clippingBlink` and `toggleClippingBlink()`, and hiding the strips turns the blink off. On the stage it draws
  the import's measurement, not the image, relative to the frame's own tallest bin, so put a pair through
  `onSharedScale`.
- **Clipping** (`readClipping`, `js/common/clipping.js`) samples as `ImageMeasurement` does: change both together. A new
  layer over the picture takes the zoom's transform in `applyZoom`. A label goes in `.pane`, which no zoom moves.
