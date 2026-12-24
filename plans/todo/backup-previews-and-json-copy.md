# Backups without Previews, and with a JSON copy

## In plain words

A Backup is a box with two things in it: the photo files, and the database, which is the notebook that says what each photo is.
This plan changes three things about the box.

1. **Less junk goes in.** For each face it finds, Altitude saves four pictures and only ever looks at one. It will save just
   that one.
2. **The small pictures can stay out.** A Preview is a tiny copy of a photo, so it can be drawn again from the photo. An
   Admin can tick a box to leave Previews out. If the photo itself is not in the box, its Preview still goes in, because
   nothing could draw it again.
3. **The notebook can have a second copy in plain text.** SQLite and PostgreSQL each keep their notebook in a form that the
   other cannot read. The JSON copy is in a form that both can read, so a server can move from one to the other. Scripts can
   read it too.

What happens when a Backup is restored:

```
 Is the Backup from the same kind of database?
   |
   +-- yes ------------------------> use the database's own copy
   |
   +-- no --> is there a JSON copy? -- yes --> use the JSON copy
                                    \- no ---> stop, and say what is needed

 Then the server starts, and people can sign in at once.
   |
   +-- is a photo missing its Preview? --> draw it again in the background
```

| An Admin ticks | The Backup | The restore |
|---|---|---|
| Nothing | Holds all that the app uses, as it does today | Is as it is today |
| Leave out Previews | Has far fewer small files | Photos show an hourglass until their Previews are made again |
| Include a JSON copy | Is slightly bigger | Also works on the other database |

## Goals

1. Let an Admin leave out of a Backup the data that can be made again, Previews in particular. The Server restore knows what
   was left out, and the server makes it again.
2. Let an Admin include the whole database in a Backup as JSON. A Server restore can fill the database from it, just as it
   does from the Database copy.

The words used here (Backup, Database copy, JSON copy, Preview, Server restore) are in [CONTEXT.md](../../CONTEXT.md), which
already has the new ones.

## What was decided

| Question | Decision | Why |
|---|---|---|
| What can be left out | Only Previews | Face images were the other choice, but with only the display crop stored (next row) that would save next to nothing |
| Face images | Store only the display crop | The app never reads the other three. In four dev Data directories they were 206.5 MB of 2,186 MB, and the display crops 0.5 MB |
| Which Previews | Only those whose original is intact in the same Backup | The restored server is sure to have only those originals. An External asset's may be away, and a lost one is gone |
| When they are made again | In the background, after the first start | The server is usable at once. 214 photos took 5 s on 4 threads of a Mac, so 100,000 would take about 40 minutes |
| What the JSON copy is for | Moving to the other database engine, and reading by people and scripts | A restore into the same engine always uses the Database copy |
| Which schema a JSON copy is loaded into | The one it carries, from the build that made it | Nothing is guessed. The first start migrates an older one, as it does today |
| Defaults | Both options are off | A Backup stays complete unless an Admin says otherwise |

Not part of this: choosing any other kind of file to leave out, restoring a JSON copy that was edited (the checksum refuses
it), and loading one into the tables of a newer build.

**The schema changes in place**, so every dev database has to be recreated (`make clear-db`).

## Design and copy

Chosen in [the playground](backup-previews-and-json-copy-playground.html), which draws it with the app's own CSS.
`{other engine}` is SQLite where PostgreSQL is in use, and PostgreSQL where SQLite is.

**The Backup page's form** has a row "Contents" between Format and Backups to keep. Its two checkboxes are cards in the style
of the Format choices, with the help inside the card. Both start unchecked.

| Card | Help |
|---|---|
| Leave out Previews | Backups contain far fewer files but take up nearly as much space. After a restore, Altitude makes the Previews again in the background. Previews of External assets are always included. |
| Include a JSON copy of the database | Lets you restore a Backup into a server that uses {other engine}, and lets scripts read your data. The copy contains account password hashes and the link-signing key. |

**The list of Backups:**

| Where | Text |
|---|---|
| A neutral chip after the size, and after "missing originals" | "Without Previews" |
| Another | "JSON copy" |
| Under the restore commands of a Backup with a JSON copy | "You can also restore this Backup into a server that uses {other engine}." |

**After a restore:**

| Where | Text |
|---|---|
| The Background task, in the footer and its panel | "Restoring Previews for {library}" |
| A photo in the results whose Preview is still to be made | An hourglass over the gray tile of an image that did not load. To screen readers: "The Preview is not ready yet" |

A Preview that has been made shows once the page is loaded again, as with any image that did not load.

## Changes

### Group 1: One image per Face

1. **Store only the display crop.** Remove the `Detected`, `Aligned` and `AlignedGreyscale` images: `FaceImage`,
   `FaceImages`, their getters in `FileStoreService` and `getHistEqualizedGrayScImage` in `FaceDetectionService`. The full
   crop is still encoded for the Face's checksum, and the aligned one is still what ArcFace reads. The display crop keeps its
   file name. *Why: they are 9.4% of the size of the files on the disk and in every Backup, and nothing reads them. A future
   face model would start from the originals.*
