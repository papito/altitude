# Library history: what to record, and how to search it

Card: [Audit, recent changes, delayed undo](https://trello.com/c/7gK5PHfE/1157-audit-recent-changes-delayed-undo)

## Question

What user actions can be part of an audit log, per Library? What common properties do all actions share, so that they can be easily scanned and searched? At a minimum, an Admin should be able to search by user, action type and date/time range.

## Answer

**Every change that a person makes to a Library can be recorded.** There are about 55 actions, in seven groups. Today the app stores who did it for only a few of them.

**All actions share eight properties:** when, who, how it was started, what was done, to what, how many assets, what changed, and whether it can be undone. The first six fit in columns and make one readable line. The rest is detail that opens on demand.

**Search by user, action type and date/time is cheap.** With one index for each, every such search took under 0.2 ms on a million entries in SQLite.

**Call it "Library history".** "Audit log" already means the accounts' log, and the glossary rules out "Activity log". "Library history" matches "External folder history" and "Import history".

**Build it as the External folder history is built.** That feature already has an append-only table, a copy of the account's name in each entry, groups of changes, a date filter, paging and a Setting for how long entries are kept.

## Findings

### 1. The actions

"Undo" is what the app offers today, from `LibraryChange.scala`, `CurationService.reopen` and the routes that call `withUndo`.

| Group | Actions | Undo today |
|---|---|---|
| **Assets** | Move to folder; Move to Trash; Sort out of Triage | Yes |
| | Curate (keep some frames, trash the others) | Yes, its own |
| | Restore from Trash | No |
| | Purge picked assets, a search, or the whole Trash | Never: the files are deleted |
| | Remove one asset from a Stack | Yes |
| | Stack together; Unstack all; choose another primary | No |
| **Details** | Shift created date; Edit fields (batch) | Yes |
| | Set, remove or clear one asset's field value in asset detail | No |
| | Save or revert an Edit | No, but the Edit can be reverted |
| **Albums and Locations** | Add to or remove from an album; set or remove a Location | Yes |
| | Delete an album, a Location or a Category | Yes |
| | Add or rename an album, a Location or a Category; move a Location to a Category | No |
| **Folders** | Move; delete | Yes |
| | Add; rename | No, except a folder that a move added |
| **People** | Move a Face to another Person; remove a Face's match; name; merge; hide or show; choose a cover; mark as a bad match; keep two people apart | No |
| **Library setup** | Add, edit or delete a Custom field | No |
| | Change a Feature or an Override | No |
| | Add, edit, pause, resume or remove a Watch folder | No |
| | Take over the files of a Library | No |
| **Undo** | Undo any of the above | – |

An Undo is an action too. It needs its own entry, which names the entry it took back. No entry is then ever changed.

**Recorded elsewhere already.** Show these by a link or merge them into the page. Don't store them twice.

| What | Where | Who can see it |
|---|---|---|
| Imports, with importer and file results | `import`, `import_file` | Anyone with Import |
| Changes to External folders, by an Admin, a scan or the daily purge | `external_history` | Admins, in a dialog |
| Logins, passwords, accounts, grants, Library renames and deletes | `audit_event` | **Nobody: nothing in the app reads this table** |

Grants and a Library's rename belong to one Library but sit in `audit_event`, with the Library's ID inside a JSON text. A Library history could show them, but only after that ID gets a column.

**Leave out:**

- Reading: opening an asset, searching, exporting. An Export changes nothing, and separate files arrive as one request each.
- The server's own work: renders, face scans, Sequences, previews.
- Personal choices: shortcuts, theme, view settings.
- Server-wide actions: Defaults and Backups. They belong to no Library.

### 2. The properties that all actions share

| Property | Stored as | Used to |
|---|---|---|
| **When** | UTC time and ID, so that two entries of one moment keep their order | Sort, page, filter by date and time |
| **Who** | Account ID in a column, plus a copy of the name and username | Filter by person |
| **How it started** | `person`, `scan`, `daily job` or `startup` | Tell people from the server |
| **Action** | One fixed code, such as `asset_moved`; each code is in one group | Filter by action or by group |
| **What it acted on** | Kind, ID and a copy of the name: folder *Iceland 2025*, album *Family* | Read the line; search by name |
| **How many assets** | A number | Spot large changes |
| **What changed** | Former and new values, as JSON | The opened entry |
| **Undo** | The ID of the entry it took back, on the Undo's own entry | Show "Undone by …" |

**Rules that make entries easy to scan:**

1. **One entry for one action**, not one for each asset. Trashing 412 photos is one line that says 412. A folder's delete is one line, though it also trashes the assets.
2. **Every line has the same order:** time, person, action, target, number of assets.
3. **Names are copied into the entry.** Folders, people and accounts are renamed and deleted, and a purged asset leaves no row. `AccountSnapshot` does this for accounts already.
4. **Codes are stored, not sentences.** The page writes the sentence, so wording can change later. `ExternalHistoryKind` works this way.
5. **An action that changed nothing gets no entry.** `LibraryChange.isNothing` already says so for the changes with an Undo.

**What the present log gets wrong for searching:** `audit_event` keeps the actor as JSON text, with no column for the account's ID. A filter by user would have to read every row. Give the new table an `actor_id` column.

### 3. Searching

I filled a SQLite table with 1,000,000 made-up entries in three Libraries, 90% of them in one. Then I asked for the newest 51 that match, the median of five runs.

| Search | Index on time only | With indexes on user and action |
|---|---|---|
| Newest entries | 0.05 ms | 0.04 ms |
| A busy user | 0.06 ms | 0.05 ms |
| A user with about 100 entries | 157 ms | 0.05 ms |
| A rare action | 108 ms | 0.05 ms |
| One hour, a year back | 0.04 ms | 0.03 ms |
| User, three actions and one month | 1.0 ms | 0.15 ms |
| A rare user and a rare action | 280 ms | 0.04 ms |
| Text in a name, with no match | 305 ms | 296 ms |

The indexes are `(repository_id, created_at, id)`, `(repository_id, actor_id, created_at, id)` and `(repository_id, action, created_at, id)`. They took the file from 507 MB to 893 MB.

- **The three searches the card asks for need all three indexes**, or rare users and rare actions are slow.
- **Text search has no index**, so a word that matches nothing reads the whole Library's history. It stays usable at this size. A date range bounds it.
- **The date filter needs times.** `DateRange`, which the External folder history uses, holds whole days only. It does already convert days from the reader's time zone.
- **The list of people must come from the history**, not from the accounts, so that deleted accounts can be found.
- **Show no total.** Load a page and offer "Show more", as the External folder history does.

### 4. Recent changes

"Recent changes" is the same table with fixed filters: my own entries, newest first. The user index above serves it.

It could be offered to every member, as it shows them only what they did. A list of everyone's changes should stay with Admins. It names assets, folders and people that another account may not be allowed to see.

### 5. Delayed Undo

Today an Undo lasts one hour, for an account's last three changes in a Library, and is lost when the server restarts (`Const.Undo`, `UndoService`).

**What already helps.** An Undo puts back only what is still as the change left it, and counts the rest as left alone. So it is safe to run late and in any order.

**What stands in the way:**

- **Storage.** Changes are kept in memory on purpose, because a table would get a row for every asset of a large move (**Undo**, `docs/library-operations.md`). A late Undo needs each asset's former state, so this decision has to be made again.
- **Things that are gone.** A daily sweep deletes folders that nothing needs any more, and a purge deletes files. An entry needs an end date for its Undo, or the sweep must spare those folders.
- **Who may undo.** The glossary offers an Undo only to the account that made the change. An Admin who undoes another's change is a new rule.
- **Actions with no Undo yet:** everything marked "No" in section 1.

**A sensible order:** record the history first, with former values for each group ("from *Inbox*: 40 assets"). Add the per-asset state later, only for actions that get a late Undo, and delete it sooner than the entries.

### 6. What building it involves

- **Record in the change's own transaction**, after everything the change locks, as `external_history` does. Otherwise a rolled-back change could leave an entry.
- **`LibraryChange` is the best starting point**: 15 changes already describe themselves. The others need the same.
- **Bind the account for work on other threads.** `RequestContext` does not follow (**Thread handoffs**, `docs/concurrency.md`).
- **Settings changes need the most work.** `SettingsService` writes them only to the server's log file, where each line carries the account's ID.
- **Keep entries for a set time.** The Import history and the External folder history both default to 90 days, and 0 keeps them forever.
- **A new table needs a new schema version**, for both engines.

### How this compares with the earlier report

The report for [Detailed audit log](https://trello.com/c/cu8dvFBQ/1065-detailed-audit-log) is gone with its worktree. Only its summary in the Inbox is left. I used that as a list of leads and checked against the code what I repeat here. Its measurements of write speed (8–23% more for large operations) and size (about 280 bytes for each asset and entry) are **not** checked again. They apply to a history that stores every asset, which section 5 suggests adding later.

## Confidence

**High** for the list of actions, for what has an Undo, and for what is recorded today. I read the route table, the services and the schema.

**High** for the search times on SQLite, with these limits: the data was made up, everything was in memory after the first run, and Python ran the queries, not the app.

**Open:**

- PostgreSQL was not measured.
- How many entries a real Library makes is unknown. At 1,000 a day, a million takes almost three years.
- Whether Exports should be recorded is a choice, not a finding. I left them out because they change nothing. An Admin who wants to know who took copies would want them in.
