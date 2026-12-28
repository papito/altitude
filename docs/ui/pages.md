# The nav, Permissions in the frontend, and the pages outside the main app

The nav and its reload, which controls an account sees, what the page does once assets have changed, and the Login,
Migration, Setup, Settings, Backup, Custom fields, Import and Users pages.

Paths such as `js/context.js` are under `altitude/static/`, and templates such as `includes/nav` under
`altitude/views/`. How a page starts is in **Template Layout** and **JS Directory ↔ Template Mapping**
(`docs/ui/wiring.md`). Who may call a route is in [requests-and-access.md](../requests-and-access.md).

## Do

### Controls follow Permissions

- **Offer an action only where the account holds what its request needs**, so that no control answers 403. Render the
  control, or build or bind it in a script, by the value the route's gate and the service read (**Permissions on routes**
  and **Rules past the decorators**, `docs/requests-and-access.md`). It is never the check: the server makes its own, per
  asset where the rule depends on the asset.
- **Ask `RequestContext` in a template and `context` (`js/context.js`) in a script.** An Admin holds every Permission,
  so test the Permission; the account type and `context.isAdmin()` are for what is an Admin's alone.
- **Put a rule that also depends on the view into a method of `RequestContext`**, beside `recyclesIn`, `restores` and
  `selectsAllIn`, and give a script its answer as an attribute (`data-app-recycles`), not the rule.
- **Do the same for a Feature that is off** (**Features**, `docs/runtime.md`): leave its controls out.
- **On the Import, Users and settings pages `context.holds` is always false**, as are `context.isAdmin`,
  `context.recyclesHere` and `context.hasFeature`: only `index.scala.html` puts `data-app-permissions` and the like on its
  body. Let the template decide there.
- **Leave out a control that the account may not use; do not disable it.** The one exception is a folder's Delete
  without Trash, which is disabled while the folder is not empty, as the count changes under a menu that stays.
- **A menu left with no action is `buildNoMenuCell()`** (`js/common/context-menu-markup.js`), so that the row keeps its
  grid columns.
- **Change `RequestContext.selectsAllIn` with the Trash's Batch ops.** Select all shows only where the bar has an op for
  everything it selects. Outside the Trash that is every account's Export. In the Trash, a new Batch op, or a change to
  who a button of the bar is for, changes both.

Easy to get wrong:

- Recycling, by the Batch ops' Trash or a drop, takes a Curate Permission in Triage, and Trash in Browse. Restore shows
  to the holder of either, as the Trash mixes assets recycled from both.
- The scripts send the triage filter for a member alone (`context.seesTriaged()`), since a Guest is refused it.
- A folder's "Search here" and "Export" are every account's, and a Guest's menu has nothing else. They are disabled on an
  empty folder, so that every folder's row looks the same. Of the two, the root folder has only "Export".
- The Change combobox of the Detail panel merges into a named Person only for Organize. Without it the same choice moves
  the one Face, which Edit metadata allows, and the option says so.
- Inside Curation every control is offered, since a set holds only the frames the account may curate
  (`AssetRules.curatedOwner`).
- Show original and the "Edited" badge are every viewer's, not only those of a holder of Edit images.
- The nav's Users entry follows Create Users or Create Guests in any Library, not only the current one
  (`createsAccounts`).

### The nav, the counts and the other pages

- **After a change to assets call `afterChange`** (`js/assets/after-change.js`), never the reload of one list. Say what
  changed: the `assetIds` or the `search` where the change names them, and whether the assets `left` the results. It
  updates the grid and the Selection and reloads every count (**Nav refresh**).
- **Follow up what the answer names, not what was asked.** The server leaves out what it could not take, and those
  assets keep their cells and stay picked (**After an action on assets**).
- **Render an element that a swap must keep in the answer too, with its ID and `hx-preserve`.** It may be empty there.
  One that the answer does not name is gone with the old content.
