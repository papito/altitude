# Curation modal

**Curation modal**: where a person keeps the best frames of a Curation set and recycles the rest. Read this before
changing `js/alpine/components/curation*.js`, `js/listeners/curation.js`, `js/common/loupe.js`, `histogram.js` or
`clipping.js`, the `htmx/curation*` templates or their CSS. What the user sees, with the layout, the key table and the
moves, is Part 2 of [curation-batch-detection.md](../curation-batch-detection.md); what sorts a set and what an outcome
writes is **Curation** (`docs/sequences.md`). JS and CSS paths are under `altitude/static/`, templates under
`altitude/views/`, and a method named without a file is in `js/alpine/components/curation.js`.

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
- **Believe the answer, not the request.** What was recycled is the answer's `recycled`, which can be less than was
  asked. `undo` is sealed on the server: hold it and post it back unread.
- **Put `data-app-click-once` on a control that writes.** The write replaces what is under the pointer, so a double
  click's later click would land on the next set's Keep all or the next Bundle's Recycle. Leave it off every other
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
  room while empty, as the footer's album note and the focused pane's edge do.
- **Keep the tested modules free of the DOM**: `curation-input.js`, `curation-read-ahead.js`, `curation-stage.js`,
  `curation-writes.js` and `common/histogram.js`, with the exported arithmetic of `common/loupe.js`. They run under Node
  (`make test-js`). The modal has no automated test, so a rule that needs no DOM goes into such a module, and the rest
  is checked in the browser.
- **Keep the style guide's Badges & states section current.** It shows the notice, the chip, a Bundle's row and the
  Sequence rail's rows. The pane's tag and the keep hint are scoped to the set, so only its text covers them.

## Ways in

Every way in dispatches `Const.events.curateRequested`, which must reach the body, with its entry: nothing for the
queue, `{ sequenceId }` for one Sequence, or `{ assetIds }` for a selection. `js/listeners/curation.js` then loads a new
shell, so each open starts with every row open and no Undo. A new way in shows for a Curate Permission alone, as the
routes refuse anyone else (**Controls follow Permissions**, `docs/ui/pages.md`).

The Detail panel's row adds `resumeDetail`, the place where Asset detail comes back on the close. A modified click opens
its link in a new tab instead, with `?curate=<sequenceId>`. The page script calls `openCurationInLocation` right after
it starts the first search, since that search drops the parameter from the URL.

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
  back. Focusing the pinned frame shows it alone, and moving away brings the pair back.
- A set read again after a recycling or its Undo takes a `view` (pinned, focused, Picks, zoom), kept as far as its
  frames remain. A role whose frame is gone never falls back to the frame the other role holds (`stageOf`).

A recycling's Undo also makes its recycled Picks Picks again (`viewAfterUndo`), or Enter would recycle them.

Two traps for any pane whose image changes:

- A reused `<img>` paints the old picture until the new one is in. So a pane hides its image from the change until
  `load` or `error`, and never shows one frame under another's name. An event can also belong to a source the pane has
  already left: `onImageSettled` passes over it while the image is not `complete`.
- A Face's box is in upright pixels, while `asset.width` and `height` come from the file's header. Measure a box against
  the shown image's `naturalWidth` and `naturalHeight`.

## Walking the set

On the queue, the walk goes through the open rows of the Sequence rail and passes over the done ones. Part 2 says what
makes a row done and has the moves one by one; a change keeps these:

- **The latest move wins.** N, P and a click on a row highlight their row at once, before the read answers. Each queue
  read takes a new token and aborts the one before (`nextMoveToken`), and an overtaken read shows and reports nothing.
- **Only the move after an outcome wraps to the top**, and the end state shows only when every row is done. Any other
  move that finds no open row stays on the set on show. With no set on show it reads on as after an outcome, so the walk
  never stays unread on a done row.
- **Each set is rendered once.** The next open row's set is read ahead and shown when the walk gets there, and a move
  that reaches a row whose read is still out waits for that read. The set is read afresh once it is a minute old or its
  Sequence was written to.

