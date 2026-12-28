# Backup

How a backup runs, what a Backup holds, and the Server restore. Code: `altitude/src/altitude/core/service/backup/`. See
also **Connections and transactions** (`docs/database.md`) for `withSnapshot` and `withLoading`, and **The hold**
(`docs/library-operations.md`) for why the files match the database.

## Do

- **Keep the entries of `database.zip` and `database-json.zip`, their order and their value forms** (`JsonCopy.FORMS`,
  `Column.toJson`). A Server restore reads each zip as a stream, and the Backups already on disks have this form.
- **Name no table, column or sequence in either copy.** `DatabaseCopy` and `JsonCopy` ask the catalog. Only a new column
  type needs work (**A new table or column**, `docs/database.md`).
- **Start a run, and save what an Admin enters, through `BackupService`** (`start`, `save`), never through the DAO or the
  writer. It lets one run at a time, keeps the marker, and holds the run's `status` in memory.
- **Write nothing to a destination before `BackupMarker.check`** (only a save's own marker write goes without it). With
  a drive unplugged, its directory may still be there, on another disk.
- **Stop a run through `BackupWriter.stop`.** So that no stop is missed, keep it setting the flag before `endSnapshots`,
  and `DatabaseCopy.staged` calling `carryOn` inside `withSnapshot`. Tell a stop from a failure by whether one was asked
  for, not by the exception, which varies.
- **Read and list Backups through `Backup`** (`read`, `allIn`), which handles both formats.
- **Never take a failed look for "not there".** A drive that does not answer would have a complete Backup deleted as
  unfinished, or its shared files as unused. `Backup.allIn` throws instead.
- **Take what a Backup holds from its `files.gz` alone.** An Archive backup may have an unlisted entry: half of a file
  whose read failed.
- **Never let a run delete the last Backup that has a photo.**
- **Delete only what `Backup` and `BackupRetention` match by name, and follow no symbolic link.** The destination may hold
  a person's own files.
- **Delete `backup.json` first, and flush its directory, before anything it vouches for.** A crash then leaves an
  unfinished Backup, not a complete one with files missing.
- **Put a file in its place only once it is whole and flushed** (`Backup.placing`). What vouches for other files is
  written after them, `backup.json` last.
- **Restore nothing over anything, and put the database in its place last.** A server with its database and without its
  files looks complete.
- **The restored server must do nothing to what the original may still use**: Watch folders, destination, buckets. Switch
  off in `ServerRestore.adapt` whatever a new feature does by itself outside the Data directory.

## A run

`BackupService.start` returns at once, and the run has its own thread. Keep this order:

1. Record the start in the `backup` table, before the marker is read, which a hung drive can block for good.
2. `BackupMarker.check`.
3. Within `purgePipeline.holding`: read which originals must exist, write the Backup, record the outcome.
4. Retention, after the hold. No other run starts until it ends.

- **Originals that must exist** are `AssetDao.getOriginals` of every Library on This server. One that is gone, unreadable
  or of another size is missing, and the run still succeeds. If all are missing, or there is such a Library and no
  `repositories` folder, the run fails, as a disk is likely not connected.
- A Library on an Object store has its rows in a Backup and none of its files.
- `last_missing_files` (table, pages) counts originals missing on the disk. `lacked_originals` (`backup.json`), which
  retention goes by, counts those that the Backup does not hold whole either.
- Pages take the run's state from `BackupService.status`, not the row: the next run clears the row's outcome, and the
  database may have refused it.
- An error on the page says whose disk failed (the Data directory's for staging, else the destination's) and holds no path
  but the destination's (`Backup.failure`).

### The schedule

- The next run is the first scheduled moment after the latest of: the schedule's save, and the last run's start and end.
  So after downtime one backup runs soon after the start, and a failure waits for the next scheduled time.
- A backup due while another runs is skipped. `passedOver` remembers it, as the row records neither a skip nor a run that
  the database refused.

### What an Admin enters

- **The destination** must be a directory that the server can list and write to, overlapping neither the app's own
  directories nor any Library's Watch folder or External folder, deleted but unpurged ones included. It then is one of the
  app's own directories (**The app's own directories**, `docs/watch-folders.md`). One on the Data directory's device is
  allowed, with a warning.
- **No transaction waits for the destination.** A save and the list of Backups reach it through `DestinationCheck`, within
  `DESTINATION_LIMIT` per call (in the list, per Backup). The check ends before the save's transaction, which takes
  `lockPaths` and checks again if the Watch folders or External folders changed meanwhile.
- Saves are `synchronized`, as one that stores nothing deletes the marker it wrote.
- A save that turns the schedule off and keeps the destination neither checks it nor writes its marker, as the drive may
  be gone.
- A run under way keeps the values of its start, and its end writes only the last-run columns.

### The marker

`altitude-backups.json` in the destination holds the owning server's ID (`backup.marker_id`, not `system.server_id`, which
names the server in Object store buckets). `save` writes it if absent. A run fails if it is gone, unreadable or another
server's. A save refuses the last two and never replaces a marker: each server's retention would delete the other's
Backups.

A restored server has the original's marker ID and destination, so `start` refuses (`Start.Restored`) until an Admin saves
the Backup page, which gives it an ID of its own.

## The database copy

`DatabaseCopy.staged` copies the database into staging, as of one moment, while writers go on. Only then does it go to the
destination: a slow drive must not hold the snapshot open, which on PostgreSQL holds back vacuum.

- PostgreSQL's tables are copied in name order, not reference order.
- A sequence is not part of a snapshot: read its value after the rows, so it is never behind them.

### The JSON copy

`database-json.zip` (`JsonCopy`) is optional. It restores onto the other engine, and scripts can read it.

