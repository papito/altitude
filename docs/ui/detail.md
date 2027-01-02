# Asset detail: stepping, the Detail panel and the Edit panel

Paths that start with `js/` are under `altitude/static/`, templates under `altitude/views/`.

## Do

- **Save an Edit by Done alone**, as a new Version. A control shows and holds its change through the coordinator,
  `js/edit/edit-panel.js`, and nothing else sends one to the server (**The Edit session**).
- **Announce every change of the latest version by `latestVersionChanged`** (`announceLatestVersion`), with the server's
  answer. The grid's cells and Asset detail follow it. An asset read again announces it where its cell is behind.
- **Ask `detailLeave.beforeLeave()` before anything takes the asset away**, and a panel's own `beforeLeave()` before
  that panel closes. Stay where it answers false (**The warning**).
- **After every `await`, check that the work is still wanted**: a step, a close or a later drawing may have overtaken
  it. A load asks its `isCurrent`, the stage its presentation token.
- **Never size or place anything by the asset's stored `width` and `height`**, which are read before the EXIF
  orientation. Take the shown element's natural size, or the latest version's `uprightWidth` and `uprightHeight`. The
  stored size is a last resort.
- **Step by the grid's cells**, and keep no list of the results beside it. Only `stepInStack` goes to the assets that a
  Stack hides.
- **Leave the grid alone while Asset detail shows what a correction, a Stack change, a set date, a set Location or an
  album change touched**, since stepping starts from its cells (**The grid after a correction**).
- **Take two presses for what cannot be undone** (a merge), and disarm the first on any change of what the second would
  act on.
- **Add a field of the asset to both answers of the asset-detail route.** Opening reads the fragment's
  `data-app-image-detail-*` (`js/fragments/image-detail.js`), a step reads the JSON (`loadAssetDetail`). Both hand it to
  `showMedia`.
- **Push no history entry through htmx.** `js/search-results/detail-url.js` cancels every restore of htmx's, so Back
  would change the URL and nothing else.
- **Fullscreen the whole host** (`js/search-results/detail-fullscreen.js`), and put a popover of Asset detail inside
  `#imageDetailModalContainer`. An outside popover opened before fullscreen lies under the host until it is shown again,
  as `raiseSnackbar` does.
- **Add a key** to `altitude/src/altitude/core/models/Shortcuts.scala` and `js/common/shortcuts.js`. Handle it in
  `js/global.js` as an event that `js/listeners/search.js` or `edit.js` hands on, and add it to the key legend of Asset
  detail, which omits Escape on purpose, or to the title of its Edit control.
- **Escape does one thing per press**, in the order of its branch in `js/global.js`. An Edit control outside the areas
  in `isInEditTools` that takes the arrows or Space itself joins them.

## Detail navigation

`js/search-results/detail-navigator.js` steps and loads the media.

- A step clears the Detail panel, reads the asset's JSON, and only then has the panel and URL follow. So a failed step
  makes one error, and the URL never names an asset that could not be read.
- The toolbar survives steps and later opens. Bind its controls in a module's `start`, and those inside the swapped
  fragment in its `attach`.
- A search can swap the grid under the open detail: get the shown cell from `currentCellEl()`.
- While Asset detail's URL is on show, a search's `HX-Replace-Url` is held until close. A page loaded on such a URL owns
  no history entry: closing replaces the URL, and Back reloads, as the results behind are another search's.

### An original that is away

Only an External asset's original can be away (**The original of an asset**, `docs/external-folders.md`). Asset detail
then shows the Preview, a Video's too, under a notice, and asks nothing of the original.

- **No message to a viewer says where the original is or why it is away.**
- A raw asset never counts as away: it is shown from its Camera picture.
- An original can go while Asset detail is open. Fall back to the Preview only once the server has answered 404 for it
  (`isOriginalGone`). Any other failure is an error.
- `failed-images.js` skips the stage. After a 503 (`isOutOfReach`) the navigator shows the asset again
  (`showMediaAgain`), as the box's size follows from the image (**Files that cannot be reached**, `docs/ui/results.md`).

## Detail panel

The asset's file name, Stack, People, Fields, Curation set, Details and Versions. `js/search-results/detail-panel.js`
owns the panel, the selected Face and what a correction's answer changes on screen. `face-corrections.js` owns every
correction's request.

