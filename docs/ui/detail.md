# Asset detail: stepping, the Detail panel and the Edit panel

How Asset detail loads and steps through assets, what its two docked panels own, and how an Edit is held and saved. Read
it before changing `js/search-results/detail-*.js` or `face-*.js`, `js/alpine/components/face-combobox.js`, `js/edit/`, or
the templates `htmx/view_image_detail_modal`, `htmx/detail_panel*`, `includes/edit_panel` and
`includes/edit_stage_tools` with their CSS. Paths that start with `js/` are under `altitude/static/`, templates under
`altitude/views/`.

The Edit's format, math and renderers are in [image-edits.md](../image-edits.md), what a correction does on the server is
**Corrections** in [faces.md](../faces.md), and the dialog hosts and their focus are **Modals** (`docs/ui/dialogs.md`).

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
- **Leave the grid alone while the asset that a correction changed is on show**, since stepping starts from its cell
  (**The grid after a correction**).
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
- **Add a key in `js/global.js`**, as an event that `js/listeners/search.js` or `js/listeners/edit.js` hands on, and in
  the key legend, Asset detail's or the Edit panel's. Escape is left out of both on purpose, since what it does depends
  on what is open. Every page loads `global.js`, so it reads the Edit panel's state only through
  `js/common/edit-keys.js`, never an edit module. An Edit control that takes the arrows or Space itself joins
  `isInEditTools`.
- **Keep `recipe.js`, `geometry.js`, `tone.js`, `adjust.js` and `edit-session.js` of `js/edit/` free of DOM access.**
  `make test-js` runs them under Node.

## Detail navigation

A step in `detail-navigator.js` starts with the leave guard and follows adjacent grid cells,
loading folded and later pages as needed. It clears the Detail panel before reading the asset's JSON and
starts the new panel read only once that succeeds. This gives one error for a failed step and keeps the URL
on the last asset successfully read.

The toolbar survives steps and later opens. Bind toolbar controls in `start` and controls inside the swapped
fragment in `attach`. Opening reads the asset from fragment attributes while stepping reads JSON. Both paths
use `showMedia`, then tell the Edit panel whether a still image could be drawn.

Asset detail opened from no cell (a map pin, an asset's URL) can step only within a Stack. A search that swaps the grid
under the open detail disconnects its cell: stepping then goes on from the asset's first cell in the new grid
(`currentCellEl`), and while there is none, there is nowhere to step.

A Video plays as it is shown, muted where the browser refuses sound. Closing unloads it rather than pausing it, or the
system's media controls could play it behind the closed dialog.

**In a Stack** a button at the foot of the Detail panel sets whether stepping goes through the members
(`js/search-results/detail-stack.js`). It shows on an asset in a Stack alone, and has no key. With the members shown the
cell of a Stack is a step for each of its assets, and stays the cell that stepping is at. `stack-walk.js` beside it
decides, free of DOM access.

- Off, as it is until a user turns it on, a step goes from cell to cell. Turned off on a member, the member stays on
  show, and the next step leaves the Stack.
- The Stack comes with both answers of the asset, `stack` with the primary first. A step back enters a Stack at its last
  asset, which only the primary's answer names.
- A hidden asset that a search found by itself (**Stacks in the results**, `docs/search.md`) has a cell of its own, with
  no size on it, and is one step.
- A press of the primary's thumbnail (**The Stack row**) goes to the primary, whether the members are shown or not. It
  asks the leave guard first, as a step does, and stepping goes on from the same cell.

**Asset detail's URL** names the asset and whether the Detail panel is open, and no search. While it is on show, a search's
`HX-Replace-Url` is held and applied on closing. A page loaded on such a URL owns no history entry: closing replaces the
URL, and Back reloads the page, since the results of the entry behind are another search's.

**Asset detail's fullscreen** is the whole host, image or Video, so the panels and the Face highlights come along. The
key, the toolbar's toggle and the player's own button all go through `js/search-results/detail-fullscreen.js`. Escape is
the browser's there: it leaves fullscreen, and a second one closes Asset detail.

**The key legend** is a bar under the stage and the panels. It is outside their grid, which the docks measure, and stays
when both panels are closed. The stylesheet then fits the box to the media, and needs the bar's height for that, which
`js/search-results/detail-keys.js` writes. In fullscreen the bar is hidden, as the toolbar is.

### An original that is away

The original of an External asset alone can be away: its drive is unplugged, or its file is gone
(**The original of an asset**, `docs/external-folders.md`). The server looks as it answers, so it is right before any scan
has seen it.

- Everybody sees the same: the Preview under a notice, a Video's too, and nothing asks for the original. The notice says
  neither where the original is nor why it is away, and no message to a viewer may.
- An edited asset still shows its rendered Display image, which is the store's. The Edit toggle is dimmed with the reason.
- An original can go while Asset detail is open. What is on show stays. What then fails to load or to play gives way to
  the Preview, but only once the server has answered 404 for the original (`isOriginalGone`). Any other failure is an
  error in the snackbar, as ever.
- Nothing watches for its return. Opening the asset again, or stepping back to it, asks the server again.

### Media that did not load

An image that does not load is a grey tile of the asset's size (`editStage.showFailed`), under an error in the snackbar.
Where the server answers 503 for it (`isOutOfReach`), the navigator remembers it, and shows the asset again, if it is
still the one on show, once the Library's files can be reached (`showMediaAgain`; **Files that cannot be reached**,
`docs/ui/results.md`). Media that the browser cannot show is not asked for again. A Video that breaks off as it plays is
not started again.

