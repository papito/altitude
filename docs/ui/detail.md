# Asset detail: stepping, the Detail panel and the Edit panel

How Asset detail loads and steps through assets, what its two docked panels own, and how an Edit is held and saved. Paths
that start with `js/` are under `altitude/static/`, templates under `altitude/views/`. The Edit's format, math and
renderers are in [image-edits.md](../image-edits.md), and the dialog hosts are **Modals** (`docs/ui/dialogs.md`).

## Do

- **Save an Edit by Done alone.** A control shows and holds its change through the coordinator, `js/edit/edit-panel.js`,
  and nothing else sends one to the server (**The Edit session**).
- **Ask `detailLeave.beforeLeave()` before anything takes the asset away**, and a panel's own `beforeLeave()` before that
  panel closes. Stay where it answers false: something may not be saved (**The warning**).
- **Check after every `await` that the work is still wanted** before touching Asset detail. A step, a close or a later
  drawing may have overtaken it. A load asks its `isCurrent` (its token and its open), the stage its presentation token,
  and an Edit's state `isNewerEditState`.
- **Never size or place anything by the asset's stored `width` and `height`.** They are the file header's, before the EXIF
  orientation, and only a last resort. Take the shown element's natural size, or the `uprightWidth` and `uprightHeight`
  that the server sends with an Edit.
- **Step by the grid's cells**, and keep no list of the results beside it. Remember the cell rather than the asset: a
  Location grouping holds an asset in several, and stepping stays in the group the user was in.
- **Leave the grid alone while the asset that a correction or a change of its Stack touched is on show**, since stepping
  starts from its cell (**The grid after a correction**).
- **Take two presses for what cannot be undone** (Remove, a merge), and disarm the first on any change of what the second
  would act on.
- **Send the Person that the row showed** with a correction of a whole Person. The Face may have moved since, and the
  server checks it.
- **Add a field of the asset to both of its answers.** Opening reads the fragment's `data-app-image-detail-*`
  (`js/fragments/image-detail.js`), a step the JSON of the same route (`loadAssetDetail`). Both hand it to `showMedia`.
- **Push no history entry through htmx.** `js/search-results/detail-url.js` cancels every restore of htmx's, so Back would
  change the URL and nothing else.
- **Put a popover of Asset detail inside `#imageDetailModalContainer`.** The top layer stacks in order of entry, so one
  outside it that was open before fullscreen lies under the host until it is shown again, as `raiseSnackbar` does.
- **Add a key to the registry** (`SHORTCUTS.md`), then to `js/global.js`, as an event that `js/listeners/search.js` or
  `js/listeners/edit.js` hands on, and to the key legend, Asset detail's or the Edit panel's. Escape is left out of both
  legends on purpose, since what it does depends on what is open. An Edit control that takes the arrows or Space itself
  joins `isInEditTools`.

## Detail navigation

`js/search-results/detail-navigator.js` steps and loads the media. A step clears the Detail panel before it reads the
asset's JSON, and has the panel and the URL follow only once that succeeds. So a failed step makes one error, and the URL
never names an asset that could not be read.

The toolbar survives steps and later opens. Bind its controls in a module's `start`, and those inside the swapped fragment
in its `attach`.

