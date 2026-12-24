# Backup and Server restore

## In plain words

Today, if the server's disk dies, so do the photos and everything you know about them. This plan lets Altitude copy
itself to another disk, every night or when you press a button, while people go on using it.

```
Making a backup                                  Getting it back

03:00, or "Back up now"                          a new, empty server
        │                                                │
        ▼                                                ▼
 take a picture of the database                  altitude --restore <backup>
        │   (takes moments, blocks nobody)               │
        ▼                                        is the server empty? ── no ──▶ stop, touch nothing
 copy the photos beside it                               │ yes
        │   (takes a while, blocks nobody)               ▼
        ▼                                        check every file, put it all back
 all there? ── no ──▶ say so in the nav                  │
        │ yes                                            ▼
        ▼                                        start Altitude and log in as before
 delete the oldest backup past the limit
```

It is like photographing a library's card catalog and then copying the books on its cards. New books may arrive
meanwhile: they are in the next copy. The one thing that waits is throwing books away. A photo you purge is gone from
the app at once, but its file stays on the disk until the copy is done.

You choose what a backup looks like:

| | Incremental (the default) | Archive |
|---|---|---|
| On the disk | A folder that grows | One big file each time |
| Each night it copies | Only what is new or changed | Everything |
| Good for | Backups every night | A copy to carry away |

What could go wrong, and what happens then:

| If… | Then… |
|---|---|
| the backup drive is unplugged | the backup fails and a mark shows in the nav, and nothing is written to the wrong disk |
| the server stops during a backup | that backup does not count, and the older ones are still there |
| a photo's file is already lost or damaged | the rest is backed up, you are told how many files are missing, and a backup that still has the photo is kept |
| the disk with the photos is not connected | the backup fails, and no old one is deleted |
| you restore onto a server in use | it refuses |
| a photo in the backup is damaged | the restore stops, counts what is damaged and names the first few, and `--skip-damaged` puts back everything else and lists what is missing |
| you try a restore on a second computer | it leaves your real Watch folders and backups alone until you turn them on |

The work goes in this order: make backups, put them back, add the page and the schedule, and then check it all in
Docker.

## Goals

- An Admin can back up the whole server from **Settings → Backup**: on a schedule, or at once.
- A Backup is files on a disk: the compressed database, the Libraries' files, and anything else a restore needs.
- A backup never stops the server, and nobody has to wait for one: imports, purges, scans and edits go on.
- A Backup can be put into an empty server with one command.

The terms Backup, Incremental backup, Archive backup and Server restore are in [CONTEXT.md](../../CONTEXT.md).

## Decisions

| Area | Decision |
|---|---|
| What is covered | The whole server, never one Library. Not covered: originals of External assets, model files, the config file (it can hold the database password), uploads not yet imported. |
| Format | The Admin's choice: Incremental (the default) or Archive. It applies to scheduled and manual backups alike. |
| Destination | One directory on the server, typed on the Backup page and checked as a Watch folder's path is. |
| Same disk as the Data directory | Allowed, with a warning on the page. |
| Missing drive | A marker file is written when the path is saved. A backup fails if it is gone. Saving the path again writes a new one. |
| Schedule | Off, daily, or weekly on one weekday, at a time in the server's time zone. |
| Missed runs | One backup soon after the start, however many were missed. |
| Overlap | One backup at a time. A scheduled one that falls due during another is skipped and logged. |
| Failure | Not retried before the next scheduled time. |
| Retention | The latest N, 7 by default, of either format and however started. Old ones go only after a new one succeeds. If that one lacks originals, the newest of those that lack the fewest stays too. |
| How a failure shows | On the Backup page, and as a mark on the nav's Settings entry and its Backup item, for Admins, until a backup succeeds. |
| Missing originals | The backup finishes, says how many files it could not find whole, and the mark shows. An Incremental backup keeps those that the latest one has. If none is found, the backup fails. |
| Restore | `--restore <path>` on the command line, into an empty server alone. The process ends when it is done. |
| Damaged file in a Backup | The restore refuses, says how many files are damaged, and names the way on: `--skip-damaged` leaves out such files, restores everything else and lists the photos by name in a text file. A damaged database copy or file list always refuses. |
| Compatibility | A Backup restores to the same database engine, and to the same or a newer schema version. |
| After a Server restore | Watch folders are paused, the schedule is off, no backup starts and the mark shows until an Admin saves the schedule, and every Edit is rendered again. That save makes the server a new one to the marker, so it cannot take the original server's directory. |
| Access | Admins alone, the Background task included. |
| Dependencies | None added: the JDK's zip and gzip, and the PostgreSQL driver's `CopyManager`. |

