# The nav, Permissions in the frontend, and the pages outside the main app

`js/` and `css/` paths are under `altitude/static/`, templates such as `includes/nav` under `altitude/views/`.

## Do

### Controls follow Permissions

- **Offer an action only where the account holds what its request needs**, so that no control answers 403. Render,
  build or bind it by the value the route's gate and the service read (**Permissions on routes** and **Rules past the
  decorators**, `docs/requests-and-access.md`).
- **Ask `RequestContext` in a template and `context` (`js/context.js`) in a script.** Test the Permission, as an Admin
  holds them all. The account type and `context.isAdmin()` are for what is an Admin's alone.
- **Only `index.scala.html` gives scripts these answers**, on its body (`data-app-permissions` and the like). On every
  other page `context.holds`, `isAdmin`, `recyclesHere` and `hasFeature` are false: decide in the template.
- **A rule that also depends on the view is a method of `RequestContext`** (`recyclesIn`, `curatesIn`, `selectsAllIn`).
  Give a script its answer as an attribute (`data-app-recycles`), not the rule.
- **Leave out the controls of a Feature that is off** (**Features**, `docs/runtime.md`).
- **Leave out a control that the account may not use; do not disable it.** Disabling is for what can do nothing now, such
  as a folder's Search here and Export on an empty folder. The one exception: without Trash, a folder's Delete is
  disabled while the folder is not empty, as the count changes under a menu that stays.
- **A menu left with no action is `buildNoMenuCell()`** (`js/common/context-menu-markup.js`), so that the row keeps its
  grid columns.
- **The Select buttons show only where the bar has an op for everything they select** (outside the Trash, every account's
  Export). Change `RequestContext.selectsAllIn` with any change to who gets a button of the Trash's bar.
- **Inside Curation offer every control**: a set holds only the frames the account may curate and recycle
  (`AssetRules.curatedOwner`, `mayCurateAndRecycle`).
- **Give a Guest no sign of older versions**: a version's number and Show original go only where `maySeeOlderVersions`
  holds, with or without Edit images. Offer what changes versions, the Edit panel too, where `mayChangeVersions` holds
  (`routes/decorators.scala`).

### The nav, the counts and the other pages

- **After a change to assets call `afterChange`** (`js/assets/after-change.js`), never the reload of one list. Say what
  changed: `assetIds` or `search`, `left` where assets left the results, `came` where they came back, and `only`
  (`ALBUMS`, `LOCATIONS`, `FIELDS`) where memberships or values alone changed. Take out of `assetIds` those that the
  answer names as left: they keep their cells and stay picked. See **Nav refresh**.
- **A read that nobody asked for never takes away what is in use.** A poll or feed that swaps the nav or a list of cards
  skips its turn, or waits, while a menu, `#searchPanel` or `#popoverDialog` is open, as the swap removes the menu or the
  dialog's anchor. Copy the Import page's nav poll or `js/import/watch-folders.js`.
- **Pass `current`, a `Const.NavEntry` key, with every nav reload.** The server alone marks the current entry and
  Settings link.
- **Measure the three width breakpoints of the nav in `core.css` again when an entry is added or widened.** Each is the
  width that the widest nav needs before that step, rounded up to a rem: an Admin's on the longest-named Settings page
  (its entry names the page), with a four-digit Triage count and the Dev menu. Give an entry's text a `.label`, apart from
  its `.count`, and the entry a `title`: a narrow window hides the label.
- **Aim a CSS rule at the nav's own cell** (`nav .search > form`, `nav > div`), never at `nav form` or `nav div`: the
  cells hold panels with forms and boxes of their own.
- **Show a moment through `includes/local_time`**, in the viewer's zone. An asset's import time alone is in the server's
  zone (`Util.inServerZone`), because a search by Date Imported cuts its days there.
- **Set a name that a user typed apart from the text beside it**, or a right-to-left name reorders its neighbors: make it
  a flex or grid item, or wrap it in U+2068 … U+2069 where no markup can be (`includes/page_title`).
