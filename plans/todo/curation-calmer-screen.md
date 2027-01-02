# Curation: a calmer screen

## Context

Curation's comparison works, but the screen is cluttered and its flow is hard to read:

- The same frames show three times: the left list (`#curationRail`), the face strip's header row, and the stage.
- The left pane opens "Pinned" with no explanation, and only the right pane steps.
- Resolve is missing until a frame is marked, and "Only keep Left and trash others" hides how many frames go.
- The header's centre is a legend of the keys that have no button.
- Histograms and the Sequence rail are on by default.

Decisions taken with the user:

- Do all four groups: words and defaults, one filmstrip, a steady footer, name the pin model.
- Pin becomes **Compare against**.
- Keep the glossary words "frame", "Contenders" and "Bundle" on screen. Only "Recycle Bundle" becomes "Trash Bundle".

Frontend only. No route, model or schema changes, apart from the wording of shortcut rows in `Shortcuts.scala`.

## Order of work

**Now, on approval of this plan:**

1. Save this plan as `plans/todo/curation-calmer-screen.md`.
2. Make the **Words and defaults** changes (section 4) in the app, with section 3's Resolve counts
   (`resolveLabelOf`, test first), and their lines in the docs. Verify in the browser.
3. Build `plans/todo/curation-playground.html` with the playground skill: one self-contained file that shows
   sections 1 to 3 (filmstrip in place of the left list, steady footer, "Compare against") on the dev Library's
   look. Controls: frames in the set (4 / 8 / portrait), with or without faces, a Bundle's Details, a Pick,
   histogram, Sequence rail, and old layout against new.

**Later, after the user has tried the playground:** sections 1 to 3 in the app, adjusted by their feedback.

No commit: the user has not allowed one in this session.

## Files

- `altitude/views/htmx/curation_set.scala.html`, `altitude/views/htmx/curation.scala.html`
- `altitude/static/css/htmx/curation_set.css`, `altitude/static/css/htmx/curation.css`
- `altitude/static/js/alpine/components/curation.js`, `curation-stage.js`
- `altitude/src/altitude/core/models/Shortcuts.scala` (descriptions only)
- `scripts/test-js/curation-stage.test.mjs`
- `CONTEXT.md`, `docs/ui/curation.md`, `docs/ui/user-facing-messages.md` (section 7 and the shortcut descriptions),
  `altitude/resources/help/12-curation.md`

## 1. One filmstrip (largest step, do first)

Remove `<aside id="curationRail">`. The set becomes one column: stage, strip, footer (`#curationSetView` loses its
`20rem` column).

Turn `#curationFaces` into the strip, `#curationStrip`, shown for every set, with or without faces:

- **Group row** (new `<tr>` of `<th colspan>`): "Contenders (n)", then each Bundle's name and count with its
  Pick mark, its Details switch and its Trash button. These move from the rail's `<header>` unchanged
  (`bundleHoldsPick`, `toggleDetails`, `recycleBundle`, `data-app-click-once`).
- **Frame row**: the existing header thumbnails. Each `<th>` takes over what `railFrame` carried: `data-frame-id`
  and the other `data-*` that `readFrames` reads (`curation.js:987`), the Compare-against and Keep marks,
  `aria-current`, the chips of a bundled frame, "Not measured", and the sole-Contender chip. No file name text: the
  `title` stays.
- **Face rows**: as today, only where `faceRows.nonEmpty`.
- **Notices** (held back, all-flagged warnings, "Too close to call") go in a row above the stage.
- **Reasons**: with a Bundle's Details on, its frames' reasons show on the stage, in the `.pane-tag` overlay under
  the problem chips. An overlay keeps the panes' height still. `readFrames` reads them from a `data-reasons`
  attribute, as it reads `data-problems`.

In `curation.js`: `focusFrame` scrolls only the strip; `frameId` and `columnFrameId` selectors merge onto the one
element where both named the same frame (keep both attributes if `zoomToPerson` still needs the column one). Delete
the rail's CSS (`curation_set.css` lines 7–150, roughly) and `--curation-preview-size` uses that no longer apply.

The strip still shrinks and scrolls before the photos do (**Layout**, `docs/ui/curation.md`).

## 2. Name the pin model: "Compare against"