## Detail panel

The asset's People, its Fields and its Details. `js/search-results/detail-panel.js` owns the panel, the selected Face and
what a correction's answer changes on screen; `face-corrections.js` beside it owns every correction's request. The Change
combobox announces a pick and sends nothing.

- **Loading.** The sections load only while the panel is open or the highlights, which read the People rows, are on
  (`wantsFragment`). The panel empties as another asset starts loading, so no details read as another asset's.
- **What is remembered.** `Const.localStore.assetDetailView` is shared with the Edit panel, so each module writes only its
  own fields (`writeStoredFields`). An asset's URL overrides whether the panel is open, for that open alone: only a toggle
  is remembered.
- **Links** in the Details open a new tab, so Asset detail stays open. The Curation row is the exception: a plain click
  opens Curation in its place, which brings Asset detail back as it closes (**Curation modal**, `docs/ui/curation.md`).
- **Read-only.** For an asset in the trash, or without Edit metadata, a row offers Search alone. The server refuses the
  corrections as well.

**The Stack row** has the place of the asset and, for who may change the Stack (`AssetRules.mayStack`), Make primary,
Remove from stack and Unstack. A change reads the sections again and leaves the grid as it is, whose cells stepping goes
by. The search runs again as Asset detail closes.

On a hidden asset the row also shows everyone a thumbnail of the primary. The server renders it, with the size of the
picture in the Preview (`AssetEditService.previewSize`). That size comes from the Edit or the stored metadata, never from
the original, which may be away.

**Face highlights** are placed as fractions of the shown media. A Face's box is in the pixels of the upright original, and
the browser turns an image as the detector did, so the two are one space. Whatever changes what the stage shows hands the
upright size and the Edit to `detailPanel.setShownSize`, or the Dimensions row and the highlights are wrong. An Edit's
geometry moves the boxes (`mapBox`), and none is drawn over the Crop tool's whole frame.

### Face corrections

They act on the selected Face, one at most. The selection is `detail-panel.js`'s alone and is never remembered: a step,
each opening and `p` clear it, and any change of it disarms Remove and closes the combobox.

What a pick in the Change combobox does depends on the row's Person and on the "This face only" switch, which a nameless
Person's row has and which is off at every opening:

| Row's Person | Picked | Action |
|---|---|---|
| Named, or the switch is on | Anyone, or a new name | `move`: this Face alone |
| Nameless | A new name | `name`: the whole Person. It asks for no second press, since another name undoes it |
| Nameless | A named Person | `merge`: the whole Person, on the second pick. Without Organize it is a `move` |
| Nameless | A nameless Person | `move`: two nameless people are never merged from here |

The pick is the event `Const.events.facePersonPicked`, which `face-corrections.js` sends to
`PUT /htmx/asset/r/:repoId/face/:faceId/person`, `…/person/name` or `…/person/merge`, one request at a time per Face. A
typed name that somebody has, in any case or Unicode form, picks that Person. The Face's own Person is no option, so
their name is offered as new and the server refuses it.

