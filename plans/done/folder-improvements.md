# Folder improvements

## Goals

As stated during the planning session. Each is a group below, and more may join them.

1. A deleted folder whose assets have all been purged does not leave its row in the database for good.
2. A folder with no data has the Search option of its context menu disabled.
3. The Add folder dialog has a text link under its field, "Add multiple", to add several folders under one parent at once.
   A click adds 4 more fields. All are validated and added together. The endpoint fails with a validation error if two or
   more have the same name or already exist. Additional fields left empty are ignored.
4. The grid shows each asset's folder path as a metadata field, turned on and off in the view options as the other fields
   are. A folder icon on the left leads it, in place of a name ("Folder:"). A path too long for its row is cut off with an
   ellipsis, and hovering over it shows the full path in a tooltip.

## Groups

| Group | What it does | Where |
|---|---|---|
| 1. Deleting spent folders | A sweep deletes the rows of deleted folders that nothing needs any more | Server, with a schema change |
| 2. Search here on an empty folder | The folder's ⋯ menu shows Search here disabled while the folder has no assets | Frontend |
| 3. Adding several folders at once | "Add multiple" in the Add folder dialog: up to 5 folders under one parent, all or none | Server and frontend |
| 4. The folder path in the grid | "Folder Path" in View settings: each asset's folder path under its thumbnail | Server and frontend |

The groups do not depend on each other: each can be reviewed and merged on its own, in any order, and updates the guides
it touches in the same change. The numbers of the decisions and of the changes run through all of them.

## Decisions

Those marked **Confirmed** are settled. Each other one is the recommended answer, to confirm before its group starts.