- **Open a link in the Import page's content in a new tab.** Leaving the page ends an upload.
- **Login, Setup and the migration page have no snackbar** (no `html_common`): show what goes wrong in the page.

## Nav

- **The Library menu** (`includes/library_menu`) is built once, with the page: a nav reload renders an empty
  `hx-preserve` host. On Library Features, Overrides and Statistics and on both History pages a picked Library opens that
  same page, by the menu's `href` match in `includes/nav`; elsewhere it opens Browse.
- **The Settings menu** is not `hx-preserve`, so that each reload renders it anew by `current`.
- **The Triage count** is of results, so a Stack counts as one, as in the Triage summary. The Trash's is a Library stat,
  as the Trash folds no Stack.
- **The backup mark** (`BackupService.status.attention`, for Admins) is rendered on the System Backup option. The menu's
  build copies `[data-app-attention]`, without children, to the Settings entry.

## Nav refresh

- `reloadNav` (`js/common/navigation.js`) swaps the nav. The quick search form, the hosts of the Library menu and the
  theme menu, and `#searchPanel` are `hx-preserve`, and an open popover stays open only in a browser with
  `Element.moveBefore`.
- An element that a swap must keep has to be in the answer too, with its ID and `hx-preserve`. It may be empty there.
- Give each control of the nav an ID, or a reload loses its focus (**Keyboard focus**, `docs/ui/themes.md`).
- **To build a list again after a change, call `afterChange`, then the reload**: the count read then stands down. A
  folder delete calls `afterChange()`, then `reloadFolderTree`; a Location delete `afterChange({ only: LOCATIONS })`,
  then reloads its list.

### After an action on assets

The actions on assets given by ID and the report of every Batch op are in `js/assets/asset-actions.js`; what a dialog
confirmed is **What follows** (`docs/ui/batch-ops.md`).

- **Report the server's count, not the number asked for.** Nothing done is a warning, never a success. What the answer
  says stayed behind (`duplicates`, `external`) is a warning too.
- A sort takes every asked cell off the grid even where it counts fewer, as none is in Triage any longer.
- **`assetsMoved` takes `folderPath`**, the folder IDs from the root down (the ID alone for a folder that the explorer's
  tree does not list). It decides whether cells leave by the folder on show once the answer is in (`shownParams()`), as a
  move has no time limit.
- The sentence for External assets alone is in `BatchOp.externalStay`, in `reportOnlyExternal` (`asset-actions.js`) and
  in [user-facing-messages.md](user-facing-messages.md): change all three.

## Migration page

- **The steps may never come**, as a proxy may let no WebSocket through. The Start form works without them, and no text
  may claim what only the steps tell, such as that the database was copied.
- **Screen readers hear one live region**: a step's start, a failure, a lost connection and the end. Never bind a count
  to it.
- **Bind the steps to `view` alone.** An effect that reads a second property as well can run before `x-for` has renewed
  its step, and Alpine then drops its second run in that flush: the old step's text stays.

## Setup background

A module Worker (`js/setup-background/`) draws the scene behind the Setup form.

- **The scene is decoration.** Without OffscreenCanvas, or where the Worker fails, the canvas stays transparent. Build no
  fallback, and let nothing of the form depend on it.
- **A new color of the scene** is a `--setup-background-*` token in `css/pages/setup.css`. A Worker has no stylesheet, so
  `resolvePalette` sends it from the page as sRGB channels, and the Worker's `onInit` makes the fill.
- **Setup follows no theme** (`themed = false`), so the core colors it takes have their dark values.

## Settings screen

System Defaults, Library Features and Library Overrides are one form (`htmx/settings_form`, `js/settings-page.js`);
see **Settings** and **Adding a Setting** (`docs/runtime.md`). What Library Statistics counts is in **Library stats and
purging** (`docs/library-operations.md`).

- Backups, Statistics and Preferences share `body.settings` with these three.
- The reset button handles only a checkbox and a text input. A numeric `SettingType` joins the template's `number` class,
  which sets the field's width.