## Design

### Why nothing has to stop

A backup runs on a thread of its own, in this order:

1. **Hold the purge queue** (`PurgePipelineService.holding`). While the hold is on, the assets handed to the queue wait.
   They are marked for purging already, so they are gone from every view, and only their files stay. The files of a Face
   that a correction, a merge or a refresh deletes wait too.
2. **Read which originals must exist**: those of completed, managed assets that are not marked for purging.
3. **Copy the database** from one snapshot. Writers go on.
4. **Walk `repositories/` and copy the files**, with no lock and no transaction open.
5. **Release the hold**, whatever the outcome. The assets that waited are queued, and the Face files that waited are
   deleted. If the server stops first, its next start queues the assets, as they are marked.

This gives a Backup whose files match its database:

- An import stores its files before its asset is completed, so every completed asset in the snapshot has its files.
- An original is never written again.
- Previews and edited images are replaced by a rename, so a copy reads the old one or the new one, whole.
- An asset that was in the purge queue before the hold is marked in the snapshot too, so the restored server purges it.
- An edited image may be newer than the snapshot, or gone after a revert. So a Server restore sets
  `asset_edit.rendered_version` to NULL, and the start renders each Edit again.
- A file of an import that was under way may be in the Backup with no row to it. It takes space and does no harm.

### The database copy

Both engines use a connection of their own outside the pools, so a long copy takes no connection from the
requests, logs no leak warning and is not cut off by the read time limit.

Either copy goes to a file in staging first, which every start empties, so a slow destination never holds the snapshot
open.

- **SQLite**: `VACUUM INTO`. SQLite needs a local disk, and the destination may be a network share.
- **PostgreSQL**: `COPY … TO STDOUT` for each table in one `REPEATABLE READ, READ ONLY` transaction, with the columns
  named and generated ones left out. The value of the sequence `person_label` goes with it. It needs no `pg_dump`,
  which the image does not have.

Either goes into `database.zip`. PostgreSQL's also holds the `all.sql` of the build that made it, so a newer build can
create the old schema, load it, and let `MigrationService` bring it forward.

### On the disk

```
<destination>/
  altitude-backups.json                  the marker, with the ID of the server that owns the directory
  files/<xx>/<sha256>                    the files that the Incremental backups share
  altitude-20261223T030000Z/             an Incremental backup
    database.zip
    files.gz                             a line per file: path, size, modified time, SHA-256, where it is stored
    backup.json                          written last: a directory without it is no Backup
  altitude-20261224T030000Z.zip          an Archive backup: the same three, and the files under their own paths
```

- The next Incremental backup takes over a line of the latest one if path, size and modified time are the same and the
  shared file is there with that size. It reads every other file, and writes it only if no shared file has its SHA-256.
- An Archive backup is written as `….zip.partial` and renamed at its end. Its files are not compressed again.
- `backup.json` holds the format version, the engine, the schema version, the time, the counts, and the SHA-256 of
  `database.zip` and `files.gz`.
- A backup that would not fit on the disk, with 1 GB to spare, fails before it copies a file, and names the space needed.
- What a failed run wrote (`.partial`, a directory without `backup.json`) goes at once, or after a stop at the start of the
  next. The shared files it had copied stay, so the next run need not write them again.
- Retention deletes only names of this form, then the shared files that no remaining Backup lists.
- A directory whose marker names another server is refused as a destination, since each server's retention would delete
  the other's files.

### The state