| # | Group | Question | Recommendation |
|---|---|---|---|
| D1 | 1 | When are spent folders deleted? | **By a sweep of every Library, at startup and daily**, not in the purge's last step (**Why a sweep**). |
| D2 | 1 | An Import in the history went into the folder. | **Confirmed.** It does not hold the folder. Before the folder is deleted, its path is written onto the finished Imports that went into it, which then let go of it. An Import in progress holds its folder (**What the history keeps**). |
| D3 | 1 | Is there a grace period? | No. Nothing of a spent folder can be restored, so there is nothing to wait for. |
| D4 | 1 | Does the user see or start the sweep? | No. It is logged, and has no Setting, route or text. |
| D5 | 2 | What is a folder with no data? | **Confirmed.** One whose row shows no count: no assets in it or in any folder below it, as the tree counts them now. In Browse with the triaged items hidden, a folder of triaged assets alone is empty too (**What counts as empty**). |
| D6 | 2 | Disabled how? | The option stays in its place, dimmed, and can be neither clicked nor focused. No text says why: the row shows no count. |
| D7 | 2 | A Guest's folder menu is Search here alone. | It still opens, on the one disabled option, so every folder's row looks the same to them. |
| D14 | 2 | Delete goes stale in the same menu (**Delete has the same fault**). Is it fixed here? | **Confirmed.** Yes, by the same check. |
| D22 | 2 | Does the advanced search offer a folder or a Location with no assets? | **Confirmed**, added during the work. No: its Folder and Locations fields offer those a search in the picked Search in would find something of, as its People field does. The fields that pick a destination folder still offer every folder (**The advanced search's options**). |
| D8 | 3 | Can "Add multiple" be clicked again for more? | **Confirmed.** No. The link goes once clicked, so a dialog adds 5 folders at most. |
| D9 | 3 | One of the names is refused. | **Nothing is added.** The dialog stays with everything typed, and every refused name has its reason under its own field, not only the first. |
| D10 | 3 | Two fields hold the same name. | The later one is refused, the first is not. Names are the same by the Name key, as they are in a folder: "Beach" and "BEACH" are one name. |
| D11 | 3 | The first field is empty and others are not. | The first is refused as required. Only the additional fields may be empty. |
| D12 | 3 | A deleted folder, or in Browse a Triaged folder, holds one of the names. | **Confirmed.** It is no error: the deleted one is restored and the Triaged one adopted, as a single add does (**What already exists means**). |
| D13 | 3 | How is the form submitted with 5 fields? | By an **Add folders** button that comes with the fields, and by Return in any of them (**Return needs a button**). |
| D15 | 3 | What does the dialog look like? | **Confirmed.** As chosen in the [playground](folder-improvements-playground.html) (**The look**). |
| D16 | 4 | What leads the row? | **Confirmed.** A folder icon on the left, in place of the label the other fields have. |
| D17 | 4 | What is the field called, where is it, and is it on? | "Folder Path", after File Name in View settings and in the cell. Off until turned on, as every field but the TODO row is. |
| D18 | 4 | Which part of a long path is cut? | **The folders above.** The folder's own name stays: `Family › Holid… › Lisbon` (**What is cut**). |
| D19 | 4 | What does an asset in no folder show, at the top level or in Triage? | No row, as Asset detail has none. In Triage the TODO row already says "No folder". |
| D20 | 4 | Which views have it? | Every grid: Browse, Triage and the Trash, where it is the folder a restore puts the asset back in, deleted or not. |
| D21 | 4 | Does a cell on show follow a change of its path? | Yes. A move of the asset, and a rename or a move of any folder on its path, show at once, with no request of their own (**Keeping it current**). |

## Group 1: Deleting spent folders

A deleted folder is only marked (`folder.is_recycled`), so that restoring one of its assets brings it back. Once its
assets are purged nothing can bring it back that way, yet its row stays, invisible in the app and read by every
`FolderService.getAll`.

A **spent folder**, in this plan and the code alone (no user ever sees one, so `CONTEXT.md` gains no term), is a
recycled folder that nothing needs: no asset, no child folder, no Watch folder and no Import in progress.

### How it is today

- `LibraryService.deleteFolderById` marks the folder and its live subfolders recycled, and recycles their assets.
- A purge deletes asset rows and never looks at a folder. A folder that was empty when deleted is never near a purge.
- Nothing deletes a folder row but the cascade from its Library: `FolderService.deleteById` and `deleteByQuery` throw.
- A spent folder returns in one way: a folder of its name is added under the same parent (`addOrAdopt`), or an import
  sorts into that path (`ensurePath`). Its row is then restored, with its old ID.

Four foreign keys refer to a folder, none with a delete action:

| Reference | Does it need a recycled folder? |
|---|---|
| `asset.folder_id` | Yes: for an asset in the Trash, or one marked for purging and not deleted yet |
| `folder.parent_id` | Yes: while a child is needed, so is its parent |
| `watch_folder.dest_folder_id` | Yes: the Watch folder is paused until the folder is restored or replaced |
| `import.dest_folder_id` | While the Import is in progress. Once it is closed, only its path is needed |

### Why a sweep

The purge deletes each asset in a transaction of its own, which locks the asset's row first. A folder may only be deleted
under the tree's turn (`FolderService.lockTree`), which **Lock order** puts before any row lock. The purge would need a
second transaction per asset, taking the whole tree's turn each time: 10,000 times for a Trash of 10,000. It would also
miss folders empty when deleted, and those a Watch folder releases later, so a sweep would be needed anyway.

The cost is that a spent folder can stay for up to a day, which nobody can see.

### What the history keeps

`import.history.days` is 0 by default, which keeps the history forever. If an Import held its folder for as long, a
folder that was ever a destination would never be deleted, nor would the folders above it.

A closed Import uses its destination for one thing: the "into Trips/Lisbon" of its line in the Import history. So the
sweep writes that path onto the Import and clears the reference, in the transaction that deletes the folder.

- While the folder exists, in the Trash or not, the history shows its path as it is now, so a rename shows. After that it
  shows the path the folder had last.
- An Import in progress is never touched. No destination means Triage, so clearing its reference would send its remaining
  files there. Today they fail with the destination in the Trash, and still do.
- `ON DELETE SET NULL` would not do: the history would say "Triage" of files that never went there.

### What changes for a user

Only what follows a re-add of a spent folder's name, once the sweep has run: the folder is a new one, with a new ID.

- A link to the old folder no longer leads to the re-added one.
- A spent folder of Browse re-added in Triage is today restored as a folder of Browse. It is now added as a Triaged
  folder, as any new folder there is.

### Changes

1. **Schema**, in both `all.sql` files, as **Schema migrations** has it: no new migration, no new version, and the
   database is recreated. There is no production data to keep.
   - `import.dest_path`, text that may be empty: the path of a destination that is deleted. `ImportRow` and `Import` gain
     it. No destination and no path is Triage.
   - An index on `import (dest_folder_id)` where it is set. The sweep finds a folder's Imports by it, and the database
     checks the foreign key by it for every folder deleted.
   - The foreign keys stay without a delete action. They are the safety net: a reference the sweep misses fails it and
     loses nothing.
2. **The DAOs.**
   - `FolderDao.getSpent()`: the context Library's recycled folders that no asset, child folder, Watch folder or Import in
     progress refers to. Never the root, which is its own parent. An asset marked for purging still holds its folder.
   - `ImportDao.releaseDestination(folderId, path)`: writes the path onto the closed Imports of the folder and clears their
     reference.
3. **`FolderService.deleteSpent(): Int`.** In one transaction it takes the tree's turn. Then, until there is none, it reads
   the spent folders, releases the Imports of each with its path, and deletes them. It repeats because deleting a folder
   can leave its parent spent, and it goes from the deepest up, so a path is always read while the folders above it are
   there. It logs the number at INFO when there is one, and at DEBUG otherwise.
   - Under the turn no restore, add, move or import completion can be about to use a folder it deletes.
   - The Imports' rows are written after the turn. The writers of an Import that take the turn write one in progress, which
     the sweep leaves alone, so the two never wait on each other.
   - `ImportService.open` reads its destination without the turn, but refuses a recycled one. A delete and a sweep would
     both have to commit between its read and its insert, and the foreign key then refuses the insert.
   - `deleteById` and `deleteByQuery` keep throwing: a folder is still never deleted on request.
4. **`LibraryService.deleteSpentFolders()`**, over `forEachRepository`. A Library that fails is logged at ERROR and the
   next one still runs; it never throws, as `ImportService.pruneOrLog` does not. It runs:
   - Daily, in the scheduled task that prunes the Import history, after the prune, so no path is written onto an Import
     about to go. The task's value in `Altitude` is renamed for both jobs.
   - At startup (`App`), after `imports.startup()`, which closes the Imports a restart cut off and prunes, and before
     `watchFolder.start()`. Purges requeued at startup run in the background, so their folders go in the next day's run.
5. **The Import history** (`ImportService.history`) shows an Import's stored path, else its folder's path, else Triage.
   Comments that become false go with it: "A folder is recycled, never deleted on its own" at the foreign keys in both
   `all.sql`, "A folder is never deleted, only recycled" at `ImportService.lostDestination` (still right for the Imports it
   reads, which are in progress), and "none for Triage" at `Import` and `ImportEntry`.
6. **Guides.**
   - `altitude/AGENTS.md`: the sweep in **Library stats and purging**; the sweep among those that take the tree's turn, in
     **Lock order** and in **Sorted on arrival**; the startup steps and the history's path in **Import Pipeline**; and in
     **Triaged folders and Locations**, that a recycled folder is restored by name only until it is deleted as spent.
   - `docs/READINESS.md`: the list of scheduled jobs.
   - `docs/test-coverage.md`: the tests below.

### Tests

Written first, red then green, in `FolderServiceTests` on both engines unless noted.

- **The question that started this:** a folder of 10 assets is deleted and its assets purged; the sweep deletes its row.
  It is run through the purge pipeline, not by deleting rows.
- A folder that was empty when deleted is deleted.
- A deleted tree three levels deep, its assets purged, goes whole in one call.
- Kept: a folder with one asset in the Trash, whose restore then brings the folder back; a folder whose asset is marked
  for purging but still there; a parent of a kept folder, while the kept folder's spent sibling goes.
- Kept: the destination of a Watch folder, with the folders above it. Once the Watch folder is removed, they go.
- Kept: every live folder, empty ones and the root included.
- The Import history (`ImportServiceTests`):
  - A closed Import into a folder three levels deep, the whole tree deleted and swept: the folders go, and the history says
    the same full path before and after.
  - A folder renamed, then deleted and swept: the history says the new name.
  - An Import in progress keeps its folder and its reference, and its next file fails with the destination in the Trash. It
    is not sent to Triage. Once the Import is closed, the folder goes.
  - An Import into Triage still says Triage, and one into a live folder is not written.
- A spent folder's name added again after the sweep makes a new folder, and in Triage a Triaged one.
- One Library's sweep leaves another's spent folders. `deleteSpentFolders` goes on to the next Library when one fails.
- **Every reference is known.** The foreign keys to `folder` are read from the database's own catalog and compared with
  the four the sweep tests, so a new table that refers to a folder fails here and not in a nightly log.
- **Turns,** on PostgreSQL (`whileHolding`): a sweep waits for a restore under way and then keeps the folder it brought
  back.

**Speed.** Measure once on both engines with 1,000 spent folders and 10,000 Imports in one Library. The sweep holds the
tree's turn, which imports and moves wait for, so it should stay under about a second.

## Group 2: Search here on an empty folder

A non-root folder's ⋯ menu opens with **Search here**, which opens the Advanced search with that folder chosen. On a
folder with no assets that search can find nothing, so the option is shown disabled.

### How it is today

- `js/common/folder-tree.js` builds each row's menu once, as it renders the tree, and Search here is always enabled. The
  root has none, and albums and Locations do not offer it.
- The menu markup (`buildContextMenuCtrl`) has no notion of a disabled action, and `core.css` has no look for one.
- The menu component (`js/alpine/components/context-menu.js`) already leaves disabled buttons out of its initial focus
  and its arrow keys.
- **Counts change under a menu that stays.** After a move, a recycle, a restore or an import, `refreshFolderCounts`
  writes the new numbers into the rows and leaves the menus as they were built. An option disabled only as the menu is
  built would stay disabled on a folder that has just received its first asset.

### Delete has the same fault

An account with Organize and without Recycle may delete only an empty folder, since a delete recycles what the folder
holds. Whether its menu has Delete is decided as the menu is built. After the counts change, the menu can lack Delete on a
folder that has become empty, or offer it on one that no longer is. The server checks the delete either way, so nothing is
recycled that should not be.

### What counts as empty

The count the row shows (`numOfAssets`), which takes in every folder below and leaves the Trash out:

- A folder with no assets of its own but some in a subfolder is **not** empty: Search here covers the subfolders.
- A folder whose assets are all in the Trash is empty: the Advanced search never searches the Trash.
- In Browse with "Show triaged items" off, a folder that holds triaged assets alone is empty, as its row says. The
  Advanced search could still reach them, by choosing Triage or All in Search in. The user gets there by showing the
  triaged items, which counts them and enables the option, or from Triage.

Enabling the option in that last case would need a second count from the server for each folder, and would offer a search
that opens on Library and finds nothing until Search in is changed.

### The advanced search's options

The panel's Folder and Locations fields follow the same thought: what a search can find nothing of is not offered. The server
counts by the panel's Search in, as it does for People, so a folder of triaged assets alone is offered under Triage and All and
not under Library. A folder counts the assets of every folder below it. One already chosen keeps its chip.

The Import page's destinations and the Watch folder form ask the same route for their folders, and an empty folder is a good
destination. So a field that picks a destination says so in its request, and is offered every folder it is offered today.

### Changes

7. **The folder model says whether it is empty** (`js/models/folder.js`): `isEmpty()`, from the row's count as it stands.
   The count is kept on the row as a number, beside `data-num-of-children`, and written by the render and by the patch of
   the counts, so nothing parses the "(12)" a user reads.
8. **A menu action can be disabled** (`js/common/context-menu-markup.js`): an action may carry `isDisabled`, a function
   asked each time the menu opens (the panel's `beforetoggle`, before the component picks what to focus), which sets the
   button's native `disabled`. *Why:* asked at opening it is always right, and the count refresh needs no knowledge of
   menus. An action without it is built as today.
9. **Search here passes it** (`js/common/folder-tree.js`): disabled while its folder is empty. A menu already open when
   the counts change stays as it opened. The search it offers is harmless: it finds nothing.
   **Delete passes it too**: an account with Organize and without Recycle always has Delete in the menu, disabled while
   the folder is not empty. With Recycle it is never disabled, and without Organize it is not there, as today.
10. **The look** (`core.css`): a disabled action of a context menu is dimmed, with no hover tint and the default cursor,
    as **Control states** has it for a disabled button.
11. **The style guide**: the sample row's menu shows a disabled action, and the text of **Menus & dialogs** says when a
    folder's Search here is one.
12. **Guides.** `altitude/views/AGENTS.md`: **Context menus** (the disabled action, and Search here's rule), **Control
    states**, and **Controls follow Permissions**, where a Guest's menu on an empty folder is named and Delete's rule
    changes from absent to disabled.
    `docs/test-coverage.md`: the tests below.

Added during the work:

30. **The options with nothing to find are left out** (`SearchService.folderOptions` and `locationOptions`,
    `SearchPanelController`), by the assets the request's `view` and `triaged` put in scope. A request for a destination folder
    carries a parameter that says so, which the upload sections and the Watch folder form send, and leaves no folder out for
    being empty.

### Tests

- Node (`scripts/test-js`, a new `folder-menu.test.mjs` over the stand-ins): an action's `isDisabled` is asked at every
  opening; an action without it is never disabled; a folder is empty at a count of 0 and not at 1, and follows a count
  that is patched.
- In the browser, on a scratch instance:
  - An empty folder's Search here is dimmed and a click does nothing. The menu opens focused on Add folder, and the
    arrow keys pass Search here by.
  - Moving an asset in enables it, and moving it out disables it, with no reload in between.
  - A parent whose only assets are in a subfolder has it enabled.
  - "Show triaged items" switches it for a folder of triaged assets alone.
  - As a Guest, an empty folder's menu opens on the one disabled option, and Escape closes it.
  - With Organize and without Recycle, Delete is disabled on a folder with assets and enabled on an empty one, and follows
    a move in or out with no reload. With Recycle it is enabled on both.

## Group 3: Adding several folders at once

### How it is today

- One dialog, `htmx/add_folder_dialog`, serves the explorer's "Add folder" button (into the root) and every folder
  menu's "Add folder" (into that folder). It has one field and no button: Return submits it.
- `FolderActionController.htmxAddFolder` hands the name to `FolderService.addOrAdopt`. `FolderForm` holds the name to its
  rules and words what the add refuses as the form's errors, by field. A refused form replaces itself in place with what
  was typed.
- A success reloads the tree and opens it down to the parent (`folderAdded`). It shows no message, unless a Triaged folder
  was adopted.

### What already exists means

Each name gets the answer a single add gives it today (`addOrAdopt`):

| What holds the name under the parent | The add |
|---|---|
| Nothing | Adds the folder |
| A live folder | Refused: "Folder name already exists at this level" |
| A Triaged folder, adding in Triage | Refused: "A Triaged folder already has this name at this level" |
| A Triaged folder, adding in Browse | Adopted: it enters Browse. Browse may not list it, so a refusal would have no reason the user can see |
| A deleted folder | Restored, empty of its old contents. It does not count as existing |

### Return needs a button

A browser submits a form that has no submit button on Return only while it has a single text field. With 5 fields Return
would do nothing. So the additional fields bring an **Add folders** button with them, which also makes Return work from any
field. The dialog with one field still has no button.

### The look

| Part | Look |
|---|---|
| A field, the one field too | Compact: padded by `--space-3` and `--space-4`, in `--font-size-base`, with the placeholder "New folder name" |
| The link | "Add multiple", centered, `--space-7` below the field or its error. In `--theme-primary-text` and `--font-size-base`, underlined at all times |
| Several fields | `--space-4` apart. They appear at once, with no motion |
| Their numbers | 1 to 5, one before each field, centered in a column `--space-6` wide and `--space-4` from the field. In `--theme-neutral-3`, and in `--theme-neutral-4` once the field is filled. The one field has none |
| An additional field, empty and without the focus | Recedes: no fill, and a `--border-hairline-dashed` edge in `--dashed-border-color`. With the focus it looks as any field does |
| A refused field | The `--error-color` edge alone, without the fill. Its reason is under it, in line with the field and not with the number |
| The button | "Add folders", `.action-button.primary`, centered, `--space-6` below the fields |
| The title | "Add folder" with one field, "Add folders" with several |

The dialog's width stays `--popover-form-width`. All of this is the Add folder dialog's alone, but for the link, whose class is
for any dialog: Rename and the other one-field dialogs keep the larger field, and the fill of a field in error.

A field in error shows no ring when it has the focus, as everywhere in the app. Without the fill too, the caret alone tells
which of several refused fields has the focus.

### Changes

13. **The names' fields** (`Api.Field.Folder`): the first stays `name`, and the additional ones are `name2` to `name5`, one
    list in one place. *Why:* a request with `name` alone is today's, each error has a field of its own, and the server
    reads no more names than the list has, whatever a request holds.
14. **`FolderService.addAll(names, parentId, fromTriage)`**, which answers an `Added[Folder]` for each, in one transaction
    under the tree's turn. It reads the parent once, checks every name, and only then writes:
    - The checks: the folder rule (`validName`), a name an earlier one has by its Name key, and a live folder that holds
      it. Any refusal throws one exception that says which names were refused and why each was, and nothing is written.
    - The writes are `addOrAdopt`'s for each name. What decides between a refusal, an adoption and a restore moves out of
      `addOrAdopt` into a function both use, so the two cannot disagree.
    - The tree's turn is held from the first check, and every writer of a folder takes it, so what was checked is still
      true when it is written. `addOrAdopt`'s comment says that an add takes one name lock: several are safe for the same
      reason, and the comment says so.
15. **`FolderForm`** trims the additional names, drops the empty ones, holds the rest to the bounds of the first, and turns
    the service's refusal into errors by field. A repeated name has words of its own: "This name is already in the list"
    (`Const.Msg.Err`). A refused parent is shown once, as today. Rename and the Move to folder dialog's new folder keep to
    the one name.
16. **The route** (`htmxAddFolder`) calls `addAll` for one name and for several, so there is one path. It stays at its URL,
    with its Permission (Organize).
17. **The dialog** (`htmx/add_folder_dialog`):
    - The field and its error become one block that the five fields share. Each additional field has an `aria-label` of
      its own ("Folder name 2").
    - Under the first field is the link: a real button that looks like a link. Alpine swaps it for the 4 fields and the
      Add folders button (`x-if`, so fields not asked for are not in the form), keeps what was typed in the first, puts the
      focus in the first empty field and makes the title "Add folders" (`$store.modal.title`).
    - A refused form that was sent with the additional fields, filled or not, comes back with all of them showing, the
      focus in the first refused one and the title "Add folders" (`data-app-modal-title`). Whether it had them is read from
      the form as sent, since `FolderForm` drops the empty names.
    - Its own styles (**The look**) go in a new `htmx/add_folder_dialog.css`, imported in `app.css`, as a template's do. The
      numbers are text the stylesheet generates, with an empty alternative: each field is named by its `aria-label`. A field
      is filled or empty by `:placeholder-shown`, with no script. The button's gap overrides the `--space-5` of the
      popover's rule for a form's button.
18. **The link's look** (`core.css`): one class, for any dialog, with the look in **The look**. It is not a direct child of
    the form, as the popover's rule for a form's button would space it as the action. One text button that reads as a link
    exists, the Edit panel's Reset (`#editPanel .edit-reset`), in the same color and size and not underlined. It takes the
    class too, and its own rule keeps only what differs, so it looks as it does today.
19. **What follows the add.** `folderAdded` carries the names that were adopted as a list, from both its sources (this
    dialog, and a move that made its folder), and `js/listeners/folders.js` words one or several: `Triaged folders "Trips"
    and "Work" already existed and are now in Browse`. Nothing else is announced, as today: the tree shows the new
    folders.
20. **The style guide**, in **Menus & dialogs**: the link, live, and a paragraph on the Add folder dialog with the values of
    **The look**. A specimen shows the dialog with several fields, one of them refused and one empty. What the section on
    fields says of a field in error (the fill and the edge) and of a popover form's action (`--space-5` below the fields)
    names this dialog as the exception.
21. **Guides.** `altitude/AGENTS.md`: **Triaged folders and Locations** (adoption and the success detail of several),
    **Sorted on arrival** (the adds that take the tree's turn) and the key file row of `FolderForm`.
    `altitude/views/AGENTS.md`: **Explorer action dialogs**, which says each dialog holds one field, the `folderAdded`
    event, **Forms** (this dialog's refused field has no fill) and **Modals** (its action's gap).
    `docs/guide.draft.md`: the line on Add folder. `docs/test-coverage.md`: the tests below.

### Tests

Service and route tests are written first, red then green.

- `FolderServiceTests`, both engines:
  - Five names add five folders under the parent, in Browse and in Triage, where each is a Triaged folder.
  - One live name among five adds none. Neither does a repeated one, spelled in another case. With several refused, each
    is named with its own reason.
  - A deleted folder's name restores that folder beside the new ones. In Browse a Triaged folder's name adopts it, with the
    folders above it.
  - A deleted folder and a Triaged folder named beside a refused name stay as they were: neither restored nor adopted.
  - A parent in the Trash, or no folder at all, adds none.
  - On PostgreSQL, two adds at once of overlapping names (`contend`): the second is refused whole.
- `FolderActionControllerTests`:
  - The dialog opens with one field, the link and no button, under the title "Add folder".
  - Empty and blank additional names are ignored, and a form with the first alone adds one folder, as today.
  - An empty first name beside filled ones is refused at the first.
  - A refused form comes back with every name typed and each error at its own field, and adds no folder. It is in the
    "replace in place" form the other dialogs answer.
  - A refused form sent with the additional fields, all of them empty too, comes back with the five fields, the Add folders
    button and the title "Add folders". One sent with the first field alone comes back with the link and no button.
  - A name past the limit and one with a control character are refused at their own fields. A sixth name is not read.
  - The success detail names the adopted folders.
- In the browser, on a scratch instance:
  - The link by mouse and by keyboard, where the focus goes, and the title changing with it.
  - Return from the first, a middle and the last field.
  - The popover growing from a row near the bottom of the window, where it must stay beside its row and scroll rather than
    run off. It did in the playground, in Chrome. There it opens above its row and grows upward, so the first field moves
    up by about 165px as the link is clicked: check that what was typed is easy to find again.
  - The parent opening on the new folders.
  - The look in both themes: the numbers, a field receding and coming back as it is typed in and emptied, and a refused
    field, in line with its error. The Edit panel's Reset looks as before.

## Group 4: The folder path in the grid

### How it is today

- Under each thumbnail the server renders every metadata field, shown or not: a row per field, with a label ("File:"), on
  one line cut with an ellipsis, and its full text in a `title`, the browser's own tooltip. The app has no tooltip of its
  own.
- A switch of View settings puts one class on the grid (`show-fileName`), and the stylesheet shows that field in every
  cell, pages still to come included. The browser remembers the fields shown.
- A cell carries its asset's folder as `data-folder-id`. Nothing reads it, and a cell that stays on show after a move
  keeps the old one.
- A page of results reads no folder name. A path is read for one folder at a time (`FolderService.getPath`), for Asset
  detail and the results title.

### What is cut

A thumbnail is 200px wide, which leaves the path 25 to 30 characters. Cut at its end, as a file name is, the folders of one
deep branch would read nearly the same: `Family › Holidays 2024 › L…`. So the names above give way first, and the folder's
own name is cut, at its end, only once it does not fit alone.

### Keeping it current

A path changes under a cell that stays on show in two ways: its asset is moved, or a folder on the path is renamed or
moved. The page already reads the whole folder tree again after each:

- After a move of assets, `refreshFolderCounts` reads it, whichever explorer tab is on show.
- After a rename or a move of a folder, `reloadFolderTree` does. It reads nothing while another explorer tab is on show,
  but a folder can be renamed or moved only from the folders tab.

That answer has every live folder's name and parent, so the paths are written into the cells from it. An op on everything a
search matched runs the search again, whose cells are new.

### The look

| Part | Look |
|---|---|
| The icon | `fa-folder`, in the labels' `--theme-neutral-3` and the row's font size, `--space-2` before the path. It never shrinks. A Triaged folder's is the same: the cell has its "TRIAGE" marker |
| The folders above | In `--theme-neutral-3`, set back as the search panel's folder options set them, without the labels' tracking |
| The folder's own name | In the row's `--theme-neutral-4`, with the `›` before it, so the separator shows when the names above are cut |
| The tooltip | The full path, `Family › Holidays 2024 › Lisbon`, from anywhere on the row, cut or not |

### Changes

22. **The paths of many folders in one read.** `FolderDao.getPaths(folderIds)` answers each folder's path by its ID, in one
    statement whatever their number, and `FolderService.getPaths` hands it on. `getPath` and `getAncestors` use the same
    statement, for one folder. As theirs, a path takes in the deleted folders and ends at a cycle. An ID that names no
    folder of the Library has no entry, and no ID is no read. *Why:* a page of 50 assets can lie in 50 folders, and
    `getAll` would read every folder of the Library for each page scrolled to.
23. **The results read their page's paths** (`SearchResultsController`), after the page's rows as the TODO rows are read:
    once per page, for the folders of its assets, the root and none left out, in every view. A read past the time limit is
    the same 503. It is read with the field off too, as the server does not know which fields a browser shows. Both grid
    templates hand each cell its path, a `NamedPath`, so the separator and the full text are those of the search panel.
24. **The row** (a new include, `includes/folder_path_row`, used by `htmx/result_cell` and the style guide), after the file
    name: the icon, hidden from a screen reader, which hears "Folder:" instead (`.visually-hidden`); the folders above; the
    folder's own name; and the full path as the row's `title`. An asset in no folder has the row too, empty and `hidden`, so
    a move into a folder fills it and no script builds markup of its own.
25. **The stylesheet** (`includes/search_results.css`): the field in both lists of rules, the one that opens the strips and
    the one that shows the row. The row is a flex row, where the others are blocks, and the `hidden` one stays hidden.
26. **The switch** (`htmx/view_settings_dialog`): "Folder Path", after "File Name". The memory of the fields shown takes
    any field's name, so nothing else changes there.
27. **The cells follow the folder tree** (a new `js/search-results/folder-paths.js`):
    - `js/common/folder-tree.js` hands it each tree it reads, from a reload and from a count refresh, once the answer is
      known to be the latest, and before the count refresh returns for want of a folders tab.
    - It writes the path of every loaded cell whose folder the tree lists, and hides the row for the root. A folder the tree
      leaves out, as one just deleted, leaves its cells as they are. It runs with the field off too, so turning the field
      on reads nothing.
    - `assetsMoved` (`js/assets/asset-actions.js`), which follows a drop and the Move to folder dialog alike, first puts the
      destination in `data-folder-id` on every cell the moved assets still have.
    - Turning the tree into paths is DOM-free, for the Node tests. The separator the client writes is one constant, which
      takes the place of the one written into `wordsOf` (`js/fragments/folders-on-show.js`).
28. **The style guide**, beside the TODO row in **Badges & states**: a cell with a path that fits, one that is cut and one
    whose own name is cut, with the values of **The look**.
29. **Guides.**
    - `altitude/views/AGENTS.md`: **Metadata field visibility** (this row has an icon for a label, and can be hidden),
      **Selection** (the list of what changes a loaded cell), **Folder asset counts** and the bullets of
      `reloadFolderTree` (the answer also updates the cells' paths), and **Nav refresh** (what follows a move).
    - `altitude/AGENTS.md`: the paragraph on `htmx/result_cell` and the page's read, and `getPaths` among `FolderDao`'s
      recursive statements.
    - `docs/guide.draft.md`: the line on **⚙ View**. `docs/test-coverage.md`: the tests below.

### Tests

Service and route tests are written first, red then green.

- `FolderServiceTests`, both engines: the paths of several folders at once, nested ones that share the folders above among
  them, each the same as `getPath` gives; a deleted folder's; none for an unknown ID; no statement for no ID; a cycle stored
  in the tree ends. `RepositoryIsolationTests`: none for another Library's folder.
- `SearchResultsControllerTests`:
  - A cell has its folder's path, the folders above apart from its own name, and the full path in the `title`. A name with
    markup in it is escaped in both.
  - An asset at the top level has a hidden, empty row, and so has one in no folder in Triage.
  - The Trash shows the path of a deleted folder. Triage shows a Triaged folder's.
  - Grouped by Location, each of an asset's cells has the row. A page scrolled to has it as the first does.
  - A page reads the paths once, however many folders it has, and not at all when no asset of it is in one.
- Node (`scripts/test-js`, a new `folder-paths.test.mjs`): the paths of a tree, the root's being none; every cell of a
  moved asset takes the new folder and then its path; a renamed folder changes the cells of the folders below it too; a
  folder the tree leaves out changes nothing; a superseded answer writes nothing; with another explorer tab on show a
  move still updates the cells.
- In the browser, on a scratch instance:
  - The switch shows and hides the rows, in pages scrolled to as well, and is remembered after a reload.
  - A short path, a long one and a long name alone: what is cut, and the tooltip with the full path on each.
  - A drop, the dialog's move and its new folder, with the folders tab on show and with another. A rename and a move of a
    folder above.
  - The row in both themes, beside the other fields, and over Triage's stripes.

## With the External folders plan

`plans/done/external-folders.md` touches every group. Whichever lands second adapts:

- **Group 1.** Both plans change the schema, `import` included, so doing both before there is data to keep recreates the
  database for free. That plan adds a table that refers to `folder`, so `getSpent` has to leave out a folder that
  `external_folder` refers to; the test of the references fails until it does. Its finisher can leave the mirrored folders to the
  sweep, or delete them at once by the same method. It still has to delete the top folder itself, together with the
  configuration that refers to it.
- **Group 2.** An External folder's menu holds Search here too, and takes the same rule.
- **Group 3.** That plan refuses an add under an External folder, and an add of a name an External folder holds at the top
  level. Both checks belong in what `addOrAdopt` and `addAll` share.

## Left out

- Filtering recycled folders in `FolderService.getAll`. Its callers need them, and with the spent ones gone few are left.
- Telling the user, in the folder's Delete dialog or the purge's, that the folder will be gone for good.
- Anything else an empty folder could do differently: a click on its name still searches it and shows the Empty state.
- Adding several albums, Locations or Categories at once, and several new folders in the Move to folder dialog, which makes
  one folder per move by its own plan.
- Nested paths typed as a name ("Trips/Lisbon"): the 5 folders are siblings.
- A path in the grid that can be clicked, as Asset detail's can: a click under a thumbnail does nothing today, for any
  field.
- Sorting or grouping the grid by folder path.
