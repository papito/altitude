# Backup

Only what the code (`altitude/src/altitude/core/service/backup/`) does not show: why it is so, and which order matters.

## Do

- **Keep what is in `database.zip` and `database-json.zip`, its order and its value forms.** Backups already on disks have
  this form, and a Server restore reads them as streams.
- **The restored server must do nothing to what the original may still use**: Watch folders, destination, buckets. Switch
  off in `ServerRestore.adapt` whatever a new feature does by itself outside the Data directory.
- **Add a new kind of stored file to `BackupWriter.STORE_DIRECTORIES`**, or Backups silently lack it. Keep `FILES` first:
  leaving out Previews needs the originals stored before them.
- **Show no path but the destination's in an error on the page.** The log has the others.

## A run

- Record the start before reading the marker: a hung drive can block that read for good.
- Write nothing to the destination before `BackupMarker.check`: with the drive unplugged, its directory may still be
  there, on another disk.
- To miss no stop, `BackupWriter.stop` sets its flag before `endSnapshots`, and `DatabaseCopy.staged` calls `carryOn`
  inside `withSnapshot`. Tell a stop from a failure by the flag, as the exception varies.
- The database is staged in the Data directory first, as a slow drive would hold the snapshot open, which on PostgreSQL
  holds back vacuum.
- Read a sequence after the rows. It is not part of a snapshot, and must not be behind them.
- Copy the database before walking the store, or it can have rows whose files the walk missed.
- A file that changes while it is read keeps its earlier modified time, so that the next Incremental backup reads it again.
- `backup.json` vouches for all other files: write it last, and delete and flush it first. A crash then leaves an
  unfinished Backup, not a complete one with files missing.
- An Archive backup may have an entry that `files.gz` does not list: half of a file whose read failed.
- **The JSON copy** fails the backup on a value that the other engine could not load. This is on purpose: the original
  server is still there to fix it.

## Saving the Backup page

- The marker has `backup.marker_id`, not `system.server_id`, which names the server in Object store buckets.
- Saves are `synchronized`, as one that stores nothing deletes the marker it wrote.
- Turning the schedule off skips the check of the destination, as its drive may be gone for good.

## The Server restore

- Check before the file copy whatever would fail after it: the copy can take hours.
- Put the database in place last. A server with its database and without its files looks complete.
- Delete what a cut-off restore left before checking free space, as it may have filled the disk.

### What differs on the restored server

- Watch folders are paused: they would import, and delete, files that the original waits for.
- The last run is cleared: the copy was made during it, so it would look cut off.
- Sessions are deleted, as a logout on the original would not end them here.
- No Edit counts as rendered, as an edited image may be newer than the database, or gone.
- `asset.needs_preview` goes by the restored files of all versions. An original that `--skip-damaged` left out counts as
  restored, so that one copied back before the first start gets its images.
