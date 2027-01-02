# Import: the pipeline, uploads, Videos and stored content

What the code cannot show. Terms are in `CONTEXT.md`.

## Do

- **Never move, write or delete a file by `AssetWithData.path`.** Use `ownFile`: a file of an External folder is the
  user's only original.
- **Have `PurgeService.discardImport` undo whatever a stage writes** before the completion, or the file cannot be sent
  again.
- **Put nothing that can fail after `MarkAsCompleteFlow`**: a drop there undoes nothing.
- **Give `app.importParallelism` only to a stage that uses no database.** Each new database stage adds a connection to
  the six in `TransactionManager.postgresPool`.
- **Release a decoded image inside the stage that decodes it**: `ImportParallelism` budgets one per thread. Put no file's
  bytes on an element.
- **What an import newly reads off a file, a refresh reads too**: add the stage to `RefreshPipelineService` and
  `ChangeVersionFlow`, and the column to `AssetDao.writeOfFile`.
- **Never block an import dispatcher thread** on a queue or an Object store: all Libraries' scans and stages share it.
- **Settle every file added to an Import**, also one that never reaches the pipeline, or the Import stays in progress.
- **Once a file is recorded, answer its upload with a 200**, also a failed one. After a 5xx the page sends it again, and
  the history holds it twice.
- **An Import file's reason is shown as stored.** Use an exception's message only if it is a fixed text of ours: others
  can hold a path or SQL.

## The order of the stages

- A stage that reads the file goes before `FileStoreFlow`, which takes the staged file away from `path`.
- A costly stage goes after `IndexFlow`, whose row claims the content: a concurrent copy fails there.
- `SettleImportFileFlow` stays after `DiscardDroppedFlow`: a file shown as failed can then be sent again, and the copy
  that a duplicate matched has completed or is gone.
- Every stage keeps the order of the files (`mapAsync`, never unordered): matching Faces and settling duplicates rely on
  it.

Tell a file's type by content alone. A name as a hint would type an External folder's file differently from an upload of
the same bytes. Keep `RawFile.detect` before Tika, which takes some raw files for TIFFs and would import their
thumbnails as the photos.

## The queues

- End a queue with `stop()`, which drops what it holds, only if the next start finds those elements again.
- A failed stream reports none of what it held. If its elements are counted, pass a `whenFailed` that ends their tasks,
  and take the number that `offerAll` answers off the count.

## Failures

- **Throw to drop an asset, and log nothing**: `PipelineUtils.guarded` does.
- **Report a failed read as an `UnreadableFileException`**, which a scan tries again. "Undecodable" and "unsupported" are
  final for a scanned file until it changes.
- **Let a `DuplicateException` out of a stage only for content the Library has**: it settles the file as a copy, which a
  Watch folder may then delete. Turn any other into its own cause.
- **Give a new cause its row in `DropCause.of`**, or it counts against the file.
- A failed measurement is no drop, so every reader of a measurement handles NULL. An unreadable file or a closed embedder
  does drop the asset, as nothing measures it later.

## An Object store that is out

`FileStores.retrying` redoes a stage's work from its start, so it must store the same files under the same names.

- **Delete nothing between two tries**: the Object store may carry out the delete after the next try has stored the file
  again. Clean up in the stage's `discard`, which runs once, after the last try.

## Refresh of an External asset

Before the completion, write nothing but the new content's Previews and Camera picture: a drop undoes only these. Put no
stage that undoes an import into this flow, as the asset is live.

## Uploads

- **An upload has no size limit.** Stream it to a file, never into memory.
- `close` does not ask for Organize, so that an account that lost it can still end its Import.
- Put a new reason that fails a file whatever it holds in `ImportService.failedOnArrival`, which is asked before the body
  is read.

## Sorted on arrival

- **Create no folder before the first asset in or below it completes**: one whose files are all duplicates or unsupported
  must never appear.
- **The completion decides on the destination**, under `FolderService.lockTree`. Earlier checks only spare work.
- Never derive a recycled folder's `name_key` from its `name`: one that moved aside for another folder has a key made of
  its ID.
- Never sort files under another name to get around an External folder's name: they fail.

## Import history and the status feed

- **A new kind of change to an Import must raise `Import.progress`**, or it is never pushed. Commits may be told out of
  order, so `ImportStatusWsActor` drops a state no further along than its own.