- The sections load only while the panel is open or the Face highlights, which read the People rows, are on
  (`wantsFragment`).
- `Const.localStore.assetDetailView` is shared with the Edit panel: write only your own fields
  (`writeStoredFields`). An asset's URL overrides whether the panel is open for that open alone, and
  `?panel=only` also starts with the Edit panel closed. Only a toggle is remembered.
- A link in the Details opens a new tab, so that Asset detail stays open. A plain click on the Curation set's link
  instead opens Curation in its place.

### Face corrections

The server's rules and refusals are **Corrections** (`docs/faces.md`).

- One Face at most is selected, and the selection is never remembered. Any change of it calls
  `corrections.selectionChanged()`, which closes the combobox.
- Never merge two nameless people from here, and without Organize nobody: the pick then moves this Face alone (`pick`
  and `mergesInto`, `js/alpine/components/face-combobox.js`).
- A 200 is the whole People section. What it does not say on its root, such as who was named, comes from the request
  (`send`'s `outcome`).
- The server decides who the combobox offers and in what order. The client only filters: match typed text by
  `partialMatchKey` on both sides, and compare whole names by `nameKey` (`js/common/name-key.js`).
- Text that changes under `aria-activedescendant` is not announced reliably, so an armed merge is also said in a hidden
  `role="status"`.
- A control beside the input, as "This face only", sits inside the component's root, so that Tab reaches it with the
  listbox open. Prevent its `mousedown`, so that focus stays in the input and Enter still picks.

### The Fields section

`htmx/detail_panel_fields` and `js/search-results/detail-fields.js`. It changes the asset on show alone,
even a Stack's primary. `js/search-results/detail-editing.js` edits a field in place, and the comments of the versions too:
each is a kind of field (`addKind`), marked by `data-app-detail-field`. The saves of one field take turns, and its input
stays typable meanwhile.

- A field is a row with its value until pressed (`startEditing`). It closes once its value is saved or it is left with
  nothing typed. A field of several values, and any that lost a value, stays open while it has the focus.
- A field with no value is out of the list unless the person chose to see such fields, for every asset. The list is made
  only as the asset or that choice changes, never on a save, so a field just cleared stays. A field in use, or with a value,
  is never hidden.
- A field with chips has an empty input. Any other input holds the value, and saving it empty clears the field. So a
  `value` that differs from `defaultValue` is typed and not saved.
- A Text field saves as it loses focus, unless what takes the focus leaves the asset or closes the panel: the warning
  asks then. Any other field with typed text stays open.
- **An answer never replaces an input**, which may be in use. The answer is the whole section, and only the saved
  field's parts are taken (`data-app-detail-field-part`). Something new that an answer can change is such a part, there
  even while empty, and is named in `replaceParts`.
- A refused value is a 200 with the reason at its field, and a refused comment a 400. A 404 or 409 means a stale section:
  read it again.
- Whatever reads the panel again keeps the field in use open, and puts back what is typed and the caret (`keepTyped`).
- Link a URL by `FieldValue.href` alone, the address as the server validated it, never by the typed text.

### The Versions section

`htmx/detail_panel_versions` and `js/search-results/detail-versions.js`. The section is there where `maySeeOlderVersions`
holds. Delete and Add a new version are there where `mayChangeVersions` holds and the asset is not in the Trash.

- With one version the whole section is `hidden`. Keep the row in the DOM: the stage goes back to it when the version on
  show was deleted elsewhere.
- Download and Add a new version stand above the section (`htmx/detail_panel_actions`), as they are there without it. Download
  is for a Guest too, who must not learn that there are versions. It takes the latest version, whichever is on show; an older
  one is downloaded from its row.
- A comment (`js/search-results/version-comments.js`) is a Text field of its version (**The Fields section**). It asks for
  Edit images alone, so it can be changed with Import off, but not in the Trash.
- Delete names the version of the pressed row, not the one on the stage, so that a stale section is refused with a 409.
- Delete asks in its row (`data-app-delete-question`), and Escape closes the question before it closes Asset detail.
- Once confirmed, Delete asks the Edit panel's `beforeLeave()`, and Add a new version asks it first, as both drop the held
  changes. After Save neither goes on: the save makes a newer version. These two and Make latest are refused while changes
  are being saved, or are kept after a failed save (`keepsUnsavedOf`).
- One change of an asset runs at a time, under the lock of its Edit session (**The Edit session**).

**An older version on the stage.** `showMedia`'s `olderVersion` is the pressed row's version, and every other field stays
the latest version's. Pass it on only to what shows the picture itself.

- What belongs to the latest version is off meanwhile (`isOlderVersion`): the Edit panel and the Face highlights, which keep
  their remembered state. The Details keep the latest version's facts, so the stage's size does not reach them.
- A step, a reopening or a reload shows the latest version. The URL never names one.
- A newer latest version leaves the older one on show, a playing Video included. Once the shown version is the latest or no
  longer listed, the latest is shown. So is it once Make latest has added the shown version on top (`leaves`), and
  once an upload that began with it on show is done.

**Add a new version** (`js/search-results/upload-dialog.js`) sends the file as the request's body.

- Closing the dialog, by Escape too, stops an upload on its way, and the server drops what it has. Once the file is sent,
  closing only closes: the change goes on, the asset can be left, and the snackbar tells the outcome.
- A refusal shows in the dialog, which keeps file and comment. After a 409 with a newer version, the next press sends the
  file on top of that one.
- The server reads a refused file to its end before the browser gets the answer. So a reason always arrives, but only after
  the whole upload. The dialog therefore checks the comment's length itself.
- The dialog takes a drop anywhere, its backdrop included, or the browser would open the file in place of the page.

**The version bar** (`js/search-results/version-bar.js`) is there only while an older version is on show, so it never meets
the Edit bar. Both are a `.stage-bar`: change the look and the place of the two there.

- Compare and Make latest are not offered where the older version has the latest one's file, which `fileKey` tells.
- Compare lays pictures of its own over the stage's image, and leaves the Edit's stage alone. Its divider is that of
  Before/After (`stage-split.js`).
- Send every change of a version through `readVersionAnswer`: a 409 that carries `state` is an answer with the newer
  latest version, to be announced like a success.

**Show original** (`js/search-results/show-original.js`) lays version 1's picture over the stage.

- The server decides the offer: a latest version has an `originalUrl` only for a still image whose latest file is not the
  imported one. So a version 1 made latest again has none, and the offer follows `latestVersionChanged`.
- Nothing under the picture changes: not the size of the box, the Dimensions row or a held Edit.
- It shows version 1 with the Edit panel open too. The latest version without the held changes is what Before/After shows.
  A click on the button keeps the picture there until the next click, a change of the Edit or another picture.

### The grid after a correction

The results follow a correction only where it concerns the **viewed Person** (`searchParams.viewedPersonId()`, none for
a search of several people) or a Person with a chip in a filtered search's title. `detail-panel.js` does what is due
later (`flushLeaving`):

- **On the step away or the close**, where the viewed Person has no Face left on the asset: its cells leave, and if the
  Person was deleted the search runs again without them. A Face given back before that keeps the cells.
- **On the close alone**, after a merge of the viewed Person or once a chip's Person was named: the search runs again.

Only the title is read again at once, when the viewed Person is named. An answer that arrives with another asset on show
reaches the results only for a naming or a merge.

## The dock

Both panels are docks of `js/common/dock.js`, laid out by `view_image_detail_modal.css`.

- The Detail panel docks right until a pick and never follows the viewport's orientation. Each dock needs its own pick
  attribute, since every dock listens for its picks on the body.
- The Edit panel takes the side opposite (`followSide`) and remembers only its shares.
- Each is laid out again as the other opens, closes or moves, and its bounds leave room for the other and the stage
  (`panelMinimums`).

## Edit panel

The panel, its divider, the Edit bar and the stage tools are in the fragment only where `mayChangeVersions` holds: for
Edit images, with Import on. An External asset has them with the reason that it cannot be edited.

- The `editPanel` Alpine component holds the controls alone: the coordinator pushes a snapshot into it (`sync`), and it
  asks the coordinator for every change. Keep the Edit and the sessions out of Alpine's reactive object.
- The Edit bar (`editBar`) is a second component fed by the same snapshot. Like the version bar it floats over
  `#imageDetailStage`, in the same grid cell of `#imageDetailStageArea`. While Crop is open or a video is shown it takes a
  row below the stage, so that it never covers the crop's handles or the player's controls. The media, sized by the
  stage's height, then gets smaller.
- The coordinator's `tool` names the one open tool: Crop, Level or Straighten. `crop-tool.js` draws the first two and
  keeps no copy of it.
- A new control's change is a pure function in `js/edit/adjust.js` (**The crop's rules**, `docs/image-edits.md`), named
  in the coordinator's `changes`. A new slider follows **A new key** (`docs/image-edits.md`) and joins its section's
  `@sliders` in `includes/edit_panel`.