A 200 is the People section, swapped in whole: the selection clears, focus goes to the first row, the root's message is the
snackbar's, and `peopleChanged` is announced. A merge's root names both people. The section does not say who was named, so
that comes from the request (`send`'s `outcome`). A refusal shows the server's message, and a 404 or a 409 loads the
section again, since it was stale, and shows the server's text: a gate's JSON 404, for a Library the account lost, shows
fixed words instead.

### The Fields section

The values that the asset has in the Library's Custom fields (`htmx/detail_panel_fields`,
`js/search-results/detail-fields.js`). It changes the asset on show alone, and leaves those that its Stack hides as they
are. It never makes a Preset, and has no Undo.

- For who may change them (`AssetRules.mayEditMetadata`) each field is a form, whether it has a value or not. Anyone else
  sees the fields with a value, as text. With nothing to show there is no section.
- A boolean field, and a number field of one value with one to five Presets, are buttons (`AssetField.buttons`). A field
  with Presets, and a keyword field, are a filter combobox whose pick submits the form (**The filter combobox**,
  `docs/ui/search-panel.md`). The rest are inputs.
- A date, number, URL or text field of one value without Presets has its value in its input, and saving the input
  empty clears the field. In the others the values are chips and the input is empty. So in every input, a `value` that
  differs from `defaultValue` is typed and not saved.
- **The saves of one field take turns**, each with the text of its own submit, and the input can be typed in all the while.
  Where the values are chips, a submit takes the text out of the input, so that the next one can follow at once. If it
  fails or is refused, the text is put back, or named in the snackbar where another has been typed by then.
- **An answer never replaces an input**, which may be in use. It is the whole section, and only the saved field's parts
  are taken from it (`data-app-custom-field-part`): its chips or buttons, its link and why its value was refused. A new
  thing that an answer can change is such a part, there even while it is empty.
- A refused value is a 200 with the reason at its field. A 404 or a 409 means that the section is stale: it is read again,
  and what is typed is put back (`keepTyped`).
- Each save refreshes the counts of the explorer's Fields tab (`afterChange` with `only: FIELDS`), also one that is answered
  after Asset detail has closed.
- A URL is a link by `FieldValue.href` alone, the address as the server validated it, never by the text that was typed.

### The grid after a correction

The results follow a correction only where it concerns the **viewed Person**, the one Person the search names
(`searchParams.viewedPersonId()`; a search of several people has none), or a Person with a chip in a filtered search's
title.

| What happened | What the results do |
|---|---|
| The viewed Person has no Face left on the asset | On the step away or the close, its cells leave and the title is read again. A correction that gives one back before that keeps them |
| The viewed Person was deleted with their last Face | On the step away or the close, the search runs again without them, its other filters kept |
| The viewed Person was named | The title is read again at once |
| The viewed Person was merged away, or another into them | On the close alone, the search runs again, with the destination in their place |
| A Person with a chip was named | On the close alone, the search runs again |

An answer that comes once another asset is on show leaves the panel alone, and reaches the results only if it is of a name
or a merge. The cells of an asset that a late move or removal took from the viewed Person stay until the next search.

### The Change combobox

It is hand-built with core Alpine on the pattern of
[headless-combobox.md](../reference/alpine-components/headless-combobox.md). The server decides who is offered and in what
order, read once per opening, and the client only filters. What another combobox would hit too:

- `x-show` shows an element a frame later. Focus given sooner does not take and falls to the body, and that `focusout`
  closes the listbox, so `untilShown` waits for the draw.
- Text that changes under `aria-activedescendant` is not announced reliably, so an armed merge is also said in a hidden
  `role="status"`.
- A control beside the input sits inside the component's root, so that Tab reaches it with the listbox open. Its
  `mousedown` is prevented, so that a pointer leaves focus in the input and Enter still picks.
- Match typed text by `partialMatchKey` on both sides and compare whole names by `nameKey` (`js/common/name-key.js`). The
  server's fold alone ends a word on a final sigma, so a Greek name would not match while it is being typed.

## The dock