## Writes and what they leave

A new write needs all of these, as `settle`, `recycleFrames` and `undo` have them:

1. `exclusively` around it, and `postWrite` for the request.
2. A return if `isClosed`, before anything else.
3. `recycledIds` and `clearedSequenceIds` brought up to date from the answer. They hold what the session leaves changed,
   net of its Undos, for the grid beneath.
4. The undo entry set. There is one, the last mutation's, with the Sequence of its set.
5. `readAhead.forget` for that Sequence.
6. `announceChanged()`, which refreshes the counts. A move announces nothing.
7. The set read again, the next one, or a state with no set.

**Which failure saved nothing.** An answer of the server's own, a refusal or the busy library's 409, saved nothing, so
the set stays on show under a snackbar. With no answer, or a gateway's 502 or 504, the write may have been saved
(`isOutcomeUnknown`): no set stays on show, Try again reads the set again, and the close searches the grid again.

**Two limits in order.** The server gives a write up after `Const.Curation.WRITE_LIMIT` (45 s), saving nothing
(**Write timeouts**, `docs/concurrency.md`), and the client after `Const.http.requestTimeoutMs` (60 s). The client's
must stay the longer, or a write could commit after the client gave it up. `curation-writes.test.mjs` compares the
client's with a 45 s of its own, so a change of `WRITE_LIMIT` changes the test too.

## What the close does

The component watches the active host, so Exit, Esc and another modal taking over all end in `onClosed`. It never waits
for a write that is still out. `js/listeners/curation.js` outlives the shell and acts on three events:

| Event | Sent | Effect |
|---|---|---|
| `curationChanged` | After each saved write | The counts are read again (**Nav refresh**, `docs/ui/pages.md`) |
| `curationClosed` | At the close, with `recycledIds`, `clearedSequenceIds`, and `searchesAgain` where a write's outcome is unknown | The Selection is reset, or the next one would add to it. Recycled cells and cleared Sequences' Curate buttons leave the grid, or the grid searches again. Asset detail comes back if Curation opened over it |
| `curationWriteSettled` | By the closed session, once a write that was out at the close settles, saved or not | The grid and the counts are read again: the search the close ran may have come before the commit |

The grid searches again where its cells cannot tell the counts (`cellsCannotTell`): on the map, for a recycled frame
with no cell, and under Curate own alone. A new count that does not follow from the cells joins that test.

## Keys and focus

- `handleKey` listens on `document` while Curation is the active host, so the keys work on when the focused control
  leaves with its fragment. A new key goes into its `once` map, which ignores repeats: only the arrows and the Loupe's
  steps repeat, or a held key would resolve set after set. It joins the key table in Part 2 and `handleKey`'s comment.
- Tell a press by `curationKeyOf`, never by `event.key` or `event.code` alone. It handles the other scripts, AZERTY's
  shifted digits and Swiss boards' "+".
- Enter and Space belong to a focused button or link. So a pointer click hands focus back to `#curation`
  (`refocusAfterPointer`), or the next Enter would press the clicked button again rather than resolve.
- Every change of the set calls `keepFocusInside`, since the focused control may have left with the old fragment.
- The Sequence rail is one Tab stop with a roving `tabindex` (`paintRailTabStop`). ↑, ↓, Home and End move focus among
  its rows, and the walk moves only when a row is pressed. A done row is `aria-disabled`, not `disabled`, so it stays
  focusable.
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
the stage draws the import's measurement, not the image: it shows while the image loads, and is empty for a frame not
measured. Its bytes are relative to the frame's own tallest bin, so two strips side by side go through `onSharedScale`,
or their heights do not compare.

**Clipping.** `readClipping` (`js/common/clipping.js`) classes an image's pixels in the browser. The stage reads only
while the blink is on, and paints a mask only if the set, the source and the blink are still the same once the read is
in. A layer that lies over the picture, as the mask does, takes the zoom's transform with it (`applyZoom`). A label goes
in `.pane`, which no zoom moves.