- **One gesture is one change** and one step of Undo: `preview` on the way, `commit` at the end. Use `commitSoon` for
  keys, so that a held key is one change, and for a click that may start a double-click, whose reset would otherwise
  make two.
- **Apply every value of a drag to the Edit that it started from** (`adjust.sliderDrag`), or a crop that Straighten
  shrank on the way does not grow back as the drag returns.

### The Edit session

- The controls start at zero on the latest version. Every change, Undo and Redo too, is shown at once and held. Done
  sends the Edit with the version it was made on. Cancel drops all changes.
- **While a Done is saved, nothing can be changed**: a second Done would apply the first changes twice. The session
  refuses every change, `changeable` stops a control's preview, and the panel is `inert`. A control that keeps state of
  its own during a drag drops it then, or the drag goes on from the former picture.
- A delete, a Make latest and an upload take the same lock (`editPanel.lock`), also with the Edit panel closed. Changes made
  meanwhile would be dropped with the former version. The Edit bar and the version bar say which one runs
  (`changeUnderWay`).
- After a success the new version is the base, with no Undo steps. The former drawing stays until the new picture can
  replace it (`keepsDrawing`), or the stage flashes.
- After a failure the changes stay, with Undo. They are dropped, with a message, only where the latest version is no
  longer the one they were made on.