- **A read that nobody asked for never takes away what is in use.** A poll or a feed that swaps the nav or a list of
  cards skips its turn, or waits, while a menu, `#searchPanel` or `#popoverDialog` is open. A swap removes the menu, or
  the trigger that the dialog is anchored to. The Import page's nav poll and `js/import/watch-folders.js` are the
  patterns.
- **Pass `current` with every nav reload**, a `Const.NavEntry` key. The server alone marks the current entry, and the
  current page's link in the Settings menu.
- **Measure the nav's two breakpoints again when an entry is added or widened**, on the nav that the comment of
  `core.css` names. Give the entry's text a `.label`, apart from its `.count`, and the entry a `title`: a narrow window
  hides the label.
- **Aim a rule at the nav's own cell** (`nav .search > form`, `nav > div`), never at `nav form` or `nav div`: the cells
  hold the advanced search panel and menu panels, which have forms and boxes of their own.
- **Show a moment through `includes/local_time`**, which puts it in the viewer's zone. An asset's import time alone is
  text in the server's zone (`Util.inServerZone`), because a search by Date Imported cuts its days there.
- **Set a name that a user typed apart from the text beside it**: an element that is a flex or grid item, which is a
  bidi paragraph of its own, or U+2068 … U+2069 where no markup can be (`includes/page_title`). A right-to-left name
  otherwise reorders its neighbors.
- **Open a link in the Import page's own content in a new tab.** Leaving the page ends an upload.
- **Read the Import history and the Watch folders' cards through `readAgain`** (`js/import-status.js`), never with a
  request of your own (**Import history on the page**).

## Nav

`includes/nav` is the bar of every page behind a login. The quick search form is in `docs/ui/search-panel.md`, the theme
switch in **Themes** (`docs/ui/themes.md`).

- **The Library menu** (`includes/library_menu`) is built once, with the page, and a nav reload keeps what was built. On
  Library Features, Library Overrides and Library Statistics, a Library picked opens its own such page, as those have
  no picker.
- **The Settings menu** is a choice menu whose options are links and whose host is a nav entry (**Choice menus**,
  `docs/ui/dialogs.md`). It is not `hx-preserve`, as a nav reload has to render it anew by `current`.
- **The mark of the backups** shows on the menu's System Backups and on the Settings entry, for an Admin alone, while
  `BackupService.status` has an `attention`. The server renders it on the option, and the build of the menu copies it to
  the entry. The status is in memory, so every render of the nav has it with no query.

## Nav refresh

`reloadNav` (`js/common/navigation.js`) reads the nav again, with the current view from the search parameters store.

**What a reload keeps.** The quick search form, the Library menu's host and `#searchPanel` are `hx-preserve`: htmx moves
the live elements into the answer's placeholders, with their listeners and what was typed. An open popover stays open
only where the browser has `Element.moveBefore`. The focus goes to the new control of the same ID, so give each control
of the nav an ID (**Keyboard focus**, `docs/ui/themes.md`).

**The counts.** `afterChange` follows Curation and changes to External folders too. The head comment of
`js/assets/after-change.js` says what each kind of change updates, and what `only` narrows it to.

