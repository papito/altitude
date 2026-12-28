# Curation modal

The modal's state, its asynchronous reads and writes, and its effect on the grid. The server's side is
[Curation](../sequences.md#curation). JavaScript paths are relative to `altitude/static/`, and templates to
`altitude/views/`.

## Do

- **Never recycle a frame on a guess.** Resolve keeps `keepIds`: the Picks, else the one frame alone on the stage, else
  nothing, and then it does nothing. With no Pick, Enter on a lone frame recycles every other, so only the user leaves
  one frame alone, by focusing the pinned one (**Two frames on the stage**).
- **Leave no set on show once its outcome may be saved**, or it could be acted on twice. Every read goes through
  `reading` and every write through `postWrite`: a failed read, and a write with no answer, show the unread state.
- **Run an action in `exclusively` and a move in `move`.** Neither starts while the other is out, and actions run one at
  a time.
- **After an `await`, check `isClosed` before touching the state**, and in a queue read the move's token too. A late
  answer is dropped.
- **Give every request `Const.http.requestTimeoutMs`.** Neither `http/client.js` nor htmx sets a timeout, and a request
  that is never answered would leave Curation busy for good (`loadCurationShell` shows it for `htmx.ajax`).
- **Update the grid from the answer's `recycled` IDs.** The server can recycle fewer frames than requested.
- **Put `data-app-click-once` on a control that writes.** The write replaces what is under the pointer, so a double
  click's later click would land on the next set's Keep all or the next Bundle's Trash. Leave it off every other
  control, where each quick click counts.
- **Swap the set only through `replaceSetHost`**, which destroys the old fragment's Alpine trees first. Otherwise its
  loops run once more on the new set's state.
- **Name frames, columns and rows by Curation's own attributes**: `data-frame-id`, `data-column-frame-id`,
  `data-rail-sequence-id`. The grid is still in the document beneath, and its lookups by `data-asset-id` and
  `data-app-sequence-id` would find Curation's elements: `removeCurateButtons` would delete a rail row
  (**DOM Addressing Convention**, `docs/ui/wiring.md`).
- **Restate no server constant in the client.** The opening frames, the frames' order, the Sequence's live count and the
  measurement's levels and box come on the fragment.
- **Keep the panes' height still while frames are compared.** What comes and goes with a Pick or with focus holds its
  room while empty (`.vacant`), as the footer's album note and Undo do. A label that changes with a Pick must not change
  how the footer wraps, so the footer holds the room of Resolve's longest one: a longer label goes there too.
- **Name a frame on a button by its side, Left or Right, never by its file** (`curation-stage.js`). A Pick off the stage
  has no side, so it is counted.
- **Cut a file name short with an ellipsis, and give it whole in a `title`.**
- **Put a rule that needs no DOM into a tested module**, one of the `curation-*.js` that ESLint keeps free of the DOM or
  the exported arithmetic of `common/loupe.js`. The modal has no automated test, so the rest is checked in the browser.

## Ways in

Dispatch `Const.events.curateRequested` on or through `document.body`, from a control offered to holders of Curate own or
Curate all alone. Its detail says what Curation opens on:

- Nothing: the queue.
- `sequenceId`: that Sequence, with every eligible frame, even when the search on show finds only some. The Detail
  panel's link adds `resumeDetail`, to return to Asset detail on close.
- `assetIds`: a selection of at least two picked assets in Triage. The all state (**Selection**, `docs/ui/wiring.md`)
  has no IDs, so it is not offered there.

A modified click on the Detail panel's link opens a new tab with `?curate=<sequenceId>`. Call `openCurationInLocation`
once the page has started its first search, since that search replaces the URL.

## State and fragments

- The state is on the shell's root (`x-data="curation"`), so it outlives each set. The server renders the set, `showSet`
  reads its frames from the rail items' `data-*`, and the fragment's bindings read the state back.
- What no binding reads (Clipping masks, Histogram paths, the Loupe, remembered views, the move token) is closure state
  in `curation()`, not component data: some of it is a byte per pixel, which Alpine must not make reactive.
- A row of the Sequence rail has no Alpine binding. `paintRail` and `paintQueueRow` write to the rows directly, so a
  long queue costs nothing per move.

## Two frames on the stage

The server picks the opening pair (`CurationSet.openingFrames`), so a set opens with nothing to keep until there is a
Pick. What keeps the stage at two:

- Pinning moves focus on to another frame. There is no unpinning, by design: it would lose the comparison with no way
  back.
- A set read again after a recycling or its Undo takes a `view` (pinned, focused, Picks, zoom), kept as far as its
  frames remain. A role whose frame is gone never falls back to the frame the other role holds (`stageOf`).
- An Undo makes a recycled Pick a Pick again (`viewAfterUndo`), or the next Resolve would recycle it once more.

Two traps for any pane whose image changes:

- A reused `<img>` paints the old picture until the new one is in. So a pane hides its image from the change until
  `load` or `error`, and never shows one frame under another's name. An event can also belong to a source the pane has
  already left: `onImageSettled` passes over it while the image is not `complete`.
- A Face's box is in upright pixels, while `asset.width` and `height` come from the file's header. Measure a box against
  the shown image's `naturalWidth` and `naturalHeight`.

## Walking the set

A row of the queue is done once its set is resolved or kept, even if Keep all changed nothing, or once its Sequence
answers with no content. A Sequence bigger than the window can still be in the queue then, and Triage offers it again once
Curation closes. An Undo reopens the row.

- **A finished set leaves no screen of its own.** The next open set shows. With none left, or off the queue, Curation
  closes (`finish`), and the last outcome's Undo moves to a snackbar over the results (`undoFromResults`). Exit shows no
  such snackbar.
- **Only two states show no set**: a failed read, and too few frames with no outcome to undo.
- **The latest move wins.** A move highlights its row at once, before the read answers. Each queue read takes a new token
  and aborts the one before (`nextMoveToken`), and an overtaken read shows and reports nothing.
- **Only the move after an outcome wraps to the top.** Any other move that finds no open row stays on the set on show.
  With no set on show it reads on as after an outcome, so the walk never stays unread on a done row.
- **Each set is rendered once.** The next open row's set is read ahead (`curation-read-ahead.js`), so a new write that
  changes a Sequence must `forget` it.

## Writes and what they leave

Follow the write lifecycle used by `endSet`, `recycleFrames` and `undo`:

1. `exclusively` around it, and `postWrite` for the request.
2. A return if `isClosed`, before anything else.
3. `recycledIds` and `clearedSequenceIds` brought up to date from the answer. They hold what the session leaves changed,
   net of its Undos, for the grid beneath.
4. The undo entry set. There is one, the last mutation's, with the Sequence of its set.
5. `readAhead.forget` for that Sequence.
6. `announceChanged()`, which refreshes the counts. A move announces nothing.
7. The set read again, the next one, or the close.

Recycling a Bundle leaves its Picks in place, while recycling a stage frame works on a Pick too. **Stack** makes the
focused frame the primary, whatever the Picks.

**Which failure saved nothing.** An answer of the server's own, a refusal or the busy library's 409, saved nothing, so
the set stays on show under a snackbar. With no answer, or a gateway's 502 or 504, the write may have been saved
(`isOutcomeUnknown`): no set stays on show, Try again reads the set again, and the close searches the grid again.

**Two limits in order.** The client's `Const.http.requestTimeoutMs` must stay longer than the server's
`Const.Curation.WRITE_LIMIT` (**Write timeouts**, `docs/concurrency.md`), or a write could commit after the client gave it
up. `curation-writes.test.mjs` compares the client's with a 45 s of its own, so a change of `WRITE_LIMIT` changes the test
too.

## What the close does

The component watches the active host, so Exit, Esc and another modal taking over all end in `onClosed`. It never waits
for a write that is still out. `js/listeners/curation.js` outlives the shell and acts on three events:

| Event | Sent | Effect |
|---|---|---|
| `curationChanged` | After each saved write | The counts are read again |
| `curationClosed` | At the close, with `recycledIds`, `clearedSequenceIds`, and `searchesAgain` where a write's outcome is unknown or a set was stacked | The Selection is reset, or the next one would add to it. Recycled cells and cleared Sequences' Curate buttons leave the grid, or the grid searches again. Asset detail comes back if Curation opened over it |
| `curationWriteSettled` | By the closed session, once a write that was out at the close settles, saved or not, and after the snackbar's Undo | The grid and the counts are read again: the search the close ran may have come before the commit |

- Asset detail resumes on the asset it left, or on the nearest remaining cell if that was recycled. Wait for a replacement
  grid before finding the cell, and leave Asset detail closed if another modal has taken over.
- The grid searches again where its cells cannot tell the counts (`cellsCannotTell`): on the map, for a recycled frame
  with no cell or whose Stack hid others, and under Curate own alone. A new count that does not follow from the cells
  joins that test.

## Layout

`#curation` is the size container, and `#curationCompare` a second one for the width of the stage.

- **The face strip gives way before the photos.** The stage's height starts from a share of the shell's, and the strip
  shrinks to nothing, scrolling, before the stage does. The stage can still shrink, or a header tall with long shortcuts
  would push the footer out of a low window.
- **The two figures share their rows** (`subgrid`), so a caption that wraps under one photo does not make it lower than the
  other.
- **The account's keys can be any width**, so the header measures whether the key hints fit beside its buttons
  (`fitKeyHints`), and the captions and the footer wrap by what they hold. Observe neither the header nor the hints for
  it: `fitKeyHints` resizes them, and the observer would loop.
- **A shortcut of more than two keys is not written on its button** (`ShortcutHints.onButton`): the key hints list it. A new
  button with a shortcut joins `offButtons` in the shell's template.

## Keys and focus

- `handleKey` listens on `document` while Curation is the active host, so the keys work on when the focused control
  leaves with its fragment. A new key is a shortcut of the registry (`SHORTCUTS.md`), in `CURATION_SHORTCUTS` and its
  `once` map, which ignores repeats: only the arrows and the Loupe's steps repeat, or a held key would resolve set
  after set.
- Tell a press by `pressedShortcut`, never by `event.key` or `event.code` alone. It handles the other scripts, AZERTY's
  shifted digits and the symbols that Shift types.
- Enter and Space belong to a focused button or link. So a pointer click hands focus back to `#curation`
  (`refocusAfterPointer`), or the next Enter would press the clicked button again rather than resolve.
- Every change of the set calls `keepFocusInside`, since the focused control may have left with the old fragment or been
  disabled.
- The Sequence rail is one Tab stop with a roving `tabindex` (`paintRailTabStop`). The arrows move focus among its rows,
  and the walk moves only when a row is pressed. A done row is `aria-disabled`, not `disabled`, so it stays focusable.
- The focused frame and the current row are `aria-current`, a switch is `aria-pressed`. A mark on a button (Pinned,
  Keep, a done row's check) is an icon with `role="img"` and an `aria-label`, so the button's name says it while it
  shows.

## Loupe, Histogram strips and Clipping

These modules know nothing of Curation. The Edit panel uses the last two (**Edit panel**, `docs/ui/detail.md`).

**Loupe.** `attachLoupe` (`js/common/loupe.js`) draws a lens over each pane it is given. Its host:

- calls `refresh()` after anything that changes the pixels under a resting pointer (a transform, a resize, or a load,
  one tick later, once Alpine shows the image), and `detach()` before the images go;
- sizes the lens in CSS and writes no `display` on it, since `hidden` hides it;
- hides the lens while its pane loads, as it still holds the picture before.

**Histogram strips.** `includes/histogram` is the one markup. It is the Clipping blink's switch, so the Alpine component
around it provides `clippingBlink` and `toggleClippingBlink()`, and hiding the strips turns the blink off. A strip on
the stage draws the import's measurement, not the image. Its bytes are relative to the frame's own tallest bin, so two
strips side by side go through `onSharedScale`, or their heights do not compare.

**Clipping.** `readClipping` (`js/common/clipping.js`) classes an image's pixels in the browser, sampled as
`ImageMeasurement` samples them: change both together. The stage reads only while the blink is on, and paints a mask only
if the set, the source and the blink are still the same once the read is in. A layer that lies over the picture, as the
mask does, takes the zoom's transform with it (`applyZoom`). A label goes in `.pane`, which no zoom moves.
