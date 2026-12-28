# Backup

How a backup runs, what a Backup holds, and the Server restore. The connection that the database is copied on is in
[database.md](database.md) (**Connections and transactions**). Why the files match the database is in
[library-operations.md](library-operations.md) (**The hold**).

## Do

- **Keep the entries of `database.zip` and `database-json.zip` in their order, and what each one holds**, the form of each
  type in `JsonCopy.FORMS` included: a Server restore reads the zip as a stream, and the Backups already on a disk have this
  form.
- **Name no table, column or sequence in either copy.** `DatabaseCopy` and `JsonCopy` ask the catalog, so a new one is in the
  next Backup with no change here. Only a new type of column needs one (**A new table or column**,
  [database.md](database.md)).
- **Start a backup, and store what an Admin saves, through `BackupService`** (`start`, `save`), never through the DAO or the
  writer: it lets one run at a time, keeps the marker, and has what the pages show in memory (`status`).
- **Never write to a destination without `BackupMarker.check`.** While a drive is not connected its directory may still be
  there, on another disk.
- **Stop a backup through `BackupWriter.stop`**, which keeps the order that `DatabaseCopy.staged` asks for. Tell a stop from
  a failure by whether one was asked for, not by the exception, which varies.
- **Read a Backup, and list those of a destination, through `Backup`** (`read`, `allIn`), which treats both formats alike.
- **Never take a failure to look for "not there".** A drive that does not answer would have a complete Backup deleted as
  unfinished, or its shared files as unused. `Backup.allIn` throws instead.
- **Take what a Backup holds from its `files.gz` alone.** An Archive backup may have an entry that no line lists: half of a
  file whose reading failed.
- **Never let a run delete the last Backup that has a photo.** One that finds no originals fails, one that misses some takes
  them over from the latest Incremental backup, and retention spares the Backup that lacks the fewest.
- **Delete only what `Backup` and `BackupRetention` match by name**, and follow no symbolic link. The destination may hold
  a person's own files.
- **Delete `backup.json` first, and flush its directory, before anything else that it vouches for.** What a crash leaves is
  then an unfinished Backup, not a complete one with files missing.
- **Put a file in its place only once it is whole and flushed**, through `Backup.placing`. What vouches for other files
  comes after them, `backup.json` last.
- **Restore nothing over anything, and put the database in its place last.** A server with its database and without its
  files looks complete, and is not.
- **Have the restored server do nothing to what the original one may still use**: its Watch folders, its destination and
  its buckets. What a new feature does outside the Data directory by itself is switched off in `ServerRestore.adapt`.

## A run

`BackupService.start` answers at once, and the run has a thread of its own. In this order it:

1. records its start in the `backup` table, before the marker is read, which a drive that hangs can hold up for good,
2. checks the marker,
3. holds the purge queue, reads which originals must exist, and writes the Backup,
4. records its outcome, still within the hold, whose end first deletes the files that waited,
5. lets the purge queue go, and deletes the old Backups. No other run starts before this ends.

- **The originals that must exist** are those of `AssetDao.getOriginals`, of every Library on This server. One is missing
  if it is gone, cannot be read, or has another size than was imported, as after a power cut. A run that misses some
  succeeds.
- **A run fails if every original is missing**, or if the Data directory has no `repositories` though there is a Library on
  This server: a disk is then likely not connected.
- **A Library on an Object store** has its rows in a Backup and none of its files.
- **Two numbers tell of missing originals.** `missing_files`, in the table and on the pages, counts those missing on the disk.
  `lacked_originals`, in `backup.json`, counts those that the Backup does not hold whole either, which retention goes by.
- **Take what the pages show from `BackupService.status`, not from the row**, which has lost the last outcome once another
  run starts, and may lack one that the database refused. The nav's mark shows its `attention` (**Nav**,
  [ui/pages.md](ui/pages.md)).
- **A stop of the server** waits only seconds for the run (**Shutdown**, [runtime.md](runtime.md)), which may hang on a
  drive that does not answer, then records the failure itself. A run whose outcome was never recorded is marked failed by
  the next start (`startup`).

