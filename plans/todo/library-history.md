# Library history: who changed what, and when

## In plain words

A Library gets a diary. Each time someone moves, trashes, renames or edits something, the app writes one line: **who** did **what**, to **how many** photos, and **when**. "Jonas moved 412 assets to Trash, 14:12."

There are two ways to read it:

| Page | Who can open it | What it shows |
|---|---|---|
| Library History | Admins | Everyone's changes |
| User History | Everyone but Guests | Only your own changes |

**How a line gets there.** The change and its line are saved together, so there is never a line for something that failed, or a change without its line.

```
 you trash 412 photos ──► photos go to the Trash ─┐
                                                  ├─► saved together
                          one line in the diary ──┘
```

Changes to External folders already have a diary of their own. The page reads both and shows them as one list.

**Taking something back.** For one hour, a line can have an Undo button:

| | Undo button? |
|---|---|
| Your own change, less than an hour old | Yes |
| Someone else's change, and you are an Admin | Yes, in the same hour |
| Purged photos | No, the files are gone |
| A kind of change the app can't undo today, such as merging two People | No |
| After an hour, or once the server has restarted | No |

An Undo doesn't erase the line. It adds a new one, and the two point to each other.

**What the diary doesn't keep.** It lists up to 20 file names for each change, not all of them, and forgets lines after 90 days unless an Admin chooses another number.

## Goals

- An Admin can see who changed what in a Library, and when, on **Settings → Library: History**.
- Everyone but a Guest can see their own changes in the open Library, on **Settings → User: History**.
- Filter by person (with deleted accounts, scans and the daily job), by kind of change in groups, by date and time, and by name. Each active filter is a chip above the list that can be removed.
- Each change is one sentence under a day heading, with the person and the time below it. It opens in place to show former and new values and the affected files. "Show more" loads older entries.
- Undo is offered on an entry for one hour. An Undo gets its own entry, and the two link to each other.

Sources: `REPORT.md`, and `plans/todo/audit-log-playground.html` for the look and the behavior. Where the playground differs from **Decisions**, the decisions win.

## Decisions

| Topic | Decision |
|---|---|
| Names | "Library History" and "User History". The record is the **Library history** (`CONTEXT.md`) |
| User History | The reader's own entries in the open Library. The Library menu switches the Library |
| Undo: how long | One hour, in memory, lost on a restart, as today. Not the playground's 7 days |
| Undo: what | Only what has an Undo today, and Curate. Other entries have no button |
| Undo: who | The person who made the change, or any Admin |
| Undo: how many | The newest three changes of an account in a Library, always. Older ones too, while all kept changes cover at most 100,000 assets. Former field texts have a shared limit |
| What is recorded | All seven groups of the report, Imports, and a Library's rename |
| External folders | Merged into the list from `external_history` as it is read, not stored twice. Such an entry links to the History dialog and has no Undo |
| Imports | One entry when an Import closes, with a copy of the person's name |
| Files | Up to 20 file names in the entry, and the full number of assets. No table of files |
| Search field | Names of folders, albums, Locations, Categories, People, Custom fields, Watch folders and External folders. Not file names, as only 20 are kept |
| Repeated small changes | One entry for each action |
| How long entries are kept | A new Server setting, 90 days by default, 0 for forever |
| Opening the pages | The pages appear in the menu with the last group, once everything is recorded |

**What follows from these:**

- An entry is written in the transaction of its change. If the change fails, there is no entry.
- An action made of several steps writes one entry. A folder's delete is one entry that states how many assets it trashed.
- An action that changed nothing writes none. Nor does an Undo that put nothing back.
- The history is empty after the upgrade, except for the External folder entries that are already stored.
- Days and times are in the reader's time zone, and the filters are in the page's address.

## Out of scope

- Looking, searching and exporting; the server's own work; personal preferences; Defaults and Backups.
- Accounts, Permissions and logins. They stay in `audit_event`, which no page shows.
- An Undo that lasts longer or survives a restart, and new kinds of Undo.
- Folding runs of similar entries into one line.

## Changes

### Group 1: Store the history

Nothing is visible yet. Later groups only call what this one adds.

1. **Add schema version 7** with the `make-migration` skill: the table `library_history`, and the row of the new Setting. The rows can't be changed, by a trigger like that of `external_history`.

   | Column | Holds |
   |---|---|
   | `action` | A fixed code, such as `asset_moved` |
   | `actor_id`, `actor` | The account's ID, and an `AccountSnapshot`. No foreign key, so that an entry outlives the account. Both are empty for a scan |
   | `assets` | The number of assets |
   | `names` | The names that the search field finds, folded by `NameKey` |
   | `detail` | JSON: the names in the sentence, former and new values, up to 20 file names |
   | `undoes_id` | On an Undo's entry, the entry it took back. A foreign key over `(repository_id, undoes_id)`, `ON DELETE CASCADE` |

   Indexes: `(repository_id, created_at, id)`, `(repository_id, actor_id, created_at, id)`, `(repository_id, action, created_at, id)`, and one on `undoes_id`. *Why:* without the second and third, a search for a rare person or a rare action took over 100 ms on a million entries, and 0.05 ms with them.