- It is of the same moment as `database.zip`: one snapshot on PostgreSQL, the `VACUUM INTO` file on SQLite.
- A column's type decides the form of its values, which must be the same from both engines.
- It leaves out what a database makes by itself: generated columns, SQLite's own tables and full-text index, and keys that
  SQLite numbers. A SQLite table with only such a key stands for the sequence of its name (`person_label`).
- A column type without a form, or a value that the other engine could not load (a 2 in a flag, February 30), fails the
  backup, while the original server is still there.

## On the disk

File names are constants in `Backup`. Incremental backups are directories that share a `files` directory beside them, with
files named by SHA-256. An Archive backup is one zip.

- Names give the order: a new Backup is the latest by name even after the clock is set back. `created_at` in `backup.json`
  says when it was made.
- A new kind of stored file joins `BackupWriter.STORE_DIRECTORIES`, laid out as `<kind>/<first two of the ID>/<file>`.
  Keep `FILES` first: leaving out Previews needs the originals stored before them.
- Copy the database before walking the store. The walk follows symbolic links.
- A file that is gone or unreadable is left out. A directory that cannot be listed fails the run.
- A file that changes while it is read gets the size that was read and the earlier modified time, so the next Incremental
  backup reads it again.
- An original of the wrong size is copied as it is, unless an earlier Backup has it whole.
- An Admin can leave out Previews and Camera pictures, nothing else. A run leaves them out only for assets whose original
  it stored with the imported SHA-256, so the restore can make them again.
- **Incremental**: a line of the latest complete Incremental backup is reused if path, size and modified time match and the
  shared file is there with that size. So is the line of an original missing on the disk, so a lost photo stays in new
  Incremental backups as long as its asset does. An Archive backup has only what is on the disk.
- Check space before a new copy step: `Backup.requireSpace`.

### Which Backups are kept

`BackupRetention.run`, only after a complete Backup, deletes the oldest past the number to keep, of either format, then
the shared files that no remaining Backup lists.

- If the new Backup lacks originals, the newest of those that lack the fewest stays too, if that is fewer.
- Read all remaining file lists before any delete. Delete nothing if one cannot be read, if the new Backup is not the
  latest there, or, while originals are lacked, if a `backup.json` is damaged.
- A linked Backup stays, counts towards the number, and keeps its files.
- A failure is a WARN, and the Backup still counts as a success.

## The Server restore

`ServerRestore.run` runs in place of the server, from the loaded config alone: there is no `Altitude`, so no services. It
loads a database of an older schema version as it is, and the first start migrates it, so its statements must work on old
schemas (**What must stay readable**, `docs/migrations.md`).

- The file copy can take hours, so check before it whatever would fail after it.
- Write only under `repositories.restoring.lock`, as a second restore would delete the first one's copy.
- Delete what a cut-off restore left before checking free space, as it may have filled the disk.
- Files go into `repositories.restoring`. Rename it to `repositories`, then put the database in place: SQLite renames
  `altitude.db.restoring`, PostgreSQL commits its one load transaction.
- Once `repositories` is in place, delete nothing unless the database is seen to be empty: a connection lost during the
  commit may still have committed.
- A JSON copy must have exactly its script's tables and columns.
- No message of a failed load may quote a row, which can hold a password hash.
- Refuse a `files.gz` line whose path leaves the store or repeats, or whose file is not where a backup puts it.
- A cut-off before `repositories` is renamed leaves the server empty, and the same command starts over. One between that
  and the database leaves a server that a restore refuses until `repositories` is moved out.

### Leaving out damaged files

- One damaged file refuses the restore, though the rest is still checked, to count the damage. Only a restore verifies a
  Backup's files.
- `--skip-damaged` leaves out damaged, missing or unreadable Library files. A damaged `files.gz`, `backup.json` or database
  copy, or a failed write to the Data directory, still refuses.
- A Backup that is gone is not a damaged one: `backup.json` is read again at each damaged file. The restore also fails after
  `UNREADABLE_IN_A_ROW` unreadable files in a row, or with no original or no file intact.
- `server-restore-left-out.txt` in the Data directory lists what was left out and how to put photos back. Write it before
  the database is in place. It does not make a server count as used.

### The command

`App.main` takes `--restore <path>`, with `--skip-damaged` before or after it. It refuses any other argument, so a typo
never starts a server, and exits 0 once the server can be started, else 1. The command is also written out in
`BackupController.restoreCommands`, `README-DOCKER.md` and `README-NATIVE.md`.

## What differs on the restored server

`adapt` and `markWithoutPreview` make these changes, whichever database copy was loaded:

- Watch folders not yet paused are paused, with a reason: they would import, and delete, files that the original waits for.
- The backup schedule is off, `is_restored` is set, and there is no last run: the destination is the original's, and the
  run that made the Backup would look cut off.
- No Edit counts as rendered (`asset_edit.rendered_version`), as an edited image may be newer than the database, or gone.
- `asset.needs_preview` is set where the original is restored but its unedited Preview, or a raw file's Camera picture, is
  not. The files decide, not `left_out_previews`. An original that `--skip-damaged` left out counts as restored, so one
  copied back before the first start gets its images.
- Sessions are deleted, as a logout on the original would not end them here.
- `system.server_id` is cleared, so the start makes a new one: the original may still use the files on Object stores
  (**Which server uses a Library's files**, `docs/runtime.md`).

The rest is as it was, accounts and the signing key (**Signed URLs**, `docs/import.md`) included. The first start
discards unfinished Imports, as after any stop. But while `is_restored`, their files stay on an Object store that this
server has not taken over: the original may have completed them, and these may be the only copies
(`PurgeService.pruneDanglingAssets`).