- Left caption tag: "Comparing against" in place of "Pinned" (`.pinned-label`, and the strip mark's `aria-label`).
- Right pane button: "Compare against this" in place of "Pin".
- Right caption: the focused frame's place, "2 of 8", between `←` and `→` step buttons that call `moveFocus(-1)`
  and `moveFocus(1)`, disabled at the ends. This shows that only the right pane steps.
- `Shortcuts.scala:131` description: "Compares against the focused frame and moves to the next". The ID `pin` and
  the code's `pinnedId` stay: they are stored in accounts' shortcuts and are not seen.
- `CONTEXT.md`: the **Pinned frame** entry becomes **Compared-against frame** (or the user's preferred headword),
  and "Compared frame" leaves its Avoid list. Ask the user for the headword when editing.

## 3. Steady footer

- Resolve is always in the footer. With no frame to keep it is disabled and the hint sits beside it, so the button
  no longer appears in the hint's place. Drop the invisible `vacant` twin button if the real one now holds the room.
- `resolveLabelOf` (`curation-stage.js`) always gives the count: "Keep Left, trash 7" · "Keep Right, trash 7" ·
  "Keep this, trash 7" · "Keep 2, trash 6". Update `curation-stage.test.mjs` first (red, then green): the module is
  tested.
- Under each photo, set Keep (a mark) apart from Trash (a write at once): Keep stays by the file name, Trash moves
  to the caption's far end with a gap. "Keep all" goes (section 5).

## 4. Words and defaults

- Histogram off unless turned on: `rememberedHistogramShown` reads `=== "true"` (`curation.js:269`).
- Sequence rail closed unless opened: same change in `rememberedSequenceRailShown` (`curation.js:284`).
- Key legend: replace `#curationKeyHints` in the header with a "Keys" button that opens a `popover="auto"` panel
  (the pattern of `includes/background_tasks.scala.html`) listing every Curation shortcut from `Shortcuts.rows`, not
  only those off their buttons. Delete `fitKeyHints`, its observer, `offButtons` and `isKeyList` with it. Keep the
  panel's ID fixed and add it to the Escape chain rule if it needs one (**Do**, `docs/ui/dialogs.md`):
  `popover="auto"` closes on Esc by itself, so check that one press does not also exit Curation.
- "Recycle Bundle" becomes "Trash Bundle" in the legend; the shortcut descriptions at `Shortcuts.scala:134` and for
  Resolve say "moves to the Trash" in place of "recycles".
- Portrait frames: the pane's letterbox takes the stage's background in place of black, if contrast of the chips
  over it still passes (`docs/ui/themes.md`, **Do**).

## 5. Remove Keep all

The user's decision after the playground. Remove the footer's **Keep all** button, `keepAll()` and its row of
`once` in `handleKey` (`curation.js`), `Shortcut.keepAll` (`js/common/shortcuts.js`, `CURATION_SHORTCUTS`), and
`Id.KEEP_ALL` with its row in `Shortcuts.scala`. Help loses "To keep the whole Sequence, press {keep-all}", and
`docs/ui/user-facing-messages.md` its mentions.

**Open point, to settle before building.** Closing Curation is not the same as Keep all. Keep all is a write: it
resolves the set with every frame kept, so the Sequence is cleared and leaves the queue. Closing, or Next Sequence,
leaves it queued, and "Curate all n sequences" keeps counting it. Without Keep all, the only way to dismiss a
Sequence whose frames are all wanted is to mark every frame Keep and press Resolve ("Keep 4, trash 0"). Also check:

- an account that stored its own key for `keep-all` (a stored key for an ID that no longer exists must not break
  `ShortcutService`);
- `curation-writes.test.mjs` ("an empty Keep all cannot be undone"): the case stays reachable through Resolve with
  every frame marked, so reword the test, do not delete it.

## Docs in the same change

- `docs/ui/user-facing-messages.md` section 7: the Resolve labels, "Comparing against", "Compare against this",
  the step buttons, the Keys panel, the shortcut descriptions.
- `docs/ui/curation.md`: **Layout** and **Keys and focus** lose the rail and `fitKeyHints`; the rule naming
  `data-frame-id` rows stays true for the strip.
- `altitude/resources/help/12-curation.md`: "the list on the left" becomes the strip under the photos; `{pin}`
  step reworded to "Compare against"; check each step in the running app.

Not in this change, to tell the user at the end: the Help screenshot `curation-compare` and the guide figure
`curate-sequence` will show the old layout until rebuilt (`make guide-figures` runs only when the user asks).

## Verification

1. `make compile`, `make test-js` (the `curation-stage` tests), `make check`.
2. In the IDE Browser at `localhost:8080`, Triage, **Curate all sequences**, in both themes:
   - a 4-frame set with a Bundle and faces, the 8-frame "Too close to call" set, a portrait set;
   - step with arrows and the new buttons; Compare against; mark Keep and read the Resolve label's counts;
   - Details on a Bundle shows reasons over the photo without moving the panes;
   - Keys panel opens, lists all keys, and Esc closes it without exiting Curation;
   - a narrow and a low window: the strip shrinks first, the footer stays on screen.
3. With the user's go-ahead for writes on the dev Library: Trash a Bundle from the strip, Resolve, Undo, Keep all.
4. `make lint`, then `make test` once at the end (the `Shortcuts.scala` wording touches Scala tests).
5. Run the self-review skill on the change.