- The folder tree refreshes even while another tab is active, because the grid reads folder paths from it. Album,
  Location and Custom field counts refresh only while their tabs are active. Triage's part is in
  [Triage summary](results.md#triage-summary) and [TODO row](results.md#todo-row).
- **Reload a list that has to be built again after `afterChange`**, whose count read then stands down. So the delete of a
  folder, which recycles its assets, calls `afterChange()` and then `reloadFolderTree`, and the delete of a Location calls
  `afterChange({ only: LOCATIONS })` and then reloads its list. After a move that creates a folder, `folderAdded` reloads
  the tree ([What follows](batch-ops.md#what-follows)).

### After an action on assets

`js/assets/asset-actions.js` sends the actions on assets given by ID, and owns the words in which every operation is
reported. A drop and a button reach it through a listener and `app.assetActions`. An operation on a whole search, and the
purge and restore that a dialog sends, are followed up by the listeners of `js/listeners/assets.js` (**What follows**,
`docs/ui/batch-ops.md`).

- **Assets that left the view end in `afterChange({ assetIds, left: true })`**, a new action of the kind too.
- **A move ends in `assetsMoved`**, by a drop and by the Move to folder dialog alike. Whether the cells leave is decided
  once the answer is in, by the folder of the results on show (`shownParams()`), never by what was on show as the move
  began: it has no time limit, and other results can have landed.
- **The caller gives a move the path of the folder, as IDs from the root folder's down.** Of a folder that the
  explorer's tree does not list, the path is its ID alone, and the cells then leave the results of any other folder.
- **What is said is the server's count, not the number asked for.** Nothing done is a warning, never a success. A sort
  that took fewer still takes every cell off the grid, as none of the asked ones is in Triage any longer.
- **What an answer names as left stays in the grid and picked**, and the snackbar says so as a warning after what was
  done: `duplicates`, which are in the Trash still, as an asset with the same content exists, and `external`.

**External assets.** A move and a recycle leave them (**What a user does with its assets**, `docs/external-folders.md`).
After a drop and the Batch ops' Trash button, the JSON answer names them by ID. The submit of the Move to folder dialog
answers in a header, which cannot hold thousands of IDs, so it gives their number alone, and the page tells them by their
cells (`isExternalAsset`, `js/search-results/cells.js`): one with no cell in the grid is unpicked with the others.

The sentence for External assets alone is written twice, in `BatchOp.externalStay` and in `asset-actions.js`
(`reportOnlyExternal`), and listed in [user-facing-messages.md](user-facing-messages.md): change all three.

## Login page

A refused login comes back as the page with one error, whatever refused it, the login as typed, the `redirect` and never
the password (**Login and sessions**, `docs/requests-and-access.md`).

Login, Setup and the migration page have no snackbar, as they include no `html_common`. What goes wrong there has to come
back in the page, or nobody sees it.

## Migration page

`migration.scala.html` is what every address answers while the database is upgraded (**Route Layout**,
`docs/requests-and-access.md`). It shares the frame, the brand and the card of the login page (`css/pages/login.css`). To
the user it is an upgrade, never a Migration.

- **The template has the words of every state**, and the state alone decides which of them show. What names a step or a
  time comes with the feed, whose every message replaces the whole view (`viewOf`, `js/migration/status-view.js`).
- **The steps may never come**, as a proxy may let no WebSocket through. The Start form works without them, and no text
  may claim what only the steps tell, such as that the database was copied.
- **Without a socket the page asks the health check** (`recover`, `js/migration-page.js`), whose status decides between
  the login page, the starting state and a new socket.
- **Screen readers hear one live region**: a step's start, a failure, a lost connection and the end. Never bind a count to
  it.
- **Bind the steps to `view` alone.** An effect that reads a second property as well can run before `x-for` has renewed
  its step, and Alpine then drops its second run in that flush: the old step's text stays.

## Setup background

Behind the Setup form a module Worker (`js/setup-background/setup-background-worker.js`) draws an animated scene on an
OffscreenCanvas.

- **The scene is decoration.** Where the browser has no OffscreenCanvas, or the Worker fails, the canvas stays
  transparent. Build no fallback, and let nothing of the form depend on it.
- **A Worker has no stylesheet.** A new color is a `--setup-background-*` token in `css/pages/setup.css`, resolved by
  `resolvePalette` on the page, which sends sRGB channels, and made into a fill in the Worker's `onInit`.
- **The page has its own palette, the same in either theme**: the scene's tokens and the form's `--setup-form-*`. The
  style guide does not show or check them. The page never loads the remembered theme, so the few core colors that it takes
  have their dark values there.

## Settings screen

The settings pages share `body.settings`. System Defaults, Library Features and Library Overrides are one
form (`htmx/settings_form`, `js/settings-page.js`), whose checks and writes are in **Settings** (`docs/runtime.md`). What the
numbers of Library Statistics count is in **Library stats and purging** (`docs/library-operations.md`), and the shortcuts
of User Preferences are in `SHORTCUTS.md`.

- A new Setting shows with no change here: the form is built from the registry in `models/Settings.scala`. A new
  `SettingType` gets a text field unless the template says otherwise. The reset button knows a checkbox and a text
  input alone, and a numeric type joins the template's `number` class, which sets the field's width.
- Library Features and Library Overrides send only the fields edited, and one back at its Default as null. Sending an
  untouched field would turn a Default that has changed since into an override.
- Library Overrides names the Library's Storage on a server without an Object store too, as an Admin plans backups by it.
- A save reads the nav again, as it can take Triage's entry away or bring it back.

## Backup page

`backup.scala.html` swaps each of its parts by itself, and the comments of its templates say when. What a save checks and
what a run does is in [backup.md](../backup.md).

- **Back up now stays enabled while a backup runs**, and the server refuses it in words of its own. It is outside the
  status, so that a read takes neither the press nor the focus from it.
- **The nav's mark and the status follow each other** by their `data-app-attention`: where the two differ, each has the
  other read again, so they agree after one round.
- **The list is read after the page**, as its drive may hang. So whatever needs the drive goes there, as the warning that
  the directory is on the Data directory's disk does.
- `BackupController.restoreCommands` writes the restore commands: change it with **The command**
  ([backup.md](../backup.md)).

## Custom fields page

`custom_fields.scala.html` is open to whoever holds Manage metadata. The rules are in **Custom fields**
(`docs/organizing.md`). The dialog (`htmx/custom_field_form`, `js/alpine/components/custom-field-form.js`) is that of a
new field and of an edit:

- **The server renders every row of the Presets**, those of the values in use too. The DOM alone holds their order and
  their text, and the script sends them from it as the form's `formdata` event fires.
- Values in use beyond `MAX_VALUES_LISTED` are counted, not listed, as every save sends the rows. The server makes Presets
  of the values without them.
- **A save that would lose something comes back as the form** with a notice of what, and "Delete and save" sends the
  numbers of the notice as confirmed. A new control that changes what would be lost resets `asksLoss`, so that the next
  save asks again.

## Import page

`pipeline.scala.html` holds the upload sections, the Watch folders and the Import history. The server's side is in
**Uploads** and **Import history and the status feed** (`docs/import.md`) and in
[watch-folders.md](../watch-folders.md). What the page does with each answer to a file, on a Cancel and when the user
leaves is in the head comment of `js/import/upload-run.js`.

### Import history on the page

`js/import-status.js` keeps the history live from the status feed, and its header says how. What it asks of others:

- **Each part is read one request at a time**: the history's list, the files of one Import, the Watch folders' cards.
  What is asked for while a read is out is read after it, so a view that the user picked is not undone by a read that
  began before the click.
- **A part's root has an ID and its route in `data-app-view-url`**, and a control in it the view it asks for in
  `data-app-view`. The answer has the same root with the route of the view it shows, or the next read brings back
  another view.
- **An upload announces nothing to the history.** The page that uploads learns of its own Import from the feed, as every
  other open page does.

### Watch folders on the page

- An action on a card swaps nothing and declares `WATCH_FOLDERS_CHANGED_EVENT`, as the dialogs and the status feed do. One
  listener reads the cards again (`js/import/watch-folders.js`).
- What a card says to anybody but an Admin names no other directory (**Name no other directory in a status reason**,
  `docs/watch-folders.md`).
- With "Delete imported files" on, a notice in the Watch folder dialog (`htmx/watch_folder_form`) says how many files the
  path holds now and what becomes of them, and Save is worded for it. Keep both: nothing else warns before the server
  deletes files.

## Users page

`users.scala.html` opens from every Library for whoever creates accounts in any. The rules for the accounts are in
**Account management** (`docs/requests-and-access.md`).

- The tab and the filter are the state of `main`, above `#accounts`, which every change to an account reads again. Keep
  what must survive out of the cards. The Custom fields page does the same with its filter.
- In the account form an input that the chosen type may not have is disabled as well as hidden. Hiding alone would still
  send it, so a new control that depends on the type needs both.