A table `backup` with one row, as `system` has: the destination, the marker's ID, the format, the schedule (kind,
weekday, time), the number to keep, when the schedule was saved, and of the last run its start, end, outcome, error and
number of missing files, with whether the server was restored since the schedule was saved. These are not Settings: the
Defaults page would list them, and a path and a time are no `SettingType`.

A run that has a start and no end when the server starts was cut off, and is marked failed.

While the server is restored and the schedule not saved since, no backup starts, by the schedule or by hand. The save then
stores a new marker ID, so the marker of the original server refuses its directory. The restored row keeps the old ID until
then, and nothing uses it.

The next run is the first scheduled moment after the latest of three: the schedule's save, the last start, the last end.
This one rule covers missed runs, skipped ones and failures.

### The Server restore

`App.main` sees `--restore <path>`, and runs it in place of the server, once the native libraries are ready and before
an `Altitude` is built:

1. Refuse, changing nothing, unless the database has no tables and `repositories/` is missing or empty.
2. Check `backup.json`: that it is there, its format version, engine and schema version, and both SHA-256 sums. Then, before the
   long copy, check that `repositories/` can be replaced, that PostgreSQL can create the Backup's schema, and, once the leftovers
   of a cut-off restore are deleted, that there is enough free space.
3. Copy the files to `repositories.restoring`, checking the SHA-256 of each. One that is unreadable is tried again. The first
   that is damaged, missing or still unreadable ends the copy: the rest is checked, and the restore refuses with the number of
   damaged files. With `--skip-damaged` such files are left out instead. Refuse even then if the Backup itself is gone, if many
   files in a row are unreadable, or if none of its originals could be restored.
4. Load the database: SQLite's into a temporary file beside its place, PostgreSQL's in one transaction that runs
   `schema.sql`, empties the seeded tables, drops the foreign keys, loads each table, restores the keys and sets the
   sequence.
5. Pause the Watch folders, turn the schedule off and mark the server restored in one statement, with the last run cleared,
   and clear `rendered_version`, before that database is in place. The marker's ID stays, as the save replaces it.
6. Rename `repositories.restoring`, then put the database in place (the rename, or the commit).

What was left out is listed in `server-restore-left-out.txt` in the Data directory, written with step 5, since the names come
from the database. The originals have their file name, Library, asset ID and path there, and the list says how to put one back. The log ends with the numbers and the path.

A failure up to step 5 leaves the server empty, and the same command can be run again. An Archive backup is read through
the JDK's zip file system, so both formats take one path through the code.

## Tasks

Each group can be reviewed and merged on its own. The server tasks are test-driven, on both engines.

### Group 1: Making a Backup

1. **Add the `backup` table** to both `all.sql` files, with its row class, model and DAO (`repositoryScoped = false`).
   Its state must survive a restart. **The dev and test databases have to be recreated.**
2. **Add `TransactionManager.withSnapshot`**, a connection outside the pools for the database copy. It is the one place
   that opens connections.
3. **Copy the database into `database.zip`** (`service/backup/DatabaseCopy.scala`), for each engine.
4. **Hold the purge queue** in `PurgePipelineService`, and queue the marked assets again on release. It is the one
   conflict between a backup and normal work.
5. **Write both formats** (`service/backup/BackupWriter.scala`): the walk, the file list, the shared files, the archive.
   The walk follows symbolic links, since a Library's store may be one, and skips the hidden `.….tmp` files.
6. **Add retention**, run after a success alone.
7. **Add `BackupService`**: one run at a time, the marker, the outcomes, the number of missing originals, a stop that
   ends the run within seconds. `Altitude.cleanup` stops it first, and the start marks a run that was cut off.
8. **Report the run as a Background task** of the server: a `TaskClass` and a `TaskPhase`, counted in files, with their
   icon and words in `js/stores/background-tasks.js`.

### Group 2: Server restore

9. **Add `ServerRestore`** (`service/backup/ServerRestore.scala`), as designed above.
10. **Read `--restore <path> [--skip-damaged]` in `App.main`**, refuse any other argument, log the progress, and
    end with status 0 or 1. The launcher and the image pass arguments on already.

### Group 3: The schedule and the Backup page