2. **Update the tests and guides that name them**: `docs/faces.md` ("The four PNGs of a Face"), the fixtures in
   `TestContext` and `ExternalDirectories`, and the suites under **Tests** that read a removed image.

### Group 2: Leave out Previews

3. **Add the option.** A column `backup.leaves_out_previews` in both `all.sql` files, carried through `BackupRow`,
   `BackupState`, `BackupSpec`, `FieldConst.Backup`, `BackupDao.save`, `BackupForm` and `BackupController`. A run keeps the
   value it started with, as it does the format. In `backup_form`, add the row "Contents" with the card for it, which reuses
   the `.formats` styles. Of groups 2 and 3, the one that is merged first makes the row.
4. **Leave them out in `BackupWriter`.** Skip a file of the `preview` directory if this run has stored its asset's original
   whole. A Library's `files` directory is walked before its `preview` one, so this is known by then: the order of
   `STORE_DIRECTORIES` becomes a rule, and gets a comment. Edited Previews are left out too, as the start renders every Edit
   again. *Why this test and not the kind of asset: it covers External, Recoverable, lost and damaged originals with one
   rule.*
5. **Record it in `backup.json`**: `leftOutPreviews`, the number of Previews left out, read as 0 where the field is missing.
   Raise `Backup.FORMAT_VERSION` to 2. *Why: an older build would restore such a Backup without a word, and never make the
   Previews.* The Backup page's list shows its chip on such a Backup.
   - The page's list and the retention still read the Backups made before this change, hence the 0. The restore refuses them,
     and says to use the build that made them: their database lacks the new columns, so this build could not open it.
6. **Mark the assets in `ServerRestore`.** A column `asset.needs_preview`, with a partial index, in both `all.sql` files. It
   stays off the list of the `asset_updated_at` trigger, as it is bookkeeping. Before the files are put in place, the restore
   sets it on each complete, unpurged asset that has its original among the restored files and no unedited Preview. *Why go
   by the files that are there and not by `leftOutPreviews`: this also covers the Previews that `--skip-damaged` leaves out,
   which stay missing today.* Change the wording in the log and in `server-restore-left-out.txt` that says they stay missing.
7. **Make them again: a new `PreviewService`.** `App.start` queues every marked asset after `requeuePendingRenders`, on a
   `QueuedPipeline` that shares the dispatcher of the Edit renders, so both together take a quarter of the cores.
   - It stores the image first, made the way `AssetService.addPreview` makes it, then clears the mark in a transaction. If
     the asset is gone by then, it deletes the image (`discardImages`).
   - If an original cannot be decoded, the service gives up on it: it logs a WARN and clears the mark. If an original cannot
     be read, the asset keeps its mark, and the next start tries again.
   - A Video is opened by its path, so `FileSystemStoreService` has to give the path of an original. Only Libraries on This
     server are ever marked.
8. **Show it as a Background task** for each Library, through a `QueueTally`: a new `TaskClass` and `TaskPhase`, with the
   Library's name as the label. The icon and the words "Restoring Previews for" go into `js/stores/background-tasks.js`. The
   footer's line has room for a short name only, and its tooltip and the panel have it whole.
9. **Show the hourglass** in `result_cell`. *Why: the gray tile alone looks like a photo that is broken.* The cell knows it from
   a new `Asset.needsPreview`, which both reads of an asset have to fill: `AssetRow` and the hand-written one
   (`AssetDao.makeModel`). The CSS shows the hourglass only beside an image that is marked as failed
   (`data-app-image-failed`), as the Preview may be made between the search and the request for the image. Clicks go through
   it to the image, so it can have no tooltip, and its words are `.visually-hidden`, as those of `external_badge` are.