2. **Add the models**: `HistoryAction` (the stored code), `HistoryKind` (a choice in the filter) and `HistoryGroup` (its heading), as in the playground, with **Imports** added. The External folders group takes its kinds from `ExternalHistoryGroup`. A `require` checks that every action is in one kind, as `ExternalHistoryGroup` does. *Why:* the page writes the sentence from a code, so its wording can change later.

3. **Add `LibraryHistoryDao` and `LibraryHistoryService`.** `recording(describe)(change)` runs a change in a transaction and then writes the entry that `describe` makes of its result, or none. A `recording` inside another one writes nothing. *Why:* `deleteFolderById` calls `recycleAssets`, and moving to a new folder adds the folder. Each is one action to the person.
   - Record only in the methods that a person's request calls. Import threads carry the importer's account, so "an account is bound" does not mean that a person did it.
   - Former values are grouped with a number of assets ("from Inbox: 40 assets"), at most 20 of them.
   - The entry's ID is left in `RequestContext` after the commit, for its Undo (task 9).

4. **Add the Setting "Library history"** beside the other two, and prune by it in `Altitude.runDailyTasks` and at startup, as `ExternalHistory.prune` does.

### Group 2: Record what can be undone today

5. **Record the 15 changes of `LibraryChange`** in `LibraryService`, `TriageService`, `CustomFieldValueService`, `AlbumService`, `LocationService`, `FolderService` and `StackService`, on picked assets and on whole searches. A change that `isNothing` writes no entry. *Why:* they already say what they did. What is missing is names, which are read in the same transaction, those of folders before the change.

6. **Record Curate** in `CurationService.resolve` and `recycle`: how many frames were kept and how many trashed.

### Group 3: Undo from the history

7. **Let an Admin undo another account's change.** `UndoService` finds a change for its own account or for an Admin, in the same Library. What a refusal says does not change. *Why:* today only the account that made the change can.

8. **Limit what is kept by size.** Keep the newest three, then older ones while all kept changes together hold at most `Const.Undo.MAX_ASSETS` (100,000) assets and `MAX_FORMER_CHARACTERS` of former texts. *Why:* with a limit of three, an Undo in a list disappears for no reason the reader can see.

9. **Remember each change under its entry's ID**, which `BaseController.withUndo` takes from `RequestContext`. *Why:* the message and the page then use the same Undo, and the server can say which entries on a page still have one.

10. **Write an entry for each Undo**, with `undoes_id`, in one transaction with the Undo itself. `UndoService.undo` gets that transaction, as each way back has only its own today.

11. **Give Curate the normal Undo as well.** Add a case to `LibraryChange` that holds the `Restoration`, and split `CurationService.reopen` so that both ways share its work. The sealed Undo also holds the entry's ID, optional so that one sealed before the upgrade still opens. When either is used, the other is forgotten. *Why:* Curation's own Undo is held by the browser, so the server can't offer it.

### Group 4: Record the rest of assets, details, folders and albums

12. **Assets:** Restore from Trash (`LibraryService`); purge of picked assets, of a search and of the whole Trash (`PurgeService`), written as the assets are marked and before their rows go; Stack, Unstack and Make primary (`StackService`).
13. **Details:** a value set, removed or cleared in Asset detail (`CustomFieldValueService.addToOne`, `removeFromOne`, `clearOne`); an Edit saved or reverted (`AssetEditService`).
14. **Folders, albums, Locations and Categories:** add, rename, and move a Location to a Category. Leave out folders that a scan or an Import adds (`ensurePath`, `addExternal`).

### Group 5: Record people

15. **Record `PersonService`'s changes by a person:** move a Face, remove its match, name, merge, hide or show, choose a cover, mark as a bad match, keep two people apart, and take that back. Copy both names of a merge before it runs. *Why:* the merged Person's row is gone afterwards. `addFace` and the recognition's own changes are the server's work and stay out.

### Group 6: Record the Library's setup and Imports

16. **Custom fields, Presets and Watch folders:** add, edit and delete a Custom field; add, edit, pause, resume and remove a Watch folder. A pause that the server makes because an owner lost their account is not recorded.
17. **Features and Overrides:** one entry for each save, with every Setting it changed, in `SettingsService.saveOverrides`. The sort that turning Triage off causes gets no entry of its own.
18. **A Library's rename and Take over files.** Write the rename's entry before the `repository` row. *Why:* that row must be the last lock of the transaction (**Lock order**, `docs/concurrency.md`).
19. **Imports:** one entry when an Import closes, if it imported anything. An Import closes in three places of `ImportDao`: its last file settles, it is marked complete with none pending, or a restart ends it. The person comes from the Import's account, not from `RequestContext`. A scan's Import names no person.

