# The External folder history in a dialog of its own, filtered and paged

## Goals

As stated at the start of the work:

- The History button beside "Add External folder" (`_ensureAddControl`, `js/common/folder-tree.js`) goes away.
- History is opened from a History item in each External folder's ⋯ menu, which leads to the same dialog the button
  opened.
- The History dialog works like the Move to folder dialog: the middle of the dialog scrolls with the history's entries.
- The history is read up to 500 entries at a time, and "Show more" adds the next 500.
- The history can be read of one External folder alone: the one whose ⋯ menu opened it is chosen at once.
- The top of the dialog toggles between "All" and "*[Folder name]* only": the whole Library's history and the folder's.
- The Admin chooses which changes to see: one kind of change, several, or all of them.
- The Admin chooses a range of dates to read the history within.

## Words

The glossary's **External folder history** is a record of **entries**, each the record of one change of an External
folder, of a **kind** (`ExternalHistoryKind`). "Event" is not used for an entry: it is under the term's _Avoid_ in
`CONTEXT.md`, and in the code it is a DOM or htmx event. The UI's filter of kinds is labeled **Changes**, its chips are
**groups** of kinds, and the list counts **entries**. The groups, the toggle and the chips are words of the UI: they go
in `docs/ui/explorer.md`, not in `CONTEXT.md`. The glossary's entry no longer says where the history is shown.

## Decisions

Each was put as a question during the planning session; the answer is the one chosen.