### The schedule

`BackupState.nextRun` works out the next scheduled backup, and `BackupService.tick` starts it once it is due. The first
tick comes a minute after the app is served, so a backup that was missed does not compete with the start. Each tick reads
the row, so a save takes effect at the next one.

- **The next backup is at the first scheduled moment after the latest of three**: the schedule's save, and the start and the
  end of the last run. So however many were missed, one backup runs soon after the start, and a failure waits for the next
  scheduled time.
- **A backup that falls due while another runs is skipped.** The service remembers up to when it has dealt with the schedule
  (`passedOver`), since the row tells neither of a skipped backup nor of a run that the database refused to record.
- **The schedule is a time of day in the server's zone.** A clock change neither drops a backup nor doubles it.

### What an Admin enters

`BackupService.save` takes what the form holds (`BackupSpec`), and names every refused field at once (`BackupForm`).

- **The destination** is a directory that is there, that the server can list and write to, and that overlaps neither the app's
  own directories nor a Watch folder or External folder of any Library, one deleted but not purged yet included. A Watch
  folder that deletes would lose the Backups, one inside the destination would import them, and nothing writes to an External
  folder's directory.
- **It is one of the app's own directories from then on** (**The app's own directories**, [watch-folders.md](watch-folders.md)).
- **Turning the schedule off always works.** That save neither checks an unchanged destination nor writes its marker, as the
  drive may be gone.
- **No transaction waits for the destination.** `DestinationCheck` makes every call to it, waits for a drive that hangs only
  `DESTINATION_LIMIT`, and is done before the save's transaction. That takes the paths' turn (`lockPaths`), as an add of a Watch
  folder or an External folder does, and if one was added since the check, the save checks again.
- **Saves take turns**, as one that then stores nothing deletes the marker that it wrote. A marker may still be left in
  a refused directory, by a write that ends after its time ran out, or by a crash. After a first save it has an ID that
  the next start does not know, so the directory is then refused as another server's until that marker is deleted.
- **A backup under way goes on as it started**, with the values of its start. So its retention never reaches a new
  destination, and its end writes only the columns of the last run.

### The marker

`altitude-backups.json` in the destination has the ID of the server that owns it, which `BackupService.save` writes if there
is none. A backup fails if the file is gone, cannot be read or names another server. A save refuses the last two, and never
replaces a marker that is there: the retention of each server would delete the Backups of the other.

This ID (`backup.marker_id`) is not the one that names the server in the buckets of Object stores (`system.server_id`).

A restored server has the marker's ID and the destination of the original one, which may still run. So `start` refuses until an
Admin has saved the Backup page (`Start.Restored`), and that save gives the restored server an ID of its own. The original's
directory is then refused as any other server's is.

### What the page lists

`BackupService.backupsIn` lists the complete Backups of a directory. `DESTINATION_LIMIT` is for each Backup, not for all, so a
slow drive with hundreds of them is read to the end. A destination on the device of the Data directory is allowed, with a
warning. The check misses two partitions, or two volumes, on one disk, and under Docker Desktop a directory mounted from
the host.

## The database copy

`DatabaseCopy.staged` copies the database into staging, as of one moment, while writers go on. From there it goes to the
destination, so a slow one never holds the snapshot open, which on PostgreSQL would hold back vacuum.

On SQLite `database.zip` has one entry, the file that `VACUUM INTO` wrote. On PostgreSQL it has the build's `all.sql`, an
entry in `COPY`'s text format for each table, empty ones too, and a `setval` for each sequence that has been used.

- The tables are in the order of their names, not of their references.
- A sequence is no part of a snapshot. Its value is read after the rows, so it is never behind them.

### The JSON copy