- **Features and Overrides send only the fields edited**, and one back at its Default as null. Sending an untouched field
  would turn a Default that has changed since into an override.
- Overrides names the Library's Storage even on a server without an Object store, as an Admin plans backups by it.

## History pages

Library History and User History are one page (`library_history`, `js/alpine/components/library-history.js`) over two
routes. What is recorded, and which entries offer an Undo: **The Library history** and **Undo**
(`docs/library-operations.md`).

- **The gate decides whose entries show, never a parameter.** User History's route sets the person itself and ignores
  `who`. Offer there no link to an entry that is not the reader's, such as an Admin's Undo of their change
  (`HistoryState.mayShow`): it would be a 404.
- **The address holds the filters, times as instants.** The script alone knows the reader's zone, so it makes the day
  headings and turns "Today" into a start and an end.
- **To show another entry, call `change(filter, { entryId })`**, which loads the list down to it, opens it and focuses it.
  First clear the filters that leave it out (`HistoryState.hiding`), or the server answers 404.
- **Give an entry no `hx-` attribute**: the script puts the entries in without `htmx.process`. Put each straight into its
  day, as Alpine does not start an element that is moved in the turn that adds it.
- **After an Undo or a change in the External folder history's dialog, read the list and the nav again.**

## Backup page

- **Back up now stays enabled while a backup runs**, and the server refuses it in its own words. It is outside the status,
  so that a read takes neither the press nor the focus from it.
- **The nav's mark and the status keep each other current**: where their `data-app-attention` differ, each has the other
  read again.
- **The list is read after the page, as its drive may hang.** Put whatever needs the drive in the list, like the warning
  about the Data directory's disk.
- `BackupController.restoreCommands` writes the restore commands: change it with `README-DOCKER.md` and
  `README-NATIVE.md`.

## Custom fields page

One dialog (`htmx/custom_field_form`, `js/alpine/components/custom-field-form.js`) adds and edits a field. The rules are
in **Custom fields** (`docs/organizing.md`).

- **The DOM alone holds the order and text of the Presets**, whose rows the server renders, values in use included. The
  script sends them as the form's `formdata` event fires.
- A save that would lose something comes back as the form with a notice, and "Delete and save" confirms its numbers. A new
  control that changes what would be lost resets `asksLoss`, so that the next save asks again.

## Duplicates page

`js/alpine/components/duplicates-page.js` over the boxes that `htmx/duplicate_sets` renders.

- **The boxes hold the state**: the checkbox is the pick, the radio the copy to keep. Keep no copy of either in a script,
  and never write to the `selectedAssets` store, which is the results' alone.
- **After every change, Undo or failure, read the whole list again** (`readAgain`), for as many sets as it showed. What is
  left of a set can be a set of its own, and later sets move up. A box whose set is unchanged stays in the page.
- **A copy shown large is a native modal `<dialog>`** (`copy-viewer.js`), outside the hosts of `js/common/modal.js`. It keeps
  every key from `js/global.js`, which does not know that it is open.

## Import page

What the page does with each answer to a file is in `js/import/upload-run.js`.

- **Read the Import history, an Import's files and the Watch folders' cards through `readAgain`** (`js/import-status.js`),
  never with a request of your own. It reads each part one request at a time, so that a read begun before a click does
  not undo the view the user picked.
- **A part's root has an ID and its route in `data-app-view-url`**, and a control in it names the view it asks for in
  `data-app-view`. The answer has the same root with the route of the view it shows, or the next read brings back another
  view.
- **A Watch folder card's action swaps nothing.** It declares `WATCH_FOLDERS_CHANGED_EVENT`, on which the cards are read
  again.
- **With "Delete imported files" on, keep the Watch folder dialog's notice and its Save wording**: nothing else warns
  before the server deletes files.

## Users page

- The tab and the filter are the state of `main`, above `#accounts`, which every change to an account reads again. Keep
  what must survive out of the cards. The Custom fields page does the same with its filter.
- In the account form, disable as well as hide an input that the chosen type may not have: hiding alone still sends it.