Asset detail opened from no cell (a map pin, an asset's URL) can step only within a Stack. A search that swaps the grid
under the open detail disconnects its cell: ask `currentCellEl()`, which finds the asset's first cell in the new grid.

A Video plays as it is shown, muted where the browser refuses sound. Closing unloads it rather than pausing it, or the
system's media controls could play it behind the closed dialog.

**In a Stack** a toggle at the foot of the Detail panel sets whether stepping goes through the members
(`js/search-results/detail-stack.js`, `stack-walk.js`). The cell of a Stack then is a step for each of its assets, and
stays the cell that stepping is at. A hidden asset that a search found by itself (**Stacks in the results**,
`docs/search.md`) has a cell of its own and is one step.

**Asset detail's URL** names the asset and whether the Detail panel is open, and no search. While it is on show, a search's
`HX-Replace-Url` is held and applied on closing. A page loaded on such a URL owns no history entry: closing replaces the
URL, and Back reloads the page, since the results of the entry behind are another search's.

**Asset detail's fullscreen** is the whole host, image or Video, so that the panels and the Face highlights come along.
Every way in goes through `js/search-results/detail-fullscreen.js`.

**The key legend** is a bar under the stage and the panels, outside their grid, which the docks measure.

### An original that is away

The original of an External asset alone can be away: its drive is unplugged, or its file is gone (**The original of an
asset**, `docs/external-folders.md`). The server looks as it answers. Asset detail then shows the Preview under a notice, a
Video's too, and nothing asks for the original.

- **No message to a viewer says where the original is or why it is away.** Everybody sees the same.
- An edited asset still shows its rendered Display image, which is the store's.
- A raw asset still opens in full and can be edited, as its Camera picture is the store's too. Only its download is
  refused.
- An original can go while Asset detail is open. What fails to load or to play gives way to the Preview only once the
  server has answered 404 for the original (`isOriginalGone`). Any other failure is an error in the snackbar.

### Media that did not load

An image that does not load is a grey tile (`editStage.showFailed`), under an error in the snackbar. Where the server
answers 503 for the media (`isOutOfReach`), the navigator itself shows the asset again once the Library's files can be
reached (`showMediaAgain`), as the size of the box follows from the image. `failed-images.js` leaves the stage out (**Files
that cannot be reached**, `docs/ui/results.md`).

## Detail panel

The asset's People, its Fields and its Details. `js/search-results/detail-panel.js` owns the panel, the selected Face and
what a correction's answer changes on screen; `face-corrections.js` beside it owns every correction's request.

- The sections load only while the panel is open or the Face highlights, which read the People rows, are on
  (`wantsFragment`).
- `Const.localStore.assetDetailView` is shared with the Edit panel and the Stack's toggle, so each module writes only its
  own fields (`writeStoredFields`). An asset's URL overrides whether the panel is open for that open alone: only a toggle
  is remembered.
- Links in the Details open a new tab, so that Asset detail stays open. A plain click on the Curation row opens Curation in
  its place, which brings Asset detail back as it closes (**Curation modal**, `docs/ui/curation.md`).

**The Stack row** has a thumbnail of the primary on a hidden asset. Its size is that of the picture in the Preview
(`AssetEditService.previewSize`), from the Edit or the stored metadata, never from the original, which may be away.

**Face highlights** are placed as fractions of the shown media. A Face's box is in the pixels of the upright original, and
the browser turns an image as the detector did, so the two are one space. Whatever changes what the stage shows hands the
upright size and the Edit to `detailPanel.setShownSize`, or the Dimensions row and the highlights are wrong.

### Face corrections

They act on the selected Face, one at most. The selection is `detail-panel.js`'s alone and is never remembered. Any change
of it calls `corrections.selectionChanged()`, which disarms Remove and closes the combobox.

A pick in the Change combobox moves this Face alone where the row's Person is named or "This face only" is on. Otherwise a
new name names the whole nameless Person, and a named Person takes them in, on the second pick. Two nameless people are
never merged from here, and without Organize nobody is: the pick then moves the Face alone. What each does on the server,
and what the client makes of each refusal, is **Corrections** (`docs/faces.md`).

A 200 is the People section, swapped in whole. Its root carries the message, a deleted Person and a merge's two people. It
does not say who was named, so that comes from the request (`send`'s `outcome`).

### The Fields section

The values that the asset has in the Library's Custom fields (`htmx/detail_panel_fields`,
`js/search-results/detail-fields.js`, whose header says how the saves of a field take turns). It changes the asset on show
alone, and leaves those that its Stack hides as they are. It never makes a Preset, and has no Undo.

- A date, number, URL or text field of one value without Presets has its value in its input, and saving the input
  empty clears the field. In the others the values are chips and the input is empty. So in every input, a `value` that
  differs from `defaultValue` is typed and not saved.
- A Text field is a read-only `<textarea>` until it is pressed (`startEditing`). It saves itself as it loses the focus
  (`leaveField`), but not to what leaves the asset or closes the panel: the warning asks then. A save makes it read-only at once, before the answer, so its text can still differ from `defaultValue` then. A refusal or a
  failure opens it again with that text.
- **An answer never replaces an input**, which may be in use. It is the whole section, and only the saved field's parts
  are taken from it (`data-app-custom-field-part`). A new thing that an answer can change is such a part, there even while
  it is empty.
- A refused value is a 200 with the reason at its field. A 404 or a 409 means that the section is stale: it is read again,
  and what is typed is put back (`keepTyped`).
- Each save refreshes the counts of the explorer's Fields tab (`afterChange` with `only: FIELDS`), also one that is answered
  after Asset detail has closed.
- A URL is a link by `FieldValue.href` alone, the address as the server validated it, never by the text that was typed.

### The grid after a correction

The results follow a correction only where it concerns the **viewed Person**, the one Person the search names
(`searchParams.viewedPersonId()`; a search of several people has none), or a Person with a chip in a filtered search's
title. `detail-panel.js` notes what is due and does it later (`flushLeaving`):

- **On the step away or the close**, where the viewed Person has no Face left on the asset: its cells leave, or the search
  runs again without a Person who was deleted. A correction that gives a Face back before that keeps the cells.
- **On the close alone**, after a merge of the viewed Person, or once a Person with a chip was named: the search runs again.

Only the title is read again at once, as the viewed Person is named. An answer that comes once another asset is on show
reaches the results only if it answers a naming or a merge. The cells that a late move or removal concerns stay until
the next search.

### The Change combobox

`js/alpine/components/face-combobox.js`, hand-built with core Alpine, as `@alpinejs/ui` is not vendored. The server decides
who is offered and in what order, read once per opening, and the client only filters. What another combobox would hit too:

- `x-show` shows an element a frame later. Focus given sooner does not take and falls to the body, and that `focusout`
  closes the listbox, so `untilShown` waits for the draw.
- Text that changes under `aria-activedescendant` is not announced reliably, so an armed merge is also said in a hidden
  `role="status"`.
- A control beside the input, as "This face only", sits inside the component's root, so that Tab reaches it with the listbox
  open. Its `mousedown` is prevented, so that a pointer leaves focus in the input and Enter still picks.
- Match typed text by `partialMatchKey` on both sides and compare whole names by `nameKey` (`js/common/name-key.js`). The
  server's fold alone ends a word on a final sigma, so a Greek name would not match while it is being typed.

## The dock

Both panels are docks of `js/common/dock.js`, as the explorer is (**Explorer dock**, `docs/ui/explorer.md`).
`view_image_detail_modal.css` lays out the grid from the side and the share on the fragment, with a rule per side for either
panel alone and for both open.

- The Detail panel docks right until a pick and, unlike the explorer, never follows the viewport's orientation. Its picks
  carry an attribute of their own, since every dock listens for its picks on the body.
- The Edit panel has no side of its own. It takes the one opposite (`followSide`) and remembers only its shares.
- Each is laid out again as the other opens, closes or moves, and its bounds leave room for the other, that one's divider
  and the stage (`panelMinimums`).

## Edit panel

Where a holder of Edit images changes a still image's Edit. The panel, its divider and the tools over the stage are in the
fragment for them alone. `#editCanvas` is there for every viewer, since the stage draws an edited asset whose render is
pending.

`js/edit/edit-panel.js` is the coordinator. The `editPanel` Alpine component holds the controls alone: the coordinator
pushes a snapshot into it (`sync`), and it asks the coordinator for every change. Keep the Edit and the sessions out of
Alpine's reactive object.

- **A new control** gets its change as a pure function in `adjust.js`, named in the coordinator's `changes`. A new slider is
  a spec in `recipe.js`'s `SLIDERS`, a key in its `SECTIONS`, and a key in that section's `@sliders` in
  `includes/edit_panel`. Its math and its server side are **Parity** (`docs/image-edits.md`).
- **One gesture is one change**, and one step of Undo. Show the values on the way with `preview`, and make the change with
  `commit` at the end. Use `commitSoon` for keys, so that a held key is one change, and for a click that may be the first
  of a double-click, whose reset would otherwise make two.
- **Apply every value of a drag to the Edit that it started from** (`adjust.sliderDrag`). Straighten shrinks a crop on the
  way, and only so does the crop grow back as the drag returns.
- **On an asset that no Edit may change** the toggle is `aria-disabled` rather than `disabled`, so that a keyboard and a
  screen reader still reach the reason in its title.

### The Edit session

`edit-session.js`'s header is the full contract. What the rest of the page builds on:

- Every change is **held**, Undo, Redo and Revert to original too: it is shown at once and not saved. **Done** saves the
  Edit on show as one change and one step of Undo. **Cancel** shows the saved Edit again.
- A session still saving as its asset leaves the screen finishes in the background, and stepping back picks it up.
- An Edit's state reaches the page from three places, in any order: Asset detail's own read, a session's answers and the
  render they wait for (`render-status.js`). The newest one goes to the stage even with the panel closed, and once it is
  rendered the asset's cells get the new Preview.
- A render that stores no edited images for an Edit that is not the identity (`rev` 0) means that the Edit could not be
  rendered. While Asset detail still shows the photo, an error says that it shows its original.

### The warning

Both panels ask with one dialog (`js/search-results/leave-dialog.js`): the Edit panel with changes held, the Detail panel
with a text in the Fields that is not saved, and either with a save that is not answered within a second.

- `js/search-results/detail-leave.js` asks one panel after the other. Its guard holds Asset detail's close
  (`setCloseGuard`, `js/common/modal.js`). Back has changed the URL by then, so if the user stays, the entry is pushed
  again.
- Another dialog that opens in Asset detail's place asks nothing. The changes held are then saved as Done would, and what is
  typed as a submit of its field would. The Curation link of the Details has the Detail panel ask first.
- The Detail panel comes first in `panels`, since it has to know at once that the press on its way leaves the asset, or a
  Text field would save itself.
- Leaving the page has the browser ask, also for a save of another asset still on its way. Nothing is saved as the page
  goes.
- It is a native modal `<dialog>` inside the fragment, since a dialog in another host would replace Asset detail rather than
  stack over it.
- A Discard drops the texts that wait for their turn. One that the server has by then may still be stored.

### The Edit's stage

`js/edit/edit-stage.js` shows every still image, with or without the panel. Its header lists the sources.

- Change what it shows through `setLive`, `setEditing` or `adoptEdit`. Each presentation fits the box
  (`setAssetDetailSize`), tells the Detail panel (`setShownSize`) and overtakes the one before.
- While the panel is open the canvas draws every asset. With no change made it draws hidden behind the original's `<img>`:
  the browser color-manages an image while the canvas takes its values as sRGB, so a wide-gamut photo would pale as the
  panel opens. The Histogram and the Clipping blink still read that canvas, so it is hidden by `visibility` and keeps its
  box.
- What lies over the media shares its one grid cell, and joins the rule in `view_image_detail_modal.css` that sizes the
  media. It takes pointer events only where it is pressed, or the player's control bar under it would be dead.
- The Histogram and the Clipping blink are shared with Curation (**Loupe, Histogram strips and Clipping**,
  `docs/ui/curation.md`). A canvas takes its colors from its own CSS rule (`color`, `border-color`, `outline-color`), so the
  script holds none.

The Crop tool is a view of the changes held: opening and closing it saves nothing and ends nothing. Its rules are **The
crop's rules** (`docs/image-edits.md`). The Level tool works in it, and without it over the edited image.

### Asset detail's keys

Escape does one thing at a press, in the order that `global.js`'s header gives. Inside the Edit panel that is
`escapeEdit`: the Level tool off, else the warning about the changes held, else the Crop tool closed.
