# Backup

How a backup runs, and what a Backup holds. The terms are in [CONTEXT.md](../CONTEXT.md). The connection that the database
is copied on is in [database.md](database.md) (**Connections and transactions**). Why the files match the database is in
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
- **Delete by name only what the table below names**, and follow no symbolic link. The destination may hold a person's own
  files.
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

1. records its start in the `backup` table,
2. checks the marker,
3. holds the purge queue, reads which originals must exist, and writes the Backup,
4. records its outcome, still within the hold, whose end first deletes the files that waited,
5. lets the purge queue go, and deletes the old Backups.

No other run starts before the last of these, and the success shows from the fourth. Whatever is thrown is recorded as a
failure, with words for the page, and the log has the cause.

- **The originals that must exist** are those of the completed assets of every Library on This server, the Trash included,
  but for External assets and those marked for purging (`AssetDao.getOriginals`). One is missing if it is gone, cannot be
  read, or has another size than was imported (`asset.size_bytes`), as after a power cut. A run that misses some succeeds,
  and the log names a few of them.
- **A run fails if every original is missing**, or if the Data directory has no `repositories` though there is a Library on
  This server: a disk is then likely not connected, as adding such a Library makes that directory.
- **A Library on an Object store** has its rows in a Backup and none of its files, which the bucket has. The Backup page names
  these Libraries, and so does the log of a Server restore.
- **Two numbers tell of missing originals.** `missing_files`, in the table and on the pages, counts those missing on the disk.
  `lacked_originals`, in `backup.json`, counts those that the Backup does not hold whole either, which retention goes by.
- **What the pages show is in memory** (`BackupService.status`), as the row has lost the last outcome once another run starts,
  and may lack one that the database refused. It has the run under way, the last run that ended, and why an Admin's attention
  is needed, if it is (`Attention`), which the nav's mark tells of (**Nav**, [ui/pages.md](ui/pages.md)).
- **A run is stalled** once it has read and written nothing for an hour, as with a drive that does not answer. It goes on, and
  no other starts, until it ends or the server stops. SQLite's own copy into staging does not show as reading or writing, but
  takes minutes at most.
- **The run is a Background task of the server**, which Admins see in the footer (**A backup**, [progress.md](progress.md)).
- **A stop of the server** waits only seconds for the run (**Shutdown**, [runtime.md](runtime.md)), which may hang on a
  drive that does not answer, then records the failure itself. If the run goes on after that, it records nothing. A run
  whose outcome was never recorded is marked failed by the next start (`startup`).

### The schedule

`BackupState.nextRun` works out the next scheduled backup, and `BackupService.tick` starts it once it is due. The actor
system's scheduler calls `tick` once a minute, from a minute after the app is served until the stop (**Startup**,
[runtime.md](runtime.md)). Each tick reads the row, so a save takes effect at the next one.

- **The next backup is at the first scheduled moment after the latest of three**: the schedule's save, and the start and the
  end of the last run. So however many were missed, one backup runs soon after the start, and a failure waits for the next
  scheduled time. A stored time that is in the future, as after the clock was set back, does not count. If all are, the
  next backup is at the first scheduled moment after the first tick that finds them so.
- **A backup that falls due while another runs is skipped**, and the log says so once. The service remembers up to when it has
  dealt with the schedule, since the row tells neither of a skipped backup nor of a run that the database refused to record.
- **The schedule is a time of day in the server's zone.** A clock change neither drops a backup nor doubles it. A time in the
  hour that is skipped comes later by as much as the clock is put forward, and one in the hour that is repeated comes the
  first time.

### What an Admin enters

`BackupService.save` takes what the form holds (`BackupSpec`), and names every refused field at once (`BackupForm`). The
weekday and the time may be missing where the schedule has no use for them, and then stay as they were.

- **The destination** is a directory that is there, that the server can list and write to, and that overlaps neither the app's
  own directories nor a Watch folder or External folder of any Library, one deleted but not purged yet included. A Watch
  folder that deletes would lose the Backups, one inside the destination would import them, and nothing writes to an External
  folder's directory.