11. **Work out the next run** in a function of the saved state, the time and the zone, and ask it once a minute on the
    actor system's scheduler.
12. **Check and save the form**: the path by `PathRules`, writable, clear of the Data directory and of every Watch folder
    and External folder; the marker; the number to keep, at least 1.
13. **Add the destination to `OwnDirectories.of`**, so that no Watch folder or External folder is added over it later.
14. **Add the page and its routes**, each `@requireAdmin`: the page, its form's save, **Back up now**, and the status,
    which is read again while a backup runs. It lists the Backups by their names, with the time that each was made at
    (`createdAt` of its manifest, as a name gives the order alone) and its restore command for the native jar and for
    Docker. It asks the directory through `DirectoryCalls`, so a drive that hangs does not hang
    the page. It also says that a Backup holds password hashes and the signing key, and does not hold the config file or
    the originals of External folders.
15. **Add Backup to the Settings menu, and the mark**, from a state that `BackupService` keeps in memory, so that the nav
    makes no query for it.

### Group 4: Installing and checking

16. **Extend `scripts/smoke-docker.sh` and `scripts/smoke-jar.sh`**: a backup, a Server restore into an empty server, and a
    start that shows the photos. No suite runs the packaged app.
17. **Rewrite the backup sections** of `README-DOCKER.md` (the mount, UID 1000, `TZ`, the restore through
    `docker compose run --rm`) and `README-NATIVE.md`, and remove the `Makefile`'s `restore-db`, which copies a SQLite
    file without its log.

Each group also updates the guides it changes. New is `docs/backup.md`, with its row in the root `AGENTS.md`. The others
are `docs/runtime.md` (start, stop, `--restore`), `docs/progress.md`, `docs/library-operations.md` (the hold),
`docs/database.md`, `docs/watch-folders.md`, `docs/ui/pages.md`, `docs/ui/user-facing-messages.md`, `docs/READINESS.md`,
and the Background task entry in `CONTEXT.md`.

## Tests

`BackupServiceTests`, both engines:

1. A Backup restored into an empty server gives back every row of every table and every file. Both formats.
2. While a backup runs, an import completes and a purge takes its asset out of the results at once. The restored server
   has the purged asset's files. The purge ends once the backup has.
3. A second Incremental backup writes only the files that are new or changed, and the first still restores its own
   version of a changed Preview.
4. The oldest Backups past the limit go, with the shared files that no other lists. A failed run deletes nothing, and
   other files in the directory stay.
5. A missing marker, a missing original and a stop each leave the right outcome. An unfinished Backup is not listed.
   A photo that is lost or damaged on the disk stays in a Backup that has it.

`ServerRestoreTests`, both engines:

6. Refused, with the server left as it was: a server that is not empty, another engine, a newer schema version, a damaged
   file, an unfinished Backup. With `--skip-damaged` everything but the damaged and missing files is restored, and the originals
   among those are listed by name. A Backup whose files are all gone is still refused.
7. After a restore, the Watch folders are paused, the schedule is off, the Edits wait to be rendered, and an account from
   the Backup can log in.

`BackupScheduleTests`, unit:

8. One table of cases for the next run: daily, weekly, several missed, one skipped during a run, the hour that a clock
   change skips and the one it repeats, and off.

`BackupControllerTests`:

9. The form saves, and each path that is refused has its own message.
10. **Back up now** is refused while a backup runs.
11. The mark shows after a failure, to Admins alone, and goes after a success.

Cases added to existing suites: the new routes in `RouteTableTests`, and a Watch folder over the destination in
`WatchFolderServiceTests`.

Tests 1 and 2 need the restore, so they come with group 2. Tests 3 to 5 come with group 1, where test 3 compares file
lists, and gains its restore in group 2. Tests 8 to 11 and the added cases come with group 3.

## Left out

- A call to a web address after each backup: filed in `triage/improvement.md`.
- Restoring from the Setup page or into a running server.
- Restoring one Library or one photo.
- Moving between SQLite and PostgreSQL by way of a Backup.
- Encrypted Backups, several destinations, and a Backup kept past the limit.
- Reading all shared files again to look for damage. A restore checks every file that it reads.