- Leaving an asset does not wait for its save. The session is kept while it has something unsaved, so stepping back finds
  the save under way, or the changes that failed. The message of a failure elsewhere names the file.
- An asset may be read again before its save is answered, and already have the new version. `moveTo` then takes the Edit
  off, or it would show twice.

### The warning

Both panels ask with one dialog (`js/search-results/leave-dialog.js`), about held changes or unsaved text in the Fields,
the comments and the Date Taken form.

- A form of the Detail panel that is no field, as the Date Taken's (`js/search-results/detail-date.js`), joins by `addForm`
  and sends through `saveForm` (`js/search-results/detail-editing.js`). It then also stays through a full read of the panel,
  and opens again with what was typed if its save fails.
- Keep the Detail panel first in `detail-leave.js`'s `panels`: it has to know at once that the press on its way leaves
  the asset, or a Text field saves itself.
- Another dialog that opens in Asset detail's place asks nothing: held changes are saved as Done would, and typed text
  as a submit would. The Curation link has the Detail panel ask first.
- The warning, like the questions of Unstack All, Set location and Remove face match, is a native modal `<dialog>` inside
  the fragment, since a dialog in another host would replace Asset detail. Open it with `askInDialog`
  (`js/common/choice-dialog.js`), or Escape closes Asset detail under it.

### The Edit's stage

`js/edit/edit-stage.js` shows every still image, with or without the panel (`Source`, `sourceNow`).

- Whatever changes what the stage shows gives the upright size and the Edit to `detailPanel.setShownSize`, or the
  Dimensions row and Face highlights are wrong. Change a still through `showImage`, `setLive` or
  `setEditing`, which do.
- With the panel open and no change made, the canvas draws behind the original's `<img>` (`isBehindImage`). Hide it by
  `visibility`, so that it keeps its box: the Histogram and Clipping blink still read it.
- What lies over the media shares its one grid cell and joins the rule in `view_image_detail_modal.css` that sizes the
  media. It takes pointer events only where it is pressed, or the player's control bar under it is dead.
- The Histogram and Clipping blink are shared with Curation (**Loupe, Histogram strips and Clipping**,
  `docs/ui/curation.md`).