### Group 7: The pages

20. **Read both histories as one list.** Read one page from each with the same filter and position, merge by time and ID, and keep one page. `external_history` gets a filter by person and by name. Its DAO takes instants, and the dialog's days are turned into instants before the call. An entry without a person is "The daily job" where a Recovery window ended, else "A scan".
21. **Add the routes and pages.** Library History is for Admins, User History for every member. Each has its own route for the entries, and User History's sets the person itself and ignores any in the request. *Why:* the gate then decides, not a parameter. Both go into `NavEntry.SETTINGS_PAGES`, the Settings menu and the Library menu's links.
22. **Build the filters**: Who, Change, When and the name field, with chips and "Clear all", as in the playground. The people come from both histories, so deleted accounts are listed. User History has no Who. The script turns "Today" and the other quick ranges into start and end times in the reader's zone. A new hint for the name field replaces the playground's, as file names can't be searched.
23. **Build the list**: sentences, day headings made by the script in the reader's zone, entries that open in place, "Show more", and "Show everything within 30 minutes" on Library History. The top line says how long entries are kept, and names both numbers where the two Settings differ. A purge says that it can't be undone, because the files were deleted.
24. **Offer Undo** on an entry while the server still has it and the reader holds what it needs (`LibraryChange.anyOf` and `feature`). Reuse `createUndoAction`, then read the list and the nav again. An undone entry has the tag "Undone" and "Show the Undo". The Undo's entry has "Show the change it undid". Both load the list down to that entry, as `historyThrough` does.
25. **Link to what is stored elsewhere.** An External folder entry opens the History dialog in "All" at that entry. On this page the dialog must give the focus back to the entry, not to a folder's menu, which isn't there. An Import's entry links to the Import page for those who may see it.
26. **Update the guides:** the Undo section of `docs/library-operations.md` (who, how many, Curate), and how a new action is recorded there; the two pages in `docs/ui/pages.md`; the nav's width breakpoints in `core.css`; and the words in `docs/ui/user-facing-messages.md`. Run `fix-english` on the sentences.

## Tests

Write each before its code. Integration tests run on SQLite and PostgreSQL.

**`LibraryHistoryTests`** (integration, new; grows with groups 1, 2, 4, 5 and 6)

1. Each kind of action writes one entry with the right person, names, number of assets, and former and new values. One table covers every `HistoryAction`, so a forgotten one fails.
2. An action that fails, changes nothing or is a step of another one writes no entry of its own.
3. An Import's entry keeps the person's name after the account is deleted. A scan's names no person. An Import that added nothing has no entry.
4. A change of more than 20 assets keeps 20 file names and the full number.

**`LibraryHistoryReadTests`** (integration, new; group 7, but test 7 is group 1)

5. Filters by person, kind, time and name work alone and together, include deleted accounts and scans, and never show another Library.
6. Paging goes through both histories in order, with no entry missing or repeated, even for entries of the same moment.
7. The daily job deletes only entries older than the Setting, and none at 0.

**`UndoServiceTests`** (existing; group 3)

8. An Admin can undo another account's change, another User can't. This changes "An Undo works once, for its account and Library alone, and only while it is one of the last three".
9. A fourth small change leaves the first undoable. A very large one pushes out older ones, but never the newest three.
10. An Undo writes an entry linked to the change, also when it is used in Curation.

**`LibraryHistoryControllerTests`** (controller, new; group 7)

11. Only an Admin opens Library History. User History shows only the reader's own entries, even if the request names someone else. A Guest gets neither.
12. Undo is offered only while the server still has it, and only to someone who may use it. A malformed filter is a 400.

**`library-history.test.mjs`** (JS, new; group 7)

13. Day headings follow the reader's time zone and don't repeat after "Show more".
14. A quick range becomes the right start and end, and removing a chip removes only its filter.

**Rows in existing tables of tests:** `RouteTableTests`, `RepositoryIsolationTests`, `RowColumnTests`, `SettingsServiceTests` and `TestSettings.seeds`, and the migration tests that the `make-migration` skill names.

**In the browser:** both pages in both themes and at phone width, by keyboard and with a screen reader's names; an Undo by an Admin of another person's change; the External folder dialog opened from an entry and closed again.

## To check while building

- **The cost of the new writes.** The report's search times are from SQLite with made-up data. PostgreSQL was not measured. Compare a move of 100,000 assets before and after group 2, on both engines.
- **A second account's Undo and `AssetRules`.** An Admin holds every Permission, so no rule should refuse. Test 8 shows it for one change of each kind.