If an Admin includes it, the Backup also has `database-json.zip` (`JsonCopy`), from which a server on the other engine is
restored, and which scripts can read. It is of the same moment as `database.zip`: on PostgreSQL both are read in one
snapshot, and on SQLite it is made from the file that `VACUUM INTO` wrote. It has the `all.sql` of both engines, then
`<table>.jsonl` for each table, empty ones too, with a row on each line and every column by its name, then `counters.json`.

The type of a column decides the form of its values, which is the same from both engines:

- A flag is `true` or `false`, bytes are Base64, and a vector is Base64 of its little-endian float32 values.
- A decimal is in plain notation without trailing zeros: PostgreSQL would keep the zeros, and SQLite would write an exponent.
  An infinity in a column of fractions is the string `Infinity` or `-Infinity`.
- A time is in the form that SQLite stores (`SqliteOverrides.DATETIME_FORMATTER`), with no zone: capture times are the
  camera's, all others are UTC. A day is ISO text.
- JSON is a string, as SQLite's catalog does not tell it from text.
- **What a database makes by itself is left out**: generated columns, SQLite's own tables and full-text index, and a key that
  SQLite numbers, such as `search_document.id`. A SQLite table that has nothing but such a key stands for the sequence of its
  name (`person_label`).
- **A column of a type without a form fails the backup**, and so does a value that the other engine could not load, such as a
  2 in a flag or a February 30, which SQLite would store. So it shows while the original server is still there, not at the
  restore.

## On the disk

`Backup` has the name of each file as a constant. An Incremental backup is a directory `altitude-<time>` beside the `files`
directory that the Incremental backups share, where a file is named by its SHA-256. An Archive backup is one zip, with the
files under `repositories`. Both have the same entries: `database.zip`, `database-json.zip` if included, `files.gz` with a line
for each of the Libraries' files, and `backup.json`.

- **A new Backup is always the latest by name**: if the clock is not past the latest name there, as after it was set back,
  the new one takes the second after that name. So names give the order alone. When a Backup was made is `created_at` in its
  `backup.json`.
- **A new kind of file joins `BackupWriter.STORE_DIRECTORIES`.** The store is walked once the database is copied, and
  symbolic links are followed.
- **A file that is gone** by the time it is copied is left out. So is **one that cannot be read**, with a WARN.
  **A directory that cannot be listed** fails the backup, as too much could be missing.
- **A file that changes while it is read** has a line with the size that was read and the modified time from before, so the
  next Incremental backup reads it again.
- **An original of the wrong size** is copied and listed as it is, unless an earlier Backup has it whole.
- **An Admin can leave out Previews**, and with them the Camera pictures, but nothing else. The run then leaves out these
  images, the edited Preview included, of each asset whose original it has stored with the SHA-256 that was imported, since
  the restored server makes them again. All others are in the Backup: those of External assets, and those of originals that
  are missing or damaged, even if an earlier Backup has these whole.

### What an Incremental backup copies

It takes over the line of the latest complete Incremental backup if the path, the size and the modified time are the same
and the shared file is there with that size. It reads every other file, and writes it only if no shared file has its
SHA-256.

It also takes over the line of an original that is missing on the disk, if the shared file is there. So a photo that is lost
or damaged stays in every new Incremental backup for as long as its asset does. An Archive backup has only what is on the
disk.

### Space

Each check comes before the copy that it is for, and leaves 1 GB free, as the server may write to the same disk
(`Backup.requireSpace`):

- The disk of staging must have room for the database at its full size, or for twice that with a JSON copy.
- The destination must have room for what staging got, and then for the files. If those that an Incremental backup cannot take
  over do not fit, it leaves out those with the size of a shared file too: a failed run may have copied them.
- For a Server restore, the Data directory must have room for the files and, on SQLite, for the database: twice the size of
  the unzipped JSON if it is loaded from a JSON copy, as the indexes add to it. PostgreSQL's disk cannot be asked.

### After a failure

The words for the page say whose disk failed: a temporary file in staging (`StagedFile`) names the Data directory, all else
the destination. They have no path but the destination's (`Backup.failure`).

