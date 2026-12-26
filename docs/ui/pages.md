# The nav, Permissions in the frontend, and the pages outside the main app

The nav bar and its reload, which controls each Permission shows, what the page does once assets have changed, and the
Login, Migration, Settings, Custom fields, Import, Users and Setup pages. Read **Do** before you add an action control
to any page, and the rest before you change the nav, the counts or one of those pages.

Paths such as `js/context.js` are under `altitude/static/`, and templates such as `includes/nav` under
`altitude/views/`. How a page starts (`startNavPage()`, `html_common`, where its components are registered) is in
**Template Layout** and **JS Directory ↔ Template Mapping** (`docs/ui/wiring.md`). Who may call a route is in
[requests-and-access.md](../requests-and-access.md).

## Do

### Controls follow Permissions

- **Offer an action only where the account holds what its request needs**, so that no control answers 403. Render the
  control, or build or bind it in a script, by the value the route's gate and the service read. It is never the check:
  the server makes its own, per asset where the rule depends on the asset.
- **Ask `RequestContext` in a template and `context` (`js/context.js`) in a script.** An Admin holds every Permission,
  so test the Permission; the account type and `context.isAdmin()` are for what is an Admin's alone.
- **Put a rule that also depends on the view into a method of `RequestContext`**, beside `recyclesIn`, `restores` and
  `selectsAllIn`, and give a script its answer as an attribute (`data-app-recycles`), not the rule.
- **Do the same for a Feature that is off** (**Features**, `docs/runtime.md`): leave its controls out.
- **On the Import, Users and settings pages `context.holds` is always false**, as are `context.recyclesHere` and
  `context.hasFeature`: only
  `index.scala.html` puts `data-app-permissions` and the like on its body. Let the template decide there.
- **Leave out a control that the account may not use; do not disable it.** The one exception is a folder's Delete
  without Trash, which is disabled while the folder is not empty, as the count changes under a menu that stays.
- **A menu left with no action is `buildNoMenuCell()`** (`js/common/context-menu-markup.js`), so that the row keeps its
  grid columns.
- **Change `RequestContext.selectsAllIn` with the Trash's Batch ops.** Select all shows only where the bar has an op for
  everything it selects. Outside the Trash that is every account's Export. In the Trash, a new Batch op, or a change to
  who a button of the bar is for, changes both; `SearchResultsControllerTests` fails when they differ for any one
  Permission.

What each account sees. The check itself is in the template or the script that makes the control:

| The account | Sees |
|---|---|
| Any account | The nav's Settings menu, with User Preferences; outside the Trash, Select all and the Batch ops bar's Tools menu, with Export |
| Is a member (no Guest) | The nav's Triage and Trash, Library: Statistics in the Settings menu, the panel's "Search in", "Show triaged items". The scripts send the triage filter for a member alone (`context.seesTriaged()`), since a Guest is refused it |
| Holds Import, on a server with Import on | The nav's Import |
| Holds Organize | The Move to menu and the two removals of the Batch ops bar; Triage's button that moves assets out of it; the explorer's Add buttons and the ⋯ actions of folders, albums and Locations; drags of folders and People, and drops on a folder, an album, a Location or a Person; a Person's cover, Hide, Show, Discard and "Merge into …"; where an upload lands |
| Holds Trash | The Batch ops' Trash and the drop on the Trash in Browse; Restore; Delete of a folder that is not empty, beside Organize |
| Holds Curate own or Curate all | Every way into Curation, `?curate=` in the address too, and the queue's count; the Batch ops' Trash and the drop on the Trash in Triage; Restore |
| Holds Edit metadata | A Person's rename, the corrections of the Detail panel's People section, the forms of its Fields, Shift Created Date in the Tools menu, and in a Library with Custom fields Edit fields beside it and the explorer's Fields tab with its drags |
| Holds Manage metadata | Custom fields in the Settings menu |
| Holds Edit images | The Edit toggle, the Edit panel and its stage tools. Show original and the "Edited" badge are every viewer's |
| Holds Purge | Purge and Empty Trash |
| Holds Create Users or Create Guests in any Library | The nav's Users and that page, with Add User (`createsAccounts`) |
| Has the Create Libraries flag | "New library…" in the Library menu |
| Is an Admin | All of it, and alone: Defaults, Library overrides and Backup in the Settings menu, with the mark of a backup that needs attention, "Add External folder", an External folder's actions and the root folder's "External folder history", "Add Watch folder" and a Watch folder's actions, an account card's ⋯ menu |