Both panels are docks of `js/common/dock.js`, whose header documents every option, as the explorer is (**Explorer dock**,
`docs/ui/explorer.md`). The side and the share are written on the fragment, and `view_image_detail_modal.css` lays out the
grid from them, with a rule per side for either panel alone and for both open.

- The Detail panel docks right until a pick and, unlike the explorer, never follows the viewport's orientation. Its picks
  carry an attribute of their own, since every dock listens for its picks on the body.
- The Edit panel has no side of its own. It takes the one opposite (`followSide`) and remembers only its shares.
- Each is laid out again as the other opens, closes or moves, and its bounds leave room for the other, that one's divider
  and the stage (`panelMinimums`).

## Edit panel

Where a holder of Edit images changes a still image's Edit. The panel, its divider and the tools over the stage are in the
fragment for them alone. `#editCanvas` is there for every viewer, since the stage draws an edited asset whose render is
pending.

`js/edit/edit-panel.js` is the coordinator. It owns the Edit on show, a session per asset, the stage while the panel is
open, the stage's bar and what the keys do. The `editPanel` Alpine component holds the controls alone: the coordinator
pushes a snapshot into it (`sync`), and it asks the coordinator for every change. The Edit and the sessions stay out of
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

- Every change is **held**: shown at once and saved by nothing. Undo, Redo and Revert to original are held like any other.
- **Done** (the stage's bar, Enter) saves the Edit on show as one change and one step of Undo. Saves go one at a time, each
  built on the edit version that the last one answered. **Cancel** shows the saved Edit again.
- A save refused because the Edit was saved elsewhere (a 409), or one that failed, drops what is held, with Undo and Redo,
  and shows the server's Edit. A failed read changes nothing on show.
- Undo and Redo are also forgotten as the panel or Asset detail closes, or steps away. A session still saving then
  finishes in the background, and stepping back picks it up.
- An Edit's state reaches the page from three places, in any order: Asset detail's own read, a session's answers and the
  render they wait for (`render-status.js`). The newest one goes to the stage even with the panel closed, and once it is
  rendered the asset's cells get the new Preview. When the render a session waited for stores no edited images for an Edit
  that is not the identity, the Edit could not be rendered, and, while Asset detail still shows the photo, an error says it
  shows its original.

### The warning

Both panels ask with one dialog (`js/search-results/leave-dialog.js`), each in its own words: the Edit panel with changes
held, or a save that is not answered within a second, and the Detail panel with a text in the Fields that is not
saved, or not answered within a second. Closing Asset detail and stepping ask first, and so does closing the panel with the
unsaved changes. Escape asks about changes held.

- `js/search-results/detail-leave.js` asks one panel after the other, and stays on the asset as soon as one answers false.
  Its guard holds Asset detail's close (`setCloseGuard`, `js/common/modal.js`). Back has changed the URL by then, so where
  the user stays its entry is pushed again.
- In the Fields, Save waits for every text to be answered, and stays on the asset if one is not saved, with the focus at a
  refused one. Discard also drops the texts that wait for their turn. One that the server has by then may still be stored.
- Another dialog that opens in Asset detail's place, as Curation does from the Details, asks nothing. The changes held are
  then saved as Done would, and what is typed as a submit of its field would.
- Leaving the page has the browser ask, also for a save of another asset still on its way. Nothing is saved as the page
  goes.
- It is a native modal `<dialog>` inside the fragment, since a dialog in another host would replace Asset detail rather than
  stack over it. Discard alone takes no press that was not made for it (`isStrayPress`), as Save and Keep editing lose
  nothing.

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
  `docs/ui/curation.md`). The fragment carries the import measurement's levels for them.
- A canvas takes its colors from its own CSS rule (`color`, `border-color`, `outline-color`), so the script holds none.

**The crop's rules** are in [image-edits.md](../image-edits.md), with what a drawn line and a turn do to Straighten. The
Crop tool is a view of the changes held: opening and closing it saves nothing and ends nothing.

**The Level tool** works in the Crop tool, and without it over the edited image.

### Asset detail's keys

`global.js`'s header lists them. Escape does one thing at a press, the first of these that there is: it closes an open
menu, an open People listbox, closes the warning (as Keep editing), turns the Level tool off, asks about the changes
held, closes the Crop tool, clears the selected Face, closes Asset detail.