A failed run deletes what it wrote at once, but not the shared files that were complete, so the next one need not copy them
again. What a stop, a crash or a drive that is gone leaves, the next run deletes as it starts.

### Which Backups are kept

After a Backup is complete, and only then, `BackupRetention.run` deletes the oldest ones past the number to keep, of either
format, and then every shared file that no remaining Backup lists.

- If the Backup just made lacks originals, the newest of the Backups that lack the fewest stays too, beyond the number to
  keep, as long as that is fewer.
- The file lists of the remaining Incremental backups are read before anything is deleted. If one cannot be read, or the
  Backup just made is not the latest there, nothing goes. A Backup with a damaged list stops this until it is past the limit
  itself, and so does any with a damaged `backup.json` while originals are lacked.
- A Backup or a directory of shared files that is a symbolic link stays. A linked Backup counts towards the limit, and its
  files stay too.
- A failure is a WARN in the log, and the Backup just made still counts as a success. The next run tries again.

## The Server restore

`ServerRestore.run` loads a Backup into an empty server, from the loaded config alone: it runs in place of the server, before
an `Altitude` is built. In this order it:

1. refuses a server that is not empty: one whose database has tables, or on SQLite has a file, or whose `repositories` has
   anything in it, or is a link or a mount, as the restore puts a folder of its own there,
2. refuses a path that leads to no complete Backup, and one that this build or this server cannot take: a newer format or
   schema version, or the other database engine with no JSON copy,
3. compares `files.gz` and the copy of the database that it uses with their SHA-256, then finds out what would else fail only
   after hours of copying (below),
4. copies the files into `repositories.restoring`, and compares each with its SHA-256,
5. loads the database, compares its schema version with the one in `backup.json`, and changes what is to differ (below),
6. renames `repositories.restoring` to `repositories`, then puts the database in its place.

- **The JSON copy is used only if the Backup is of the other engine.** The copy that is not used is not read at all, so
  damage to it does no harm.
- **The checks before the copy** leave nothing behind, and are made under a lock (`repositories.restoring.lock`), as a
  second restore would delete what the first has copied. An empty `repositories` is deleted and made again, as nothing
  else tells of every mount. On PostgreSQL the pgvector extension is created, and the Backup's script is run and rolled
  back. Then what a cut-off restore left is deleted, and only after that is the free space checked, as it may have
  filled the disk.
- **The two engines differ in the last step.** SQLite's database is a file beside its place, `altitude.db.restoring`, that is
  renamed. PostgreSQL's is loaded in one transaction, whose commit is the last step. Its foreign keys and vector indexes are
  dropped for the load and made again after it.
- **A JSON copy must have exactly the tables and columns that its script makes.** On SQLite the foreign keys are checked once
  all rows are in.
- **No message of a failed load holds a row.** The detail of a PostgreSQL error can quote one, with a password hash, so the
  connection leaves it out (`TransactionManager.withLoading`).
- **A Backup of an older schema version** is loaded as it is, from a JSON copy too, as that has the script of its own build.
  The first start treats it as any other database that is behind (**Startup**, [runtime.md](runtime.md)).
- **A line of `files.gz` is refused** if its path leaves the store or was there before, or if its file is stored anywhere but
  where a backup puts it. So an Archive backup that was unpacked into a directory restores too.
- **One damaged file refuses the whole restore**, unless `--skip-damaged` is given (below). The copy ends there, but the rest is
  still checked, so the message can tell what the option would cost. Nothing looks for damaged files on the backup disk
  before a restore does.
- **A file that cannot be read** is read once more after a wait, as a drive may drop out for a moment. Only then does it count
  as damaged. One that is read and has another SHA-256 is damaged at once.

### Leaving out damaged files

With `--skip-damaged` a Library's file that is damaged, missing or unreadable in the Backup is left out, no part of it is
put in place, and the restore goes on. All else still refuses, a damaged `files.gz`, `backup.json` or copy of the database
included, and so does a failure to write to the Data directory.