Four of these are easy to get wrong:

- Restore shows to the holder of either Permission, as the Trash mixes assets recycled from Browse and from Triage. The
  server checks each asset by where it was.
- A folder's "Search here" and "Export" are every account's, and a Guest's menu has nothing else. They are disabled on an
  empty folder, so that every folder's row looks the same. Of the two, the root folder has only "Export".
- The Change combobox of the Detail panel merges into a named Person only for Organize. Without it the same choice moves
  the one Face, which Edit metadata allows, and the option says so.
- Inside Curation every control is offered, since a set holds only the frames the account may curate
  (`AssetRules.curatedOwner`).

### The nav, the counts and the other pages

- **After a change to assets call `afterChange`** (`js/assets/after-change.js`), never the reload of one list. Say what
  changed: the `assetIds` or the `search` where the change names them, and whether the assets `left` the results. It
  updates the grid and the Selection and reloads every count, and the folder tree and the Location list render in full
  where more than a count changed (**Nav refresh**).
- **Follow up what the answer names, not what was asked.** The server leaves out what it could not take, and those
  assets keep their cells and stay picked (**After an action on assets**).
- **Render an element that a swap must keep in the answer too, with its ID and `hx-preserve`.** It may be empty there.
  One that the answer does not name is gone with the old content.
- **A read that nobody asked for never takes away what is in use.** A poll or a feed that swaps the nav or a list of
  cards skips its turn, or waits, while a menu, `#searchPanel` or `#popoverDialog` is open. A swap removes the menu, or
  the trigger that the dialog is anchored to. The Import page's nav poll and `js/import/watch-folders.js` are the
  patterns.
- **Pass `current` with every nav reload.** The server alone marks the current entry, and the current page's link in
  the Settings menu, by a `Const.NavEntry` key.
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
- **Read the Import history and the Watch folders' cards through
  `readAgain`** (`js/import-status.js`), never with a request of your own (**Import history on the page**).

## Nav

`includes/nav` is the bar of every page behind a login. An entry with nothing behind it is `.empty`, with "(0)" in its
label, and no link. The quick search form is in `docs/ui/search-panel.md`, the theme switch in **Themes**
(`docs/ui/themes.md`).

- **The Library menu** (`includes/library_menu`) is a choice menu whose options are links (**Context menus**,
  `docs/ui/dialogs.md`). It is built once, with the page, and a nav reload keeps what was built. So a Library created in
  another tab appears at the next full page load.
- **The Settings menu** is a choice menu of the settings pages, whose options are links: Defaults, Library overrides,
  Library: Statistics, Custom fields, Backup and User Preferences. A Guest has the last alone, and a User the statistics
  too. Custom fields is there for whoever holds Manage metadata. Its host is a nav entry (**Choice menus**,
  `docs/ui/dialogs.md`), so its trigger is the whole entry, and on a settings page it names that page. It is no
  `hx-preserve`: a nav reload renders it anew by `current`, and the swap's hydration builds it.
- **The mark of the backups** is a warning icon on the menu's Backup and on the Settings entry, for an Admin alone, while
  `BackupService.status` has an `attention`. Its tooltip and its name say why. The server renders it on the option, and the
  build of the menu copies it to the entry, over the corner of the icon, so it does not widen the nav. Every render of the
  nav has it, with no query. Only the Backup page reads the nav again for it (**Backup page**).
- **The account cell** (`includes/account_menu`) opens the account info dialog, and that one the Change password dialog
  in its place. A change of password revokes every session of the account, answers with a new cookie for this one, and
  closes the page's sockets for good. `js/listeners/account.js` then connects them again.

