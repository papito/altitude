# Backup

How a backup runs, and what a Backup holds. The terms are in [CONTEXT.md](../CONTEXT.md). The connection that the database
is copied on is in [database.md](database.md) (**Connections and transactions**). Why the files match the database is in
[library-operations.md](library-operations.md) (**The hold**).

## Do

- **Keep the entries of `database.zip` in their order, and what each one holds**: a Server restore reads the zip as a
  stream, and the Backups already on a disk have this form.
- **Name no table, column or sequence in the copy.** `DatabaseCopy` asks the catalog, so a new one is in the next Backup
  with no change here.
- **Start a backup, and store what an Admin saves, through `BackupService`** (`start`, `save`), never through the DAO or the
  writer: it lets one run at a time, keeps the marker, and has what the pages show in memory (`status`).
- **Never write to a destination without `BackupMarker.check`.** While a drive is not connected its directory may still be
  there, on another disk.
- **Stop a backup through `BackupWriter.stop`**, which keeps the order that `DatabaseCopy.write` asks for. Tell a stop from
  a failure by whether one was asked for, not by the exception, which varies.
- **Read a Backup, and list those of a destination, through `Backup`** (`read`, `allIn`), which treats both formats alike.
- **Never take a failure to look for "not there".** A drive that does not answer would have a complete Backup deleted as
  unfinished, or its shared files as unused. `Backup.allIn` throws instead.
- **Take what a Backup holds from its `files.gz` alone.** An Archive backup may have an entry that no line lists: half of a
  file whose reading failed.
- **Never let a run delete the last Backup that has a photo.** One that finds no originals fails, one that misses some takes
  them over from the latest Incremental backup, and retention spares the Backup that lacks the fewest.
- **Delete by name only what the table below names**, and follow no symbolic link. The destination may hold a person's own
  files.
- **Delete `backup.json` first, and flush its directory, before anything else that it vouches for.** What a crash leaves is
  then an unfinished Backup, not a complete one with files missing.
- **Put a file in its place only once it is whole and flushed**, through `Backup.placing`. What vouches for other files
  comes after them, `backup.json` last.

## A run

`BackupService.start` answers at once, and the run has a thread of its own. In this order it:

1. records its start in the `backup` table,
2. checks the marker,
3. holds the purge queue, reads which originals must exist, and writes the Backup,
4. records its outcome, still within the hold, whose end first deletes the Face files that waited,
5. lets the purge queue go, and deletes the old Backups.

No other run starts before the last of these, and the success shows from the fourth. Whatever is thrown is recorded as a
failure, with words for the page, and the log has the cause.

- **The originals that must exist** are those of the completed assets of every Library, the Trash included, but for External
  assets and those marked for purging (`AssetDao.getOriginalSizes`). One is missing if it is gone, cannot be read, or has
  another size than was imported (`asset.size_bytes`), as after a power cut. A run that misses some succeeds, and the log
  names a few of them.
- **A run fails if every original is missing**, or if the Data directory has no `repositories`: a disk is then likely not
  connected, as adding a Library makes that directory.
- **Two numbers tell of missing originals.** `missing_files`, in the table and on the pages, counts those missing on the disk.
  `lacked_originals`, in `backup.json`, counts those that the Backup does not hold whole either, which retention goes by.
- **What the pages show is in memory** (`BackupService.status`): the run under way with its files, the last run that ended,
  and whether attention is needed. It is, if that last run failed or missed originals, if the schedule was not saved since a
  Server restore, or if the run under way is stalled. The row has lost the last outcome once another run starts, and may lack
  one that the database refused.
- **A run is stalled** (`isStalled`) once it has read and written nothing for an hour, as with a drive that does not answer.
  It goes on, and no other starts, until it ends or the server stops. SQLite's own copy into staging does not show as
  reading or writing, but takes minutes at most.
- **The run is a Background task of the server**, which Admins see in the footer (**A backup**, [progress.md](progress.md)).
- **A stop of the server** waits only seconds for the run (**Shutdown**, [runtime.md](runtime.md)), which may hang on a
  drive that does not answer, then records the failure itself. If the run goes on after that, it records nothing. A run
  whose outcome was never recorded is marked failed by the next start (`startup`).

### The marker

`altitude-backups.json` in the destination has the ID of the server that owns it, which `BackupService.save` writes if there
is none. A backup fails if the file is gone, cannot be read or names another server. A save refuses the last two, and never
replaces a marker that is there: the retention of each server would delete the Backups of the other.

A restored server has the ID and the destination of the original one, which may still run. So `start` refuses until an Admin
has saved the Backup page (`Start.Restored`), and that save gives the restored server an ID of its own. The original's
directory is then refused as any other server's is, until its marker is deleted.

## The database copy

`DatabaseCopy.write` writes `database.zip` to the stream it is given, as of one moment, while writers go on. The copy goes
into staging first, so a slow destination never holds the snapshot open, which on PostgreSQL would hold back vacuum.

On SQLite the zip has one entry, `altitude.db`, a database file that `VACUUM INTO` wrote.

On PostgreSQL it has, in this order:

| Entry | What it holds |
|---|---|
| `schema.sql` | The `all.sql` of the build that made the copy, which also seeds some tables |
| `<table>.copy`, for each table, empty ones too | On the first line the target of a `COPY`, such as `system (id, version)`, quoted where needed. Then the rows in `COPY`'s text format, as `COPY <target> FROM STDIN` reads them |
| `sequences.sql` | A `setval` for each sequence that has been used. It can be empty |

- The tables are in the order of their names, not of their references.
- Generated columns are left out, since PostgreSQL computes them again, and so is `_core`, which never has a row.
- A sequence is no part of a snapshot. Its value is read after the rows, so it is never behind them.

## On the disk

`BackupWriter` writes one Backup into the destination, a directory on the server that must exist:

| Name in the destination | What it is |
|---|---|
| `altitude-backups.json` | The marker, above |
| `altitude-<time>/` | An Incremental backup. Without `backup.json` it is unfinished |
| `altitude-<time>.zip` | An Archive backup |
| `altitude-<time>.zip.partial` | An unfinished Archive backup |
| `files/<xx>/<sha256>` | A file that the Incremental backups share. `<xx>` is the start of its hash |
| `files/next.partial` | A shared file that is being written |

The time is UTC, as in `20261223T030000Z`. A new Backup is always the latest by name: if the clock is not past the latest name
there, as after it was set back, the new one takes the second after that name. So names give the order alone. When a Backup
was made is `created_at` in its `backup.json`, which is what a page shows.

Both formats hold the same things, an Archive backup as entries of its zip:

| Name in the Backup | What it holds |
|---|---|
| `database.zip` | The database copy, above |
| `files.gz` | A line of JSON for each of the Libraries' files: `path`, `size`, `modified_at`, `sha256` and `stored_at` |
| `backup.json` | The format version, the engine, the schema version, the time, the numbers of files, bytes and lacked originals, and the SHA-256 of `database.zip` and `files.gz` |
| `repositories/<path>` | In an Archive backup alone, the files themselves, not compressed again |

- `path` is relative to the data directory's `repositories`, `stored_at` to the Backup itself. In an Incremental backup
  that is `../files/<xx>/<sha256>`, so one path through the code finds a file in either format.
- The store is walked once the database is copied: of each Library the directories `files`, `preview`, `display` and `faces`,
  and in those the ones named by the start of an ID. A new kind of file joins `BackupWriter.STORE_DIRECTORIES`. Symbolic
  links are followed. The store's hidden `.….tmp` files, and whatever is no regular file, are left out.
- **A file that is gone** by the time it is copied is left out. So is **one that cannot be read**, with a WARN that has its
  path. **A directory that cannot be listed** fails the backup, as too much could be missing.
- **A file that changes while it is read** is kept as it was read. Its line has the size that was read and the modified
  time from before, so the next Incremental backup sees another file and reads it again.
- **An original of the wrong size** is copied and listed as it is, unless an earlier Backup has it whole.
- **Lacked originals** are counted, not listed.

### What an Incremental backup copies

It takes over the line of the latest complete Incremental backup if the path, the size and the modified time are the same
and the shared file is there with that size. It reads every other file, and writes it only if no shared file has its
SHA-256. If the latest list cannot be read, it reads every file.

It also takes over the line of an original that is missing on the disk, if the shared file is there. So a photo that is lost
or damaged stays in every new Incremental backup for as long as its asset does. An Archive backup has only what is on the
disk.

### Space

Each check comes before the copy that it is for, names the space that is needed and what is there, and leaves 1 GB free, as
the server may write to the same disk (`Backup.requireSpace`):

- The disk of staging must have room for the database at its full size.
- The destination must have room for what staging got, on SQLite not yet compressed.
- Once `database.zip` is written, the destination must have room for the files. An Incremental backup counts only those
  that it cannot take over. If they do not fit, it leaves out those with the size of a shared file too: a failed run may
  have copied them.

### After a failure

The words for the page say whose disk failed: a temporary file in staging (`StagedFile`) names the Data directory, all else
the destination. They have no path but the destination's (`Backup.failure`).

A failed run deletes what it wrote at once, but not the shared files that were complete, so the next one need not copy them
again. What a stop, a crash or a drive that is gone leaves, the next run deletes as it starts.

### Which Backups are kept

After a Backup is complete, and only then, `BackupRetention.run` deletes the oldest ones past the number to keep, of either
format, and then every shared file that no remaining Backup lists.

- The Backup just made is the latest, so it always stays.
- If it lacks originals, the newest of the Backups that lack the fewest stays too, beyond the number to keep, as long as that
  is fewer. It goes once a new Backup lacks no more than it does.
- The file lists of the remaining Incremental backups are read before anything is deleted. If one cannot be read, or the
  Backup just made is not the latest there, nothing goes. A Backup with a damaged list stops this until it is past the limit itself, and
  while originals are lacked, so does any with a damaged `backup.json`.
- All shared files are checked each time, so those that a failed run copied, or that an earlier retention did not reach, go too.
- A Backup or a directory of shared files that is a symbolic link stays. A linked Backup counts towards the limit, and its
  files stay too.
- A failure is a WARN in the log, and the Backup just made still counts as a success. The next run tries again, as it does
  after a stop.