| # | Question | Decision |
|---|---|---|
| D1 | Where is the history read once the button is gone? | In the History dialog alone, opened from an External folder's ⋯ menu. The External folder dialog no longer shows its history. |
| D2 | How does an Admin reach the history when the Library has no live External folder? | They do not: the gap is accepted. A deleted External folder is restored or purged now from the History of another External folder, which can be added at any path. |
| D3 | How does "Show more" page? | By a cursor: 500 entries at a time, each page from after the last entry shown by `(created_at, id)`, on the order of `external_history_01` and `_02`. No cap on how many are shown: `MAX_ENTRIES` and "Earlier entries are not shown" go. The cursor goes with the filters. |
| D4 | How does the dialog come back after Purge now and Restore? | Under the same filters, read in one go from the newest entry through the one acted on, which is open and focused; "Show more" goes on after it. The entry that the action wrote is not shown where the filters leave its kind out. An entry pruned meanwhile brings back the first page with the notice at the top. |
| D5 | The scope toggle | A two-button segmented control, "All" and "*[current name]* only", on the folder's side as ⋯ opens it. It filters by the External folder's ID, so its entries from before a rename or a path edit are in it. The line of each entry's External folder, its name and path as they were, is shown in "All" alone. Restore and Purge now of a deleted External folder are offered wherever its entry is shown, which is in "All" alone, as a live folder has no deletion that stands. |
| D6 | What the Admin chooses changes from | 8 groups of kinds, all on by default, and never none: the last one on cannot be turned off. The server takes kinds, so the groups are the UI's alone. |
| D7 | The date range | `DateRange` and the `dateRange` component as they are: whole days, both ends included, either open, by the server's time zone as Date Imported is, compared bare with `created_at`. No range by default. |
| D8 | When the filters apply, and the top of the dialog | On change, with no Search: the toggle and each chip at once, the date range as Flatpickr closes on a range or the field is cleared. Each change replaces the list, scrolls it to its top and says "N entries" politely; a read still out is dropped for the newest. The top stays in place: the toggle, then the groups as toggle chips that wrap (as Move to folder's Recent destinations), then the date range. The entries scroll between the top and the dialog's foot. No band: the dialog confirms nothing. |
| D9 | Does the External folder dialog lead to the history? | Yes: a History button in its band, which opens the History dialog, on the folder's side, in its place. |
| D10 | "Events" or "entries" | "Changes" for the chips' label, "entries" for what the list holds. "Event" goes under the glossary term's _Avoid_. |
| D11 | The messages that send the Admin to the history | They keep naming "the External folder history", which is true while another External folder exists. `MESSAGES.md` says where History is opened from. The delete dialog of the Library's last External folder adds where to restore it from. |
| D12 | Tests | The list under **Tests**, approved as it stands. |

The groups (D6):

| Chip | Kinds |
|---|---|
| Removals | `Removed`, `RemovedGone` |
| Removal holds | `HoldBegun`, `HoldEnded`, `ChangesAccepted` |
| Path edits | `PathEdited`, `PathProven` |
| Pauses | `Paused`, `Resumed` |
| Availability | `Unavailable`, `Available` |
| Deletions | `Deleted`, `Restored` |
| Returns | `Returned` |
| Purges | `PurgedNow`, `WindowEnded` |

## Assumptions to confirm at review

- No index is added: the kinds are tested on the rows read in the order of `external_history_01` or `_02`. An entry is
  one per change, not per file, and the history is pruned by `external_folder.history_days`.
- The dialog's title stays "External folder history"; the toggle names the folder.
- Every chip on sends every kind, and no date range sends no day: the statement has no clause for either
  (`narrowsKinds`). A read that names no kind is a 400, so "never none" holds at the server too.
- "N entries" counts the entries shown, never all that match: a count of all would read every one.
- The History dialog's controls give the focus back to the ⋯ trigger of the folder it was opened from
  (`folderMenuCtrl-<folderId>`), and the External folder dialog's History button opens it in that dialog's place with
  the same return.

## Tasks

### Shared date range

1. **`DateRange` parses its two days and bounds them in a zone.** `SearchRequestParser.rangeOf` moves to
   `DateRange.parse(fromName, from, toName, to)`, and `SearchQueries.importedFilter`'s `startOf` and the year-9999 guard
   become `DateRange.boundsIn(zone)`: the instant the first day begins, and the one the day after the last begins, if
   stored in four digits. Search keeps its 400s and its statement, now through them; the history uses the same
   (Do: "Extract logic that appears more than once").

### The history's read

2. **A filter of the history.** `ExternalHistoryFilter(externalFolderId: Option[String], kinds: Set[ExternalHistoryKind],
   days: Option[DateRange])` in `models/ExternalHistory.scala`, with every kind meaning no clause of kinds; an empty set
   is refused where it is built. Its Scaladoc says what each field narrows to.
3. **A page has a cursor.** `ExternalHistoryPage(entries, next: Option[ExternalHistoryPage.Before])`, `Before(createdAt,
   entryId)` in the place of `hasEarlier`, as `ExternalHistoryFiles.After` is for files. `shows` stays.
4. **The DAO reads by the filter, from a cursor, or through an entry.** `ExternalHistoryDao.newest` becomes
   `page(filter, before, limit)`: the scope's index as now, the kinds as `kind IN (…)`, the days as `created_at >=` and
   `<` the bounds of task 1, and `(created_at, id) < (?, ?)` from the cursor, newest first, `LIMIT`. A second read,
   `through(filter, entryId)`, answers every entry that the filter keeps from the newest down to that one, none older:
   one statement whose lower bound is the entry's own `(created_at, id)`, read by its key in the Library, and a
   `NotFoundException` where the Library has no such entry. Both are one statement on both engines; `newestStatement`
   becomes their statement for the index test.
5. **The service reads a page or through an entry.** `ExternalHistory.entries` takes the filter and a cursor, reads one
   more than `Const.ExternalHistory.ENTRIES_PAGE` (500) for `next`, and counts and deletions as now.
   `ExternalHistory.through(filter, entryId)` reads with `through`, and `next` from one more read after it.
   `ExternalFolderService.history(filter, before)` and `historyThrough(filter, entryId)` take the place of both
   `history` methods. `ENTRIES_STEP` and `MAX_ENTRIES` go from `Const.ExternalHistory`.

### The routes

6. **The history's read takes the filter and the cursor.** `showHistory` takes `externalFolderId` (empty for "All"),
   `kind` repeated, `from`, `to`, `beforeAt` and `beforeId`, the last two given together or not at all, and answers a
   page. A 400 for an unknown kind, none at all, a bad day, a reversed range, or half a cursor. `entries` goes.
7. **The History dialog is opened from an External folder.** `showHistoryDialog` takes the `externalFolderId` of the
   folder whose ⋯ or dialog opened it: a 404 for one the Library does not have, as every route of the history answers
   (`getIncludingDeleted`). It opens on the folder's side, every kind, no range.
8. **Purge now and Restore carry the dialog's state and come back through the entry.** Their confirmations and their
   `PUT`s carry the scope, the kinds and the days in the place of `entries` and `ofLibrary`, and their answers are the
   History dialog read through the entry acted on (D4). `historyThrough`'s doubling, `entriesWithin`, `entriesIn`,
   `ofLibrary`, `Api.Field.ExternalFolder.ENTRIES` and `OF_LIBRARY` go; `Api.Field.ExternalFolder` gains the filter's
   and the cursor's names. A Purge now of an External folder deleted meanwhile has no External folder dialog to come
   back to any more, so it always comes back to the History dialog.
9. **The External folder dialog has no history.** `overview` and `confirmation` render it without one;
   `external_folder_dialog` loses `history`, `entries` and `opened`, and its band gains History (D9).
10. **The delete dialog knows the Library's last External folder.** `showDeleteDialog` passes whether no other live
    External folder is in the Library, and the dialog says where to restore it from then (D11).
11. **Route table.** `dialogs/history` is probed with an External folder of the fixture, as `history` is; `history`'s
    probe takes the new parameters.

### The dialog

12. **`external_history_dialog` is the one History dialog.** Its fixed top: the scope toggle, the Changes chips, the
    date range field; its middle: `htmx/external_history` and "Show more"; no band. It takes the filter, the folder's
    name and ID, and what it opens with (`notice`, `restored`, `opened`), and returns the focus to the folder's ⋯
    trigger. Its comment says the layout, what applies on change and where the focus goes.
13. **`external_history` is the list alone.** It shows the folder line in "All" alone, offers Restore and Purge now of a
    deleted External folder wherever its deletion stands (no `isOfLibrary`), says "No entries match" where the filter
    leaves none, and writes "Show more" with the next cursor and the filter. "Earlier entries are not shown" goes.
14. **The groups.** An `ExternalHistoryGroup` enum on the server (label and kinds, D6) that the template renders the
    chips from, so the client holds no copy of the kinds. Every kind is in exactly one group, which the enum's
    Scaladoc says, and its companion checks as it loads (`require`), so a new kind with no group fails every test run.
15. **The `externalHistory` component reads by the filter.** The toggle, each chip and the date range re-read the first
    page on change and replace the list (D8); a read still out is aborted (`AbortController`) for the newest; the last
    chip on is disabled; "Show more" asks for the next cursor and appends what comes, with no more filtering of what is
    already shown. `confirm` sends the scope, the kinds and the days. `init` reads the open entry's files as now.
16. **Layout like Move to folder.** `external_history.css` and `external_folder_dialog.css`: the dialog hangs from the
    top and is no taller than the window (the rule `#modalContainer:has(#moveToFolder, .external-folder)` already
    covers it); the top is fixed and the entries scroll in the middle (`minmax(0, 1fr)`), as `#moveToFolder .tree`
    does. The chips take the Recent destinations' look, the toggle the app's segmented control if one exists, else a
    pair of `action-button small`s with `aria-pressed`.

### The explorer

17. **History leaves the folder actions' host.** `_ensureAddControl` builds "Add folder" and "Add External folder"
    alone, and its comment says so.
18. **History in the External folder's ⋯ menu.** `_externalFolderActions` gains History after "External folder…",
    opening `dialogs/history` with the folder's `externalFolderId` in the general modal.

### Words and guides

19. **Messages.** `EXTERNAL_PATH_RESTORABLE` and the delete dialog's lines keep naming the External folder history;
    the delete dialog of the last External folder adds: "It is the Library's last External folder: to restore it or
    purge it now, open the History of another External folder, which you can add at any path." `MESSAGES.md`: the
    sections of Purge now, of a deleted External folder's Purge now and of Restore say they are opened "from History,
    in an External folder's ⋯ menu", the External folder history's section gains the toggle, the Changes, the dates
    and "No entries match", and the delete dialog's table gains the last folder's line.
20. **`docs/ui/explorer.md`.** **The External folder history** says the one dialog, where it is opened from, the
    filters and the cursor, and that the dialog comes back through the entry with its filters; the lines on
    `#externalHistoryBtn`, `MAX_ENTRIES`, "one entry longer" and "in the Library's history alone" go.
21. **`docs/external-recovery.md`.** "The reads" say 500 at a time by a cursor, filtered by scope, kinds and the
    server's days, on the same indexes; the gap of D2 is said once there, where Restore is.
22. **Comments.** `Urls.ExternalFolder.history*`, `Const.UI.EXTERNAL_HISTORY_DIALOG_TITLE`, `Const.ExternalHistory`,
    the controller's route Scaladocs, `external_history_dialog`, `external_history`, `external_folder_dialog`,
    `purge_now_dialog`, `restore_external_folder_dialog`, `includes/external_history_confirm` and
    `external-history.js` say what they hold now; none speaks of the button or of `ofLibrary`.

### Verification

23. **Tests**, as listed below; `make test-js` for task 17 and 18; `make compile` and `make lint`.
24. **Browser pass** (light and dark): ⋯ → History on a folder; the toggle; each chip, and the last one on; a date
    range and its clearing; "Show more" past 500 entries; Purge now from deep in the list coming back through the
    entry with the filters; Restore of a deleted External folder in "All"; the External folder dialog's History; the
    focus on close; a short window.

## Tests

| # | File | New or changed | What it proves |
|---|---|---|---|
| 1 | `ExternalFolderHistoryReadTests` | New | Filters and cursor pages, a table of folder or "All" × kinds × days: newest first, cut at the limit, the next page from strictly after the cursor with nothing missed or repeated, and a range that includes both of its days in the server's time zone. Edge cases: entries at the last day's 23:59:59.999999 and at the next day's 00:00. |
| 2 | `ExternalFolderHistoryReadTests` | New | Reading through an entry answers every entry the filter keeps from the newest down to that one, and none older. Edge case: an entry the Library does not have is a `NotFoundException`. |
| 3 | `ExternalFolderHistoryReadTests` | Changed ("The history's reads use their indexes…") | The filtered statement and the one from a cursor still read in the order of their index and stop at their limit. |
| 4 | `ExternalFolderControllerTests` | New | History opened from an External folder is on its side and offers "All"; its read takes kinds, days and a cursor. A 400, as a table, for an unknown kind, no kind, a reversed range, a bad day and half a cursor. |
| 5 | `ExternalFolderControllerTests` | Changed (the Purge now and Restore tests) | Purge now and Restore come back with the same filters, through the entry acted on, open and focused. |
| 6 | `ExternalFolderControllerTests` | Changed (the External folder dialog's history test, and History beside Add External folder) | The External folder dialog has no history and a History button in its band; History in "All" lists every External folder's entries, with Restore and Purge now of a deleted one. |
| — | `RouteTableTests` | Changed row | `dialogs/history` needs an `externalFolderId` and is probed for another Library's folder. |
| 7 | `ExternalFolderDialogTests` | New | The delete dialog of the Library's last External folder says where to restore it from, and that of any other does not (a table). |
| 8 | `scripts/test-js/folder-menu.test.mjs` | Changed ("Add External folder and the External folder history stand beside Add folder…") | "Add External folder" alone stands beside "Add folder"; an External folder's ⋯ lists History after "External folder…", which opens the history dialog with its `externalFolderId`. |

The filters' controls (the chips, the toggle, the date field, the dropped read) are frontend, checked in the browser
pass (task 24).