## Nav refresh

`reloadNav` (`js/common/navigation.js`) reads the nav again, with the current view from the search parameters
store. `afterChange` asks for it beside the other counts.

**What a reload keeps.** Preserve the quick search form, the Library menu's host and `#searchPanel` by ID.
htmx moves the live elements into the response's placeholders, keeping listeners and draft input. It uses
`Element.moveBefore` where available to keep an open popover open. The `insertBefore` fallback closes it.
The focus goes to the new control of the same ID, so give each control of the nav an ID (**Keyboard focus**,
`docs/ui/themes.md`).

**The counts.** Call `afterChange` after asset mutations, Curation and changes to External folders. Its
module, `js/assets/after-change.js`, has the list of the counts, each asked for once, and what `only` narrows
it to. The folder tree refreshes even while another tab is active, because the grid reads folder paths from
it. Album, Location and Custom field counts refresh only while their tabs are active.
[Triage summary](results.md#triage-summary) and [TODO row](results.md#todo-row) cover Triage's part.

A caller says `only: ALBUMS` where album memberships alone changed, `only: LOCATIONS` where Location
memberships alone did, and `only: FIELDS` where values in Custom fields alone did. A list that has to be built again is reloaded after `afterChange`, whose count read
then stands down. Changes to the folder hierarchy use `reloadFolderTree`. Deleting a folder recycles its
assets, so the delete calls `afterChange()` before reloading the tree, and deleting a Location calls
`afterChange({ only: LOCATIONS })` before reloading its list. For a move that creates a folder, let
`folderAdded` handle the tree reload.
[What follows](batch-ops.md#what-follows) describes the event order.

### After an action on assets

`js/assets/asset-actions.js` sends the move, the recycle, the sort, the album and Location changes and a dropped value of
assets given by ID, and owns the words in which every operation is reported. A drop and a button reach it through a listener and
`app.assetActions`. An operation on a whole search, and the purge and restore that a dialog sends, are followed up by
the listeners of `js/listeners/assets.js` (**What follows**, `docs/ui/batch-ops.md`).

- **Assets that left the view end in `afterChange({ assetIds, left: true })`**: a recycle, a purge, a sort out of
  Triage, and a restore that left none behind. Their cells leave the grid, they are no longer picked, and every count
  reloads. A new action of the kind ends there too.
- **A move ends in `assetsMoved`**, by a drop and by the Move to folder dialog alike. Whether the cells leave is decided
  once the answer is in, by the folder of the results on show (`shownParams()`), never by what was on show as the move
  began: it has no time limit, and other results can have landed. The cells leave in the Trash, and in the results of a
  folder that the destination lies outside of.
- **The caller gives a move the path of the folder, as IDs from the root folder's down.** Of a folder that the
  explorer's tree does not list, the path is its ID alone, and the cells then leave the results of any other folder.
- **What is said is the server's count, not the number asked for.** An asset may have been recycled or sorted meanwhile.
  Nothing done is a warning, never a success. A sort that took fewer still takes every cell off the grid, as none of the
  asked ones is in Triage any longer.
- **What an answer names as left stays in the grid and picked**, to be dealt with next, and the snackbar says so as a
  warning after what was done. A move answers `{moved, restored, duplicates, external}`, a recycle `{recycled, external}`
  and a sort `{sorted}`, each with `undo`, the ID of its Undo, if it changed anything. `duplicates` are in the Trash
  still, as an asset with the same content exists.

**External assets.** A move and a recycle leave them (**What a user does with its assets**, `docs/external-folders.md`).
The page learns which they are in two ways:

- After a drop and the Batch ops' Trash button, by the IDs in the JSON answer. An asset whose page of the grid is folded away
  stays picked too.
- After the Move to folder dialog, by the cells (`isExternalAsset`, `js/search-results/cells.js`). A dialog's submit
  answers in a header, which cannot hold thousands of IDs, so it gives their number alone. One with no cell in the grid
  is therefore unpicked with the others.

The dialogs, and the snackbar of a move or a recycle of External assets alone, tell of them in the same words, which differ
by op: a move's cannot be moved, a recycle's cannot be moved to Trash. They are written twice, in `BatchOp.externalStay` and in `asset-actions.js`, and listed in
[user-facing-messages.md](user-facing-messages.md): change all three.

## Login page

`login.scala.html` is a plain form post, with no htmx request and no page module. A refused login comes back as the page
with one error, whatever refused it, the login as typed, the `redirect` and never the password (**Login and sessions**,
`docs/requests-and-access.md`).

Login, Setup and the migration page have no snackbar, as they include no `html_common`. What goes wrong there has to come
back in the page, or nobody sees it.

## Migration page

`migration.scala.html` is what every address answers while the database is upgraded (**Route Layout**,
`docs/requests-and-access.md`). It shares the frame, the brand and the card of the login page (`css/pages/login.css`). To
the user it is an upgrade, never a Migration.

- **The template has the words of every state**, and the state alone decides which of them show. The server renders the
  page in the state at the time of the request. What names a step or a time comes with the feed, whose every message
  replaces the whole view (`viewOf`, `js/migration/status-view.js`). The page stays blank until the first one, for a
  second at most, so that the steps do not push the rest aside.
- **The steps may never come**, as a proxy may let no WebSocket through. The Start form works without them, and no text
  may claim what only the steps tell, such as that the database was copied.
- **Without a socket the page asks the health check, once a second.** `ok` opens the login page, `starting` shows that
  state, and any other status opens a new socket. After 5 seconds with neither a message nor `starting`, a notice says
  that the connection is lost.
- **Screen readers hear one live region**: a step's start, a failure, a lost connection and the end. Never bind a count to
  it.
- **Bind the steps to `view` alone.** An effect that reads a second property as well can run before `x-for` has renewed
  its step, and Alpine then drops its second run in that flush: the old step's text stays.

## Setup page

A field error comes back as the form, redrawn with the error under its field, all that was typed but the passwords, and
the focus on the first refused field. Where the server has an Object store, the form asks for the first Library's
Storage (**New library dialog**, `docs/ui/dialogs.md`). While a submission is out, `setup-page.js` keeps the form
`aria-busy`, which shows the spinner on its button after a second. A failed submission is told above the form, in
`#serverError` (`setup-page.js`), and the next submission hides it. Only a plain-text 400 is the route's own refusal,
written for people, and its text is shown; any other failure shows a fixed text that sends the reader to the server log,
and a submission with no answer says the server did not respond.

## Settings screen

The settings pages share `body.settings`, which lays out `main`. Defaults and Library overrides (`settings.scala.html`)
are the Settings form; Backup is a page of its own kind (**Backup page**), and so is Library: Statistics (**Library
statistics**); User Preferences (`preferences.scala.html`)
has one tab, Keyboard shortcuts (`htmx/shortcut_list`): a group to a screen, laid out as the Settings form's groups are
(`.form-group`, `htmx/settings_form.css`), then the table of keys a focused control takes. What the keys are and how
they change is in `SHORTCUTS.md`.

- A changeable shortcut's keys are a button that opens Change shortcut (`htmx/change_shortcut_dialog`); a fixed one has
  a lock. A changed one has a Reset, which opens Change shortcut instead where another shortcut has the default or its
  alias by then.
- After a change the list is read again by `SHORTCUTS_CHANGED_EVENT` (`registerShortcutListeners`,
  `js/listeners/account.js`). It is morphed, not replaced: the browser's scroll anchoring follows focused keys that a
  swap moves, to the bottom of the page.

The form (`htmx/settings_form`) is the page's own and its save's answer, and swaps itself. So nothing is bound to a
field: the reset button and what Save sends are listeners on the body (`js/settings-page.js`). What a save checks and
writes is in **Settings** (`docs/runtime.md`), and the words of the marks under **Settings** in
`docs/ui/user-facing-messages.md`.

- On Defaults the form shows every Setting of this engine, and a Server setting has the System-wide pill: after its
  label, or on its group's heading where the group holds no other. Reset fills in the Setting's default.
- With the Library's overrides, the form is that of Library overrides: the Library settings alone, under a heading
  with the Library's name. A field holds the override, or else the Default as it is, with no mark; an overridden one has
  a badge after its label and a chip with the Default. The reset button reads Revert to default, fills in the Default,
  and shows only on a row that is overridden or edited. Show only overridden is CSS alone, and keeps a row with an
  error in sight.
- The line under that heading names the Library's Storage, and an Object store's bucket. An Admin plans backups by it,
  so a server without an Object store shows it too. It does not say whether the files can be reached.
- Library overrides sends only the fields edited, those whose value differs from the one the row was rendered with
  (`data-setting-saved`). One reverted (`data-setting-reverted`), or edited back to the Default it shows, goes as null.
  So a field left alone or reverted follows the Default, even one changed on Defaults since the page was rendered:
  sending the old Default would make it an override.
- On Library overrides, the nav's Library menu opens the Library overrides of the Library picked (`includes/nav`), as
  the page edits the current Library and has no picker of its own. Library: Statistics does the same.
- A new Setting shows with no change here: the form is built from the registry in `models/Settings.scala`. A new
  `SettingType` gets a text field unless the template says otherwise. The reset button knows a checkbox and a text
  input alone, and a numeric type joins the template's `number` class, which sets the field's width.
- While the Triage switch is unchecked, a notice under it says how many assets the save would sort, as that cannot be undone:
  the Library's, or on Defaults those of every Library that follows it (`TriageService.triagedCount`). It comes with the
  form, and CSS shows it by the box (`.while-unchecked`).
- A save reads the nav again, as it can take Triage's entry away or bring it back.
- Save sticks to the bottom of the window, over the fields. Whatever can take the focus has a `scroll-margin-bottom`
  taller than that bar, or Tab would leave the focused field behind it.
- Defaults sends every field, so a rule between two Settings with words for each is reported under the one whose
  value the save changes: a recovery window raised past the External folder history is refused under the window
  (**Settings**, `docs/runtime.md`).

## Backup page

`backup.scala.html`, an Admin's, is laid out as the Settings form is. What a save checks and what a run does is in
[backup.md](../backup.md). Its parts, but for Back up now, are swapped each by itself:

- **The status** (`htmx/backup_status`) comes with the page. While a backup runs it has an element that reads it again every
  2 s, and once none runs it has none. The status is also read again when the page learns that its own is out of date: after a
  save, after Back up now, whether that started a backup or was refused, and when the nav has come with another mark. Each such
  read has the page read the list again too, unless a backup runs. A backup that starts by the schedule shows at one of these,
  or at the next load of the page.
- **Back up now** is beside the status and not in it, so a read takes neither the press nor the focus from it. So it stays
  enabled while a backup runs, and the server refuses it in words of its own. CSS hides it as long as the status says that the
  page has to be saved first (`data-app-needs-save`).
- **The nav's mark follows the status.** When their `data-app-attention` differs, as after a backup ends or a save, the page
  reads the nav again. It waits in a hidden tab, and while the nav has the focus, or a menu or a dialog is open that the swap
  would close. A nav that still differs then has the status read again, so the two agree after one round.
- **The form** (`htmx/backup_form`) swaps itself and declares `SETTINGS_SAVED_EVENT`, on which the status and the list are read
  again. Each field is named by its column (`FieldConst.Backup`), as the service names its errors, and the first refused one
  takes the focus. The weekday and the time are always sent; CSS alone hides them where the schedule has no use for them. A
  checkbox, of which there is one for the Previews and one for the JSON copy, is sent only while it is checked. A notice names
  the Libraries on Object stores, whose files no Backup has.
- **The list** (`htmx/backup_list`) is read after the page, as its drive may hang: then it says so after
  `BackupService.DESTINATION_LIMIT`. The warning that the directory is on the Data directory's disk is there for the same
  reason. Chips say, by a Backup's manifest, that it lacks originals, that Previews were left out or that it has a JSON copy.
  Its restore commands are `hx-preserve` by its path, so they stay open when the list of the same directory is read again.
  `BackupController.restoreCommands` writes them, the path quoted for a shell. They go with **The command** in
  [backup.md](../backup.md). If the Backup has a JSON copy, a line under them names the other engine that it can be restored
  on (`otherEngine`): the one that its manifest does not name. In the form, it is the one that this server does not use.

## Library statistics

`statistics.scala.html`, a member's, is a snapshot: nothing on it updates while it is open. What the numbers count is in
**Library stats and purging** (`docs/library-operations.md`).

- The tiles are of the kept numbers and come with the page.
- The breakdowns (`htmx/stats_breakdown`) are read after it, as they count every asset of the Library. A breakdown has no row
  for what the Library has none of, such as External folders. Their wrapper is `display: contents`, so their cards
  are on the page's grid.
- A bar is a row's share of its card's assets, not of their size. A row's class gives it its color (`--tally-color`).
- Years taken is a chart (`includes/years_chart`) hidden from a screen reader, which has the same table as the other cards,
  with their hidden column headings.

## Custom fields page

`custom_fields.scala.html` has a row for each field, and is open to whoever holds Manage metadata. The rules are in
**Custom fields** (`docs/organizing.md`).

- The filter is the state of `main` (`customFieldsPage`), above `#customFields`, as on the Users page. Every change
  declares `CUSTOM_FIELDS_CHANGED_EVENT`, whose listener shows the message and reads the list again.
- The number of assets is counted as the delete dialog counts it (`CustomFieldService.countAssets`), so the two agree.
- A row shows at most 12 Presets, and how many more there are.

**The dialog** (`htmx/custom_field_form`, `js/alpine/components/custom-field-form.js`) is that of a new field and of an edit:

- **The server renders every row of the Presets** (`includes/custom_field_preset`), those of the values in use too, which are
  read as the switch turns Presets on. The DOM alone holds their order and their text, and the script sends them from it
  as the form's `formdata` event fires. A new row is a copy of a template.
- Over 1,000 values in use are not listed, only counted (`MAX_VALUES_LISTED`): every save sends the rows, and the server
  makes Presets of the values without them.
- A stored Preset, or a value in use, stays in the list, marked as deleted, until the save, with a Keep button. A new one
  is removed at once.
- **A save that would lose something comes back as the form** with a notice of what, which takes the focus, and with
  "Delete and save" as the main action. That sends the numbers of the notice as confirmed. Any change of what would be lost
  takes the notice and the numbers away (`asksLoss`), so the next save asks again.
- With Presets turned off, what was done to them in the list is not saved. The list is kept in the open form, in case they
  are turned on again.
- What a type may not have is hidden. The script sends its switch as off, and the fieldset of the colors is disabled.

## Import page

`pipeline.scala.html` holds the upload sections, the Watch folders and the Import history. The server's side is in
**Uploads** and **Import history and the status feed** (`docs/import.md`) and in
[watch-folders.md](../watch-folders.md).

### An upload

The `importUploads` component is the two sections, `js/import/chosen-files.js` says which files are sent and under which
path, and `js/import/upload-run.js` sends them. One upload runs at a time. It opens an Import, sends a request per file,
three at a time, and closes the Import.

- The names left out are the server's one list (`IgnoredFiles`), which the page gets in `data-app-ignored-files`. Add a
  name there alone. The one folder that was chosen, or dropped by itself, is taken whatever its name, as a Watch
  folder's directory is.

What happens to a file that does not go through:

| The answer | What the page does | The Import history |
|---|---|---|
| None, or a 5xx but the 503 below | Sends it again after 1 s and after 3 s, then has the server record it and goes on | Failed |
| The file, with the outcome `failed` | Counts it as failed and goes on | Failed, with the reason |
| A 400 (a bad path, an empty file) | Counts it as failed and goes on | Nothing |
| Any other refusal: the Import takes no more files, the account may no longer import, the Library's files cannot be reached (a 503 with a reason) | Ends the upload, in the server's words, and closes the Import | What had arrived |

- **Cancel** stops the sending and closes the Import. **Leaving the page** closes it too, by a `pagehide` beacon, as the
  browser drops the requests. Either way what has arrived is imported, and the rest is not sent.
- **While the Library is Unreachable** the page is rendered with a notice (`includes/files_unreachable`), to an Admin
  with the reason, and its upload sections take nothing (`data-app-uploads-closed`). It learns of a change at its next
  load alone. On a page from before, the server refuses to open the Import, so no file is sent.
- An Import that could not be closed stays in progress until the server restarts. The page says so, if it is still open.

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

An Admin's actions on a card are direct `PUT`s that swap nothing and declare `WATCH_FOLDERS_CHANGED_EVENT` with their
message, and with `pending` where it shows as information. The dialogs declare it too. The status feed's
`{"watchFolders": true}` dispatches the same event with no message, for a change made on another page or by a scan. One
listener reads the cards again on either (`js/import/watch-folders.js`), so an action never swaps its own card. Scan now
stays enabled while the Library's files cannot be reached, and the server's refusal says so.

A card whose deletions wait for a deleted External folder says until when (`WatchFolderCard.heldUpBy`, its `.held-up`
line). An Admin's names the External folder, its Library where that is another, and that Purge now in its history ends
the wait; anybody else's, as every holder of Import reads the cards, says only that a deleted External folder holds
them up, until when, unless an Admin purges it now (**Name no other directory in a status reason**,
`docs/watch-folders.md`). The dialog's refusal of a path at such a directory says until when it can be restored.

In the Watch folder dialog (`htmx/watch_folder_form`) a switch saves nothing. With "Delete imported files" on, a notice
says how many files the path holds now and what becomes of them, and Save is worded for it. Keep both: nothing else
warns before the server deletes files.

## Users page

`users.scala.html` opens from every Library for whoever creates accounts in any (`createsAccounts`). The rules for the
accounts are in **Account management** (`docs/requests-and-access.md`).

- The tab and the filter are the state of `main` (`usersPage`), above `#accounts`, so that they outlive a read of the
  cards. Keep what must survive out of the cards.
- Every change to an account declares `ACCOUNTS_CHANGED_EVENT`, in a dialog or on a menu's entry. Its listener says the
  message and reads the cards again (`registerUsersListeners`).
- The filter makes no request. It compares names under the server's fold (`partialMatchKey`, `js/common/name-key.js`),
  as every filter of names in the page does.
- The account form (`htmx/account_form`) adds and edits. It renders no account type, Library or Permission above the
  creator's ceiling, not even disabled.
- In that form an input that the chosen type may not have is disabled, so that the browser leaves it out of the request.
  Hiding alone would still send it, so a new control that depends on the type needs both.

## Setup background

Behind the Setup form (`setup.scala.html`) a module Worker draws an animated scene on an OffscreenCanvas, so that the
page's thread draws nothing. `js/setup-background/setup-background.js` is the page's side and
`setup-background-worker.js` the scene. They talk by plain objects with a `type`: the page posts `init`, then `resize`,
`visible` and `motion` as the canvas, the tab or the reduced-motion preference changes, and the Worker answers `ready`
once, after its first frame.

- **The scene is decoration.** Where the browser has no OffscreenCanvas, or the Worker fails, the canvas stays
  transparent. Build no fallback, and let nothing of the form depend on it.
- **A Worker has no stylesheet.** A new color is a `--setup-background-*` token in `css/pages/setup.css`, resolved by
  `resolvePalette` on the page, which sends sRGB channels, and made into a fill in the Worker's `onInit`.
- **The page has its own palette, the same in either theme**: the scene's tokens and the form's `--setup-form-*`, which
  `css/htmx/setup_form.css` uses. The style guide does not show or check them. The page never loads the remembered
  theme, so the few core colors that it takes (`--error-color`, `--theme-neutral-4`) have their dark values there.