- That actor has no request context: pass all that it renders as parameters.

## Video

Never tell a Video by `duration_ms`, which an animated GIF has too.

**Dates and places.** `CaptureDateResolver` and `GeoLocationResolver` read only `extracted_metadata` and the file name,
so that they can run again without the file: add a new source to the extraction. metadata-extractor spells a container's
creation time in the JVM's zone: read it with `WallClockParser.parseUtcInstant`.

## Serving

- **Every URL of an asset's original, Preview or Camera picture carries its `file_key` (`?c=`)**, by `Urls.Content` or
  `content-urls.js`. Without it, a stored asset shows its imported file instead of its latest version, and an External
  asset's image is cached for good and goes stale.
- Use `immutable` only for a URL whose bytes never change. A stored file's never do, with or without a key. An External
  original's do, whatever its key.
- Never put a request's key into a stored file's name: `AssetService.fileOf` finds the version that has it.
- Whoever may not see older versions (`maySeeOlderVersions`) gets the same 404 for them as for an unknown key. A signed
  request is one of these, as the signature does not cover the key.
- An External original's `ETag` is the checksum of what the file holds now, not the asset's. A file touched since the
  last scan has none, so that a player never joins parts of two contents.
- Check access before you ask the store, or a 503 tells whoever may not see the item that it exists.
- A new body that is read while it is sent must send its headers when a read fails, as `RangeStreaming` does, or the
  browser keeps half a photo as if whole.

## Versions of an image

An image that changes under its asset's ID has a name per version (`AssetImage`), and the asset's row says which is
current. An original and the images made of it have one `file_key` in their names (`Asset.keySuffix`), and none if the
file was imported into Storage. For a new version, in this order:

1. **Write it before the transaction**, beside the current one.
2. **Commit the row.** If that fails, delete the new one through `AssetService.discardImages`: a commit may succeed though
   its answer is lost.
3. **Delete the old version by its name after the commit.** Never delete all but the current: another may be written for a
   commit still to come. Only `VersionService` does, as it lets nothing else write an asset's files meanwhile.

- **A deleted name must not become current again under the delete.** A file key can come back (a file put back as it was),
  so only one refresh of an asset at a time writes and deletes (`FilesInFlight`).
- Read an asset's images through `AssetService.getKeyedImage`: an External asset's may be replaced between reading the row
  and the file.
- Keep the asset's ID first in a stored name: a purge takes every file whose name begins with it.

### Versions of a stored asset

`VersionService` alone changes the latest version. It runs the new file through the stages of a refresh, with a completion of
its own.

- **One change of an asset at a time, the delete of its unused files included** (`inTurn`): a content can come back while its
  file is being deleted. Whatever else writes files under an asset's keys takes this turn too, as `PreviewService` does.
- **Render an Edit inside the turn** (`addEdit`), so that a second Done is refused at once, and not after its render.
- **Name the version that a person saw by number and file key** (`SeenVersion`): a number is taken again after a delete.
- **Ask `requireAddable` before you read an upload's body.** It takes no turn, or a client that stalls would keep the asset
  from every other change. So `addUpload` asks all of it again once the file is there.
- `asset.needs_cleanup` is set before the first file is written, and cleared once every file that no version uses is gone. So
  a crash, a failed delete or a backup's hold leaves a mark, and the next start, the daily tasks or the return of the Object
  store delete what is left.
- Versions can share a file, so ask `asset_version` whether one still uses it. An External asset has none there, so every
  keyed file of its counts as used: a refresh may have written it before its commit.
- Each version keeps the file name that the asset had with it, and brings it back when it is made latest again or shown after a
  delete. So the latest version always has the asset's name, and a rename (`AssetService.rename`) renames every version. An
  extension comes from the type (`Asset.fileNameOf`) for a new file alone, and for versions of other types in a rename.
- A Date Taken or coordinates that a version filled in are the asset's own from then on, and stay when it is deleted.
- The camera details of a new latest version's file replace all that the asset had, also those the file lacks. Only if the
  file names none does the asset keep them, as they can come from an accepted Duplicate set.

## Signed URLs

Nothing issues one yet. The signature covers path and expiry alone, so **nothing that decides access may be another
parameter**. Derive a key from `system.signing_key` for each new use, as `UndoSigner` does, so that no signature passes
for another kind's.