- **`server-restore-left-out.txt`**, at the top of the Data directory, lists what was left out, and tells a person how to put
  a photo back. It is written before the database is in place, so a cut-off cannot lose it. It does not make a server count as
  used, no backup copies it, and the next restore deletes it before it copies.
- **An original that is left out** keeps its asset, which cannot be opened. The next backup counts it as missing. If the file
  is copied to its path before the first start, the asset has all it had. If it is copied later, the next start makes a
  missing Preview, but the Edit stays unrendered until it is changed.
- **A Backup that is gone is not a damaged one.** A drive that is disconnected midway would have every file after that left out.
  So `backup.json` is read again at each damaged file, and the restore fails if it cannot be. It also fails after
  many unreadable files in a row (`UNREADABLE_IN_A_ROW`), and if no original could be restored, or no file at all.

### The command

`App.main` runs a Server restore for `--restore <path>`, with the config that the server would start with. `--skip-damaged` can
come before or after it. Any other argument is refused, so a misspelled one never starts a server. The process ends with
status 0 once the server can be started, else with 1.

- **A relative path** is resolved against the directory that the command runs in, where one in the config is resolved against
  the jar's folder.
- **A path that starts with `~`** is refused, as a shell does not expand it inside quotes.
- **A Ctrl-C or a SIGTERM** ends the process at once, as a crash does (below).

### What a cut-off restore leaves

A refusal changes nothing, and a failure deletes what was copied. After a crash or a power cut, what a person finds depends on
when it came:

| Cut off | What is there | What to do |
|---|---|---|
| Before the last step | `repositories.restoring`, its `.lock`, on SQLite `altitude.db.restoring`, and maybe the list of what was left out. The server is empty | Run the same command again, which deletes them first |
| Between the files and the database | A whole `repositories`, and an empty database, on SQLite beside `altitude.db.restoring` | The command refuses, and says so. Move `repositories` out of the Data directory, and run it again |
| After the database | The restored server | Start it |

In the first two a server that is started shows Setup, never the Libraries. It is then no longer empty, so a restore refuses
it. If the connection to PostgreSQL is lost during the commit, and it cannot be seen afterwards that the database is empty, the
message says that the restore may be complete, and how to tell.

### What differs on the restored server

The original server may still run, on this computer or another, and its directories may be reachable from both. The
restore makes these changes whichever copy of the database it loaded (`adapt`, `markWithoutPreview`).

| What | Why |
|---|---|
| The Watch folders are paused, with a reason on their cards. One that was paused before keeps its own reason, or none | They would import, and delete, the files that the original server waits for |
| The backup schedule is off, `is_restored` is set, and there is no last run | The destination is the original server's (**The marker**). The Backup was made during a run, which would look cut off |
| No Edit counts as rendered (`asset_edit.rendered_version`) | An edited image may be newer than the database, or gone since. The start renders each again |
| The assets marked as waiting for a Preview (`asset.needs_preview`) are those whose original is among the restored files, but whose unedited Preview, or a raw file's Camera picture, is not | The start makes these images (`PreviewService`). The files decide, not `left_out_previews`, so a damaged one is made again too. An original that `--skip-damaged` left out counts as restored, as an Admin may copy it back |
| It has no sessions (`account_session`) | A logout on the original server would not end the session on this one |
| It has no server ID (`system.server_id`), so its start makes a new one | The original server may still use the files of the Libraries on Object stores (**Which server uses a Library's files**, [runtime.md](runtime.md)) |

The rest is as it was:

- **External folders** need nothing, as nothing is written to their directories. One whose directory is not there is
  unavailable, and its assets stay.
- **Assets marked for purging** are purged by the start, and Imports that were under way are closed, as after any stop.
  The files that such an Import has on an Object store stay there (`PurgeService.pruneDanglingAssets`), unless the
  server had taken the Library over by then: the original server may have completed it since, and they may be the only copy.
- **Logins**: the accounts and their passwords are the same. The key of signed content URLs is stored, so a link that the
  original server signed opens on both until it expires.