- **It is one of the app's own directories from then on**, so no Watch folder or External folder is added over it, and one that
  comes to overlap it is not scanned (**The app's own directories**, [watch-folders.md](watch-folders.md)).
- **Turning the schedule off always works.** If the schedule was on and the destination is unchanged, that save neither checks
  the destination nor writes its marker, as the drive may be gone. The other fields are still checked. Every other save does
  both, the first one after a Server restore included, which has turned the schedule off.
- **No transaction waits for the destination.** `DestinationCheck` makes every call to it, waits for a drive that hangs only
  `DESTINATION_LIMIT`, and is done before the save's transaction. That takes the paths' turn (`lockPaths`), as an add of a Watch
  folder or an External folder does, and if one was added since the check, the save checks again. A marker that the save wrote
  is deleted if the save then stores nothing, so saves take turns. One may still be left in a refused directory, by a write that
  ends after its time ran out, or by a crash. After a first save it has an ID that the next start does not know, so the directory
  is then refused as another server's until that marker is deleted.
- **A backup under way goes on as it started**, with the destination, the format, the contents and the number to keep of its
  start. So its retention never reaches a new destination, and its end writes only the columns of the last run.

### The marker

`altitude-backups.json` in the destination has the ID of the server that owns it, which `BackupService.save` writes if there
is none. A backup fails if the file is gone, cannot be read or names another server. A save refuses the last two, and never
replaces a marker that is there: the retention of each server would delete the Backups of the other. The refusal says to choose
another directory, or to delete the marker if the other server is no longer in use.

This ID (`backup.marker_id`) is not the one that names the server in the buckets of Object stores (`system.server_id`).

A restored server has the marker's ID and the destination of the original one, which may still run. So `start` refuses until an
Admin has saved the Backup page (`Start.Restored`), and that save gives the restored server an ID of its own. The original's
directory is then refused as any other server's is, until its marker is deleted.

### What the page lists

`BackupService.backupsIn` answers the complete Backups of a directory with their manifests, or why they cannot be listed.

- **`DESTINATION_LIMIT` is for each Backup, not for all**, so a slow drive with hundreds of them is read to the end, and one that
  hangs is not waited for.
- **A Backup whose manifest cannot be read** is listed without one.
- **The size** is that of the files that the Backup holds (`bytes`). An Incremental backup shares them with others, so it is not
  what it takes up.
- **A destination on the same disk as the Data directory** is allowed, with a warning if both are on one device. That does not
  tell that two partitions, or two volumes, are on one disk. In a container, a directory mounted from the host's same file
  system has the same device, but not under Docker Desktop.

## The database copy

`DatabaseCopy.staged` copies the database into staging, as of one moment, while writers go on. From there it goes to the
destination, so a slow one never holds the snapshot open, which on PostgreSQL would hold back vacuum.

On SQLite `database.zip` has one entry, `altitude.db`, a database file that `VACUUM INTO` wrote.

On PostgreSQL it has, in this order:

| Entry | What it holds |
|---|---|
| `schema.sql` | The `all.sql` of the build that made the copy, which also seeds some tables |
| `<table>.copy`, for each table, empty ones too | On the first line the target of a `COPY`, such as `system (id, version)`, quoted where needed. Then the rows in `COPY`'s text format, as `COPY <target> FROM STDIN` reads them |
| `sequences.sql` | A `setval` for each sequence that has been used. It can be empty |

- The tables are in the order of their names, not of their references.
- Generated columns are left out, since PostgreSQL computes them again, and so is `_core`, which never has a row.
- A sequence is no part of a snapshot. Its value is read after the rows, so it is never behind them.

### The JSON copy

If an Admin includes it (`backup.includes_json_copy`), the Backup also has `database-json.zip`, from which a server on the
other engine is restored, and which scripts can read. `JsonCopy` writes and loads it. It is of the same moment as
`database.zip`: on PostgreSQL both are read in one snapshot, and on SQLite it is made from the file that `VACUUM INTO` wrote.
It has, in this order:

| Entry | What it holds |
|---|---|
| `schema/postgres.sql`, `schema/sqlite.sql` | The `all.sql` of each engine, of the build that made the copy |
| `<table>.jsonl`, for each table, empty ones too | A row on each line, as a JSON object with every column by its name, a NULL as null |
| `counters.json` | The last number that each sequence gave, by its name, or null if it gave none |

The type of a column decides the form of its values, which is the same from both engines:

| Value | In the JSON |
|---|---|
| A flag | `true` or `false` |
| A number | A number. A decimal is in plain notation without trailing zeros, such as `0.00001`: PostgreSQL would keep the zeros, and SQLite would write an exponent. An infinity in a column of fractions is the string `Infinity` or `-Infinity`, as JSON has no such number |
| A time | A string such as `2026-12-24 03:00:00.1234`, as SQLite stores it (`SqliteOverrides.DATETIME_FORMATTER`). It has no zone: capture times are the camera's, all others are UTC |
| A day | A string such as `2026-12-24`, as SQLite stores it. The year has four digits |
| A vector | Base64 of its float32 values, little-endian |
| Bytes | Base64 |
| Text, and JSON too, as SQLite's catalog does not tell it from text | A string |

- **What a database makes by itself is left out**: generated columns, SQLite's own tables and full-text index, and a key that
  SQLite numbers, such as `search_document.id`. A SQLite table that has nothing but such a key stands for the sequence of its
  name (`person_label`).
- **A column of a type without a form fails the backup**, and so does a value that the other engine could not load: one that
  does not fit its form, such as a 2 in a flag or a February 30, which SQLite would store, a NaN, or an infinity in a decimal.
  The message names the column. So it shows while the original server is still there, not at the restore.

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
| `database-json.zip` | The JSON copy, above, if an Admin includes it |
| `files.gz` | A line of JSON for each of the Libraries' files: `path`, `size`, `modified_at`, `sha256` and `stored_at` |
| `backup.json` | The format version, the engine, the schema version, the time, the numbers of files, bytes, lacked originals and left-out Previews, and the SHA-256 of each zip and of `files.gz`. That of the JSON copy is null if there is none |
| `repositories/<path>` | In an Archive backup alone, the files themselves, not compressed again |

- `path` is relative to the data directory's `repositories`, `stored_at` to the Backup itself. In an Incremental backup
  that is `../files/<xx>/<sha256>`, so one path through the code finds a file in either format.
- The store is walked once the database is copied: of each Library the directories `files`, `preview`, `display` and `faces`,
  and in those the ones named by the start of an ID. A new kind of file joins `BackupWriter.STORE_DIRECTORIES`. Symbolic
  links are followed. The files whose names end in `.tmp`, which an image is written to first, and whatever is no regular
  file, are left out.
- **A file that is gone** by the time it is copied is left out. So is **one that cannot be read**, with a WARN that has its
  path. **A directory that cannot be listed** fails the backup, as too much could be missing.
- **A file that changes while it is read** is kept as it was read. Its line has the size that was read and the modified
  time from before, so the next Incremental backup sees another file and reads it again.
- **An original of the wrong size** is copied and listed as it is, unless an earlier Backup has it whole.
- **Lacked originals** are counted, not listed.
- **An Admin can leave out Previews**, and nothing else. The run then passes over the Previews of each asset whose original it
  has stored with the SHA-256 that was imported (`asset.checksum`), the edited one too, as the restored server makes both
  again. All others are in the Backup: those of External assets, and those of originals that are missing or damaged, even if an
  earlier Backup has these whole. An original that is damaged but has the right size counts as damaged here alone, not among
  the missing or the lacked ones.
  `left_out_previews` counts the files left out. The progress and the check of the space count them as files to copy, as which
  ones they are is known only during the copy.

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

- The disk of staging must have room for the database at its full size, or for twice that with a JSON copy, whose zip is
  smaller than the database.
- The destination must have room for what staging got, the JSON copy included. SQLite's file is not yet compressed there.
- Once the copies are written, the destination must have room for the files. An Incremental backup counts only those
  that it cannot take over. If they do not fit, it leaves out those with the size of a shared file too: a failed run may
  have copied them.
- For a Server restore, the Data directory must have room for the files and, on SQLite, for the database. If that
  is loaded from a JSON copy, it needs twice the size of the unzipped JSON, as the indexes add to it.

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

## The Server restore

`ServerRestore(config, path, skipDamaged).run()` loads a Backup into an empty server, from the loaded config alone: it runs in
place of the server, before an `Altitude` is built. In this order it:

1. refuses a server that is not empty: one whose database has tables, or on SQLite has a file, or whose `repositories` has
   anything in it, or is a link or a mount, as the restore puts a folder of its own there,
2. refuses a path that leads to no complete Backup, and one that this build or this server cannot take: a newer format or
   schema version, or the other database engine with no JSON copy,
3. compares `files.gz` and the copy of the database that it uses with their SHA-256, then finds out what would else fail only
   after hours of copying (below),
4. copies the files into `repositories.restoring`, and compares each with its SHA-256. They keep their modified times,
5. loads the database, compares its schema version with the one in `backup.json`, and changes what is to differ (below),
6. renames `repositories.restoring` to `repositories`, then puts the database in its place.

- **The JSON copy is used only if the Backup is of the other engine**, as `backup.json` tells. The copy that is not
  used is not read at all, so damage to it does no harm.
- **The checks before the copy** are made under the lock, and leave nothing behind. An empty `repositories` is deleted and made
  again, as nothing else tells of every mount. On PostgreSQL the Backup's script is run and rolled back, which finds a missing
  right and the functions that stay where only the tables of a database were dropped. Before it the pgvector extension is
  created, which only a superuser can do, so a refusal there says what to run. Then what a
  cut-off restore left is deleted, and only after it the free space is checked (**Space**).
- **The two engines differ in the last step.** SQLite's database is a file beside its place, `altitude.db.restoring`, that is
  renamed. PostgreSQL's is loaded in one transaction, whose commit is the last step. The space for it is not checked, as it is
  on a disk that cannot be asked.
- **On PostgreSQL** the script of the Backup makes the schema, all tables are emptied of its seeds, and the foreign keys and
  the vector indexes are dropped for the load and made again after it, with more memory than PostgreSQL gives by default. An
  extension's own tables are left alone.
- **A JSON copy must have exactly the tables and columns that its script makes.** A refusal names the entry, such as
  `setting.jsonl`, and the column of a value that cannot be read. NaN is refused too, as SQLite would store it as NULL. On
  SQLite the foreign keys are checked once all rows are in.
- **No message of a failed load holds a row.** The detail of a PostgreSQL error can quote one, with a password hash, so the
  connection leaves it out (`TransactionManager.withLoading`).
- **A Backup of an older schema version** is loaded as it is, from a JSON copy too, as that has the script of its own build.
  The first start treats it as any other database that is behind (**Startup**, [runtime.md](runtime.md)).
- **A line of `files.gz` is refused** if its path leaves the store or was there before, or if its file is stored anywhere but
  where a backup puts it. So an Archive backup that was unpacked into a directory restores too.
- **One damaged file refuses the whole restore**, unless `--skip-damaged` is given (below). The copy ends there, but the rest is
  still checked, so the message can tell what the option would cost: how many originals and how many other files are damaged,
  the first few by path, and the Backups beside this one that share none of them. The next run starts the copy over. Nothing
  looks for damaged files on the backup disk before a restore does.
- **A link to a Backup** is followed first, as an Incremental backup has its files beside itself, not beside the link.
- **A Backup that lacks originals can be restored.** The log has their number at the end, as a WARN.
- **A file that cannot be read** is read once more after a wait (`READ_AGAIN_AFTER`), as a drive may drop out for a moment.
  Only then does it count as damaged. One that is read and has another SHA-256 is damaged at once.
- **One restore at a time.** From those checks on it holds `repositories.restoring.lock` locked, and a second one is
  refused, as it would delete what the first has copied.

### Leaving out damaged files

With `--skip-damaged` a Library's file that is damaged, missing or unreadable in the Backup is left out, no part of it is
put in place, and the restore goes on. All else still refuses, a damaged `files.gz`, `backup.json` or copy of the database
included, and so does a failure to write to the Data directory.

- **`server-restore-left-out.txt`**, at the top of the Data directory, lists what was left out: each original by its file
  name, its Library, its asset ID and its path, any other file by its path. It is written before the database is in place,
  so a cut-off cannot lose it. It does not make a server count as used, no backup copies it, and the next restore deletes it
  before it copies.
- **The log ends with a WARN** that has the number of originals, the number of other files, and the path of the list.
- **An original that is left out** keeps its asset, which cannot be opened. The next backup counts it as missing, and the mark
  shows (**A run**). Of an asset that was being imported or purged it is listed with the other files, as no backup expects it.
- **An edited image or a Preview** is made again by the start, if the original is there. A face image, or the Preview of an
  External asset, shows as missing.
- **A Backup that is gone is not a damaged one.** A drive that is disconnected midway would have every file after that left out.
  So `backup.json` is read again at each damaged file, and the restore fails if it cannot be. It also fails after
  many unreadable files in a row (`UNREADABLE_IN_A_ROW`), and if no original could be restored, or no file at all.
- **To put a photo back** that a person still has, copy the unchanged file to the path that the list gives, before the first
  start. The asset then has all it had, in the Trash too. If the file is copied later, the next start makes a missing Preview,
  but the Edit stays unrendered until it is changed. An import does not do it: it is refused as a duplicate of a live asset, and
  a Watch folder that deletes would delete the file. With the asset in the Trash it makes a new one, without the albums, the
  Edit and the people, that keeps the old one there.

### The command

`App.main` runs a Server restore for `--restore <path>`, with the config that the server would start with. `--skip-damaged` can
come before or after it. The log has the progress, and at the end the outcome.

- **It ends with status 0** once the server can be started, else with 1. The log has the reason in one line. If another
  error caused it, that error's stack trace follows, as it does for a start that fails.
- **A relative path** is resolved against the directory that the command runs in, where one in the config is resolved against
  the jar's folder. In a container that is a directory of the container. The log names the full path.
- **A path that starts with `~`** is refused. A shell does not expand it inside quotes. `./~name` works, for a name that starts so.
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
restore makes these changes whichever copy of the database it loaded.

| What | Why |
|---|---|
| The Watch folders are paused, with a reason on their cards. One that was paused before keeps its own reason, or none | They would import, and delete, the files that the original server waits for |
| The backup schedule is off, `is_restored` is set, and there is no last run | The destination is the original server's (**The marker**). The Backup was made during a run, which would look cut off |
| No Edit counts as rendered (`asset_edit.rendered_version`) | An edited image may be newer than the database, or gone since. The start renders each again |
| The assets marked as waiting for a Preview (`asset.needs_preview`) are those with an original and no unedited Preview among the restored files | The start makes these Previews (`PreviewService`), and an edited asset stays marked until its Edit is rendered too. The files decide, not `left_out_previews`, so a damaged Preview is made again too. An original that `--skip-damaged` left out counts as restored, as an Admin may copy it back |
| It has no sessions (`account_session`), so everyone logs in again | A logout on the original server would not end the session on this one |
| It has no server ID (`system.server_id`), so its start makes a new one | The marker of a Library on an Object store names the original server, which may still use the files. So the Library is Unreachable until an Admin has the restored server take it over (**Which server uses a Library's files**, [runtime.md](runtime.md)) |

The rest is as it was:

- **External folders** need nothing, as nothing is written to their directories. One whose directory is not there is
  unavailable, and its assets stay (**Do**, [external-folders.md](external-folders.md)).
- **Assets marked for purging** are purged by the start, and Imports that were under way are closed, as after any stop.
  The files that such an Import has on an Object store stay there (`PurgeService.pruneDanglingAssets`), unless the
  server had taken the Library over by then, as the original server may have completed it since, and they may be the
  only copy.
- **Logins**: the accounts and their passwords are the same. The key of signed content URLs is stored, so a link that the
  original server signed opens on both until it expires.