10. **Update the guides**: `docs/backup.md` (the manifest, what is left out, **What differs on the restored server**, **Leaving
    out damaged files**), `docs/runtime.md` (the start's order), `docs/progress.md`, `docs/ui/pages.md`,
    `docs/ui/results.md`, `docs/ui/user-facing-messages.md`, `docs/READINESS.md`, and **Back up** and **After a restore** in
    both READMEs.

### Group 3: The JSON copy

11. **Add the option.** A column `backup.includes_json_copy`, carried as in task 3, and its card in the row "Contents".
12. **Write `database-json.zip`** beside `database.zip`, in either format, from the same snapshot, so both hold the same
    moment. `backup.json` gets its SHA-256, or nothing if there is no JSON copy. The check of the staging disk's space counts
    both. The zip holds, in this order:

    | Entry | What it holds |
    |---|---|
    | `schema/postgres.sql`, `schema/sqlite.sql` | The `all.sql` of both engines, of the build that made it |
    | `<table>.jsonl`, for each table | One row per line, as a JSON object with every column, including NULLs |
    | `counters.json` | The last number that each sequence gave |

    Tables and columns come from the catalog, as in `DatabaseCopy`: none is named in the code, and a type with no form in the
    second table below fails the backup. These are left out: generated columns, SQLite's own tables and full-text index, and
    a key that SQLite numbers by itself (`search_document.id`). SQLite's table of a single numbered column (`person_label`)
    counts as a sequence.

    | Column | Form in the JSON |
    |---|---|
    | A flag | `true` or `false`; SQLite declares it `BOOLEAN` or `TINYINT` |
    | A time | `2026-12-24 03:00:00.1234`, with no zone: the form that SQLite stores (`SqliteOverrides.DATETIME_FORMATTER`), so a fraction only where there is one, and with no zeros at its end. All are in UTC except capture times, which SQLite's catalog cannot tell apart from the others |
    | A vector | Base64 of its float32 values, little-endian, which is how SQLite stores it |
    | Bytes | Base64 |
    | A JSON column | Its text, as SQLite's catalog does not tell it from other text |

13. **Load it in `ServerRestore`** if the Backup is of the other engine and has a JSON copy. Without one, the restore is
    still refused, and the message says to make a Backup with the JSON copy included. A restore into the same engine does not
    read it, so a damaged one does no harm there.
    - Compare its SHA-256, create the schema from its script for this engine, empty the seeded tables, then load each table.
      `adapt` runs after that, as for any restore.
    - On PostgreSQL, reuse what `loadPostgres` does with the foreign keys and the vector indexes. On SQLite, defer the foreign
      keys to the commit (`PRAGMA defer_foreign_keys`). The triggers fill its full-text index.
    - The type of the target column decides how a value is read. **Never read a whole number through `ujson.Num`**, which is
      a `Double`: `external_closed_directory.look` is a time in nanoseconds, too large for a `Double` to hold exactly.
    - A column that this engine's table lacks, or a value it refuses, fails the restore. The message names the table, and the
      server stays empty.
    - For a new SQLite database, ask for twice the size of the unzipped JSON. In three dev databases, the SQLite file was 1.1
      to 1.8 times the size of the unzipped JSON.
14. **Show it in the Backup page's list**: the chip, and the line under the restore commands (`backup_list`). The line names the
    engine that the Backup's manifest does not.
15. **Update the guides**: `docs/backup.md` (the zip, its forms, the restore), `docs/ui/pages.md`,
    `docs/ui/user-facing-messages.md`, `docs/READINESS.md`, and in both READMEs a section on moving to the other engine. The
    warning that a Backup holds password hashes and the link-signing key covers the JSON copy too.

The groups can be merged one at a time, in any order.

## Tests

Written first, as integration tests, in a red-green-refactor cycle.

**`PreviewServiceTests`** (new, both engines)

1. *A Backup without Previews is restored, and the start makes them again.* For each format: a photo, a Video, an asset of an
   External folder and a photo whose original is lost. The Backup lacks the first two Previews and has the other two. After the
   start of the restored server, each Preview has the bytes that it had, and no asset is marked.
2. *An original that cannot be decoded is given up on, and one that cannot be read is tried again at the next start.*

**`JsonCopyTests`** (new, in the PostgreSQL suite, as it needs both engines)

3. *A JSON copy gives back every row on the other engine.* In both directions, and back again, so that the rows can be
   compared on the engine they came from. On the server in the middle, a time, a flag and a vector are read through the DAOs,
   because an error made in both directions would cancel out. A text search finds its asset there, and the next unnamed
   Person gets the right number.
4. *A JSON copy matters only to the other engine.* With it damaged, a restore into the same engine succeeds. A restore into
   the other engine is refused, whether the JSON copy is damaged or missing; the server stays empty.

**Changed**

5. `ServerRestoreTests`:
   - The test of `--skip-damaged` also checks that the start makes the damaged Preview again.
   - *A Server restore that is refused leaves the server as it was* gets a row for a Backup of the format version before this
     change: refused, and told to use the build that made it. The test is tagged `Flaky`, so run it with `make test-flaky`.
6. `BackupSettingsTests`: both options are stored, and a backup under way keeps the options it started with.
7. `FaceRecognitionServiceTests`: a Face's checksum is that of the crop cut from the original by its box, as the crop itself is
   no longer stored. `FileStoreServiceTests`, `PurgePipelineServiceTests`, `FaceCorrectionTests` and
   `ExternalFolderRefreshTests` expect the display crop alone.

## What was measured

On four dev Data directories, and on copies of three of their databases. The scripts are not in the repository.

- Previews are 0.1% of the files' size, so leaving them out saves files to copy rather than space.
- The JSON copy, zipped, was 0.5 to 3.0 MB where the Database copy was 0.6 to 3.3 MB: about 11 KB for each asset in the largest.
- Three SQLite databases held nothing that PostgreSQL would refuse, and the app keeps NUL characters out of what it stores.
