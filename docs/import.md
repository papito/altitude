# Import: the pipeline, uploads, Videos and stored content

## Do

The file and the stages:

- **Never move, write or delete a file by `AssetWithData.path`.** Use `ownFile`, which is empty for a file of an External
  folder: that is the user's only original.
- **Have `PurgeService.discardImport` undo whatever a stage writes** before the completion, rows and files, so the same
  file can be sent again at once.
- **Put nothing that can fail after `MarkAsCompleteFlow`.** A drop there undoes nothing, and a Watch folder counts it as
  a failed attempt.
- **Build a stage with `PipelineUtils.stage`, or `storingStage` if it stores files.** Both keep the order of the files,
  which matching Faces and settling duplicates rely on. A stage's work may run more than once for one asset
  (**Failures**, **An Object store that is out**).
- **Give `app.importParallelism` only to a stage that uses files and no database.** A database stage takes one asset at a
  time, and a new one adds a connection to the six in `TransactionManager.postgresPool`.
- **Release a decoded image inside the stage that decodes it**, and put none on the element: `util/ImportParallelism`
  budgets one image per import thread.
- **What an import newly reads off a file, a refresh reads too.** Add the stage to `RefreshPipelineService` and the
  column to `AssetDao.setOfFile`.
- **Never block an import dispatcher thread on a queue or on an Object store that may come back.** Every Library's scans
  run on it, and the stages need its threads. Chain the offers (`ScanRun.offerAll`, `QueuedPipeline.offerAll`).

Failures:

- **Throw to drop an asset.** Catch a failure only to report it as another cause, and log nothing: the guard does.
- **Report a failed read as an `UnreadableFileException`**, which a scan tries again. An `ImageException`, a
  `VideoException` or an `UnsupportedMediaTypeException` is final for a scanned file until it changes.
- **Let a `DuplicateException` out of a stage only for content the Library has**, as it settles the file as a copy. Turn
  any other into its own cause, as `RecognizeFacesFlow` and `IntakeService.sortInto` do.
- **Judge a cause only in `DropCause.of`**, by class or message. Give a new cause its row there, or it counts against the
  file.

Import records:

- **Write `import` and `import_file` through `ImportService` alone.** Settle every added file, at once if it never
  reaches the pipeline, or its Import stays in progress.
- **Once a file is recorded, answer its upload with a 200 and its outcome**, also a failed one: after a 5xx the page
  sends it again, and the history holds it twice.
- **A reason is shown as stored**: sentence case, no full stop, and an exception's message only if it is a fixed text of
  ours (others can hold a path or SQL).
- **Log an Import's names and paths through `Util.printable`**: they come from a client or a disk.

Content:

- **Build URLs with `Urls.Content`**: `original`, `preview`, and `shown` for the image or Video in full, as no browser
  draws a Raw original. `common/content-urls.js` builds a Preview's URL in the client: hand it the content key.
- **Send stored content through `ContentViewController.withContentHeaders`.** An original is a user's upload on the app's
  origin, and `nosniff` with the sandbox keeps it from acting as the user. Use `immutable` only for a URL whose bytes
  never change.

## Import Pipeline

### The stages

`ImportPipelineService.combinedFlow` has the order. When you add or move a stage:

- A stage that reads the file goes before `FileStoreFlow`, which renames or uploads the staged file away from `path`.
- A costly stage goes after `IndexFlow`: its row claims the content, so a concurrent copy fails there.
- `SettleImportFileFlow` stays after `DiscardDroppedFlow`, so that a file shown as failed can be sent again, and the copy
  that a duplicate matched has completed or is gone.

`DiscardDroppedFlow` and `SettleImportFileFlow` run outside the guard and swallow what they throw, at ERROR, so the drop
keeps its cause. The next start repairs what they leave (**Startup**, `docs/runtime.md`). The completion also settles the
Import file (**The one exception**, `docs/concurrency.md`).

### Whose the file is

- A file of an External folder is read where it is, with no copy. Any other is the app's copy in `staging/` of the Data
  directory.
- Never put a file's bytes on an element. `AssetWithData.bytes` is for images alone, as a Video would fill the heap. For
  a raw asset it is the Camera picture.
- Tell a file's type by content alone (`MetadataExtractionService.detectAssetType`): a name as a hint would type an
  External folder's file differently from an upload of the same bytes. Keep `RawFile.detect` before Tika, which takes
  some raw files for TIFFs and would import their thumbnails as the photos.

### The queues

The import, refresh and purge queues are each a `QueuedPipeline`; edit renders and Previews use one through a
`RenderQueue` (**The render queue**, `docs/image-edits.md`). For a new queue:

- Offer many elements through `offerAll`, and take the number it answers (left unqueued) off any count (**A tally**,
  `docs/progress.md`).
- End it with `shutdown()`, which drains it. Use `stop()`, which drops the buffer, only if the next start finds the
  elements again. Place it in `Altitude.cleanup` (**Shutdown**, `docs/runtime.md`).
- Let no failure past a stage's guard: the queue resumes, but that element is neither reported nor discarded.
- A failed stream loses what it held, reports none of it, and stays down until a restart. If its elements are counted,
  pass a `whenFailed` that ends their tasks as failed.

### Failures

`PipelineUtils.guarded`, the guard, turns whatever a stage throws into a drop.

- What a scan makes of each `DropCause.Kind`: **The states of a file** (`docs/watch-folders.md`), and **Do** and **A file
  that was rewritten** (`docs/external-folders.md`).
- An External folder's file can change while it is read, so the guard then reports any failure as a
  `FileChangedException`. "Undecodable" and "unsupported" are final verdicts, so such a file is read a second time first
  (`PipelineUtils.lookedAtTwice` to decode, `ExternalRun.readSurely` for the type).
- A failed measurement is no drop, so every reader of a measurement handles NULL. An unreadable file or an embedder
  closed by a stop does drop the asset, as nothing measures it later.

### An Object store that is out

A failed upload of an import or a refresh is retried for a minute (`FileStores.retrying`, through `storingStage`), then
the file fails with "Storage error", which counts no attempt. The minute is the Library's, not each file's.

- The stage's work is redone from its start, so it must store the same files under the same names. So Faces get their IDs
  at detection.
- **Delete nothing between two tries**: the Object store may carry out the delete after the next try has stored the file
  again. Give the stage a `discard`, which runs once, after the last try, for an asset it drops.
- No other Library may wait. Hold no import thread between tries, and keep the buffer ahead of each Library's import
  stages: without it, the one shared stream stops at the first file a Library has no room for.

### Refresh of an External asset

A rewritten External file goes through the stages that read it on its own queue (`RefreshPipelineService`). What the
asset keeps: **A file that was rewritten** (`docs/external-folders.md`).

- Before the completion, write nothing of the asset but the new content's Preview and Camera picture, beside the old: a
  drop undoes only these. Put no stage that undoes an import into this flow, as the asset is live.
- `ExternalAssetService.completeRefresh` writes all rows in one transaction, whose commit makes those images current
  (**Versions of an image**).
- A refresh is no file of an Import (`AssetWithData.refresh` marks it). Pass a dropped one on to `SettleRefreshFlow`
  (**A refresh**, `docs/progress.md`).

## Import records

A file is a `duplicate` only of an asset whose own import is complete. Where the copy it matched was dropped, it is
`failed` (`COPY_NOT_IN_LIBRARY`): the history never says that the Library has what it has not.

## Uploads

The Import page opens an Import, sends each file as its own request and closes it (`ImportController`; **Import page**,
`docs/ui/pages.md`).

- `js/import/upload-run.js` goes by the status. 200: done, never resent. 400 (bad or ignored path, empty file, nothing
  recorded): counted as failed, goes on. Another 4xx, or a 503 with an `error`: ends the upload. Another 5xx, or none:
  two more tries, then recorded through `…/failures`.
- An account sends files only into an upload it opened (`ImportService.ownUpload`). With a destination, Organize is asked
  again for every file, but not by `close`, so an account that lost it can still close its Import.
- A file bound to fail whatever it holds is recorded before its body is read (`failOnArrival`). Put a new such reason in
  `failedOnArrival`, which `upload` shares.
- `util/IgnoredFiles` is the one list of names never imported, for the page, uploads and scans.
- **An upload has no size limit.** Stream it to a file, never into memory.

## Sorted on arrival

An Import with a destination folder sorts each file as its import completes, out of Triage and in no Sequence. Without
one, files stay in Triage, or go to the root folder where Triage is off (**Triage turned off**, `docs/organizing.md`).

- **A folder is born with the first asset completed in or below it** (`FolderService.ensurePath`). Create none earlier:
  one whose files are all duplicates or unsupported must never appear.
- **The completion decides**, reading the destination under `FolderService.lockTree` (**Lock order**,
  `docs/concurrency.md`). Earlier checks only spare the work of a file bound to fail.
- A rename, a move and an External folder's top folder take a name that a recycled folder holds. That folder moves aside
  under a `name_key` made of its ID, so never derive a recycled folder's `name_key` from its `name`. It comes back under
  its own name, or as "name (2)" where a live folder has it by then (`restoreRecycled`).
- A recycled folder of an External folder is restored by its own scan alone, and moves aside for any other add or import.
- In an Import into the root folder, files below a folder that has an External folder's name fail, and the rest are
  imported. Never sort them under another name (`ImportService.externalInTheWay`).

## Import history and the status feed

Every holder of Import in a Library reads its whole Import history, whoever delivered each Import. Only the upload routes
are for an Import's own account.

- **A new kind of change to an Import must raise `Import.progress`**, or it is never pushed: `ImportStatusWsActor` drops
  a state no further along than the one it has, as commits may be told out of order.
- That actor has no request context, so what it renders takes all it shows as parameters.
- The history shows a destination's current path. Once the folder is deleted for good, `import.dest_path` keeps the last
  one (**Spent folders**, `docs/library-operations.md`).

## Video

- Never tell a Video by `duration_ms`, which an animated GIF has too: a Video's media type is `video`, and
  `Asset.isStillImage` tests for an image of one picture.
- `VideoService` gives sizes and Sampled frames upright, with the container's rotation applied.

**Dates and places.** `CaptureDateResolver` and `GeoLocationResolver` read only `extracted_metadata` and the file name,
so they can run again without the file: add a new source to the extraction. metadata-extractor spells a date it holds, as
a container's creation time, in the JVM's zone: read it with `WallClockParser.parseUtcInstant`, or the stored time
depends on the server's zone.

## Serving

`Cache-Control` of `ContentViewController`:

- `private`, a year, `immutable`: a Preview, a Camera picture, a Face's crop, a stored original, an edited image under
  its current `v`, and an External Preview or Camera picture under its content's key.
- `private, no-cache` with an `ETag`: an External original, whatever its key, as the file may be rewritten at any time.
- `no-store`: an External Preview or Camera picture under another key, an edited image under an earlier `v` (**Edited
  images and caching**, `docs/image-edits.md`), and a 400, 404 or 503, as a shared cache may keep a 404 that does not
  forbid it.

Rules for the route:

- A Camera picture has the original's access check.
- A file that cannot be reached is a 503, not a 404, which says the photo is gone. Check access before you ask the store,
  so only whoever may see the item gets it. A failure of the server's own disk stays a 500.
- Stream an original through `RangeStreaming`, never through the heap.
- **Cut a body that breaks off, never end it as if whole.** If no byte is sent yet, Undertow sets `Content-Length` to
  what it has, and the browser keeps half a photo. So `RangeStreaming` sends the headers as a read fails; a new body read
  while it is sent needs the same.

**The content key.** An External asset's content changes under one ID, so the URLs of its original, Camera picture and
unedited Preview carry `?c=` (`Asset.contentKey`).

- Whatever shows External assets hands the key on: a Preview or Camera picture asked for without it is cached for good
  and goes stale. Curation leaves it out, safe only because its sets hold no External asset.
- The `ETag` is the checksum of what the file holds now (`ExternalFolderService.contentOf`), not the asset's. A file
  touched since the last scan has none and is sent whole, so a player never joins parts of two contents.

### Versions of an image

An image that changes under its asset's ID has a name per version (`AssetImage`): edited images by revision, an External
asset's Preview and Camera picture by content key. The asset's row says which is current (`edit_rev`, `checksum`). For a
new version, in this order:

1. **Write it before the transaction** (`FileStoreService.addImage`), beside the current one.
2. **Commit the row.** If that fails, delete the new one through `AssetService.discardImages`, which keeps it if it is
   current after all: a commit may succeed though its answer is lost.
3. **Delete the old version by its name after the commit.** Never delete all but the current: another may be written for
   a commit still to come. A version replaced during a backup stays (**The hold**, `docs/library-operations.md`).

- **A deleted name must not become current again under the delete.** No two renders take the same revision
  (`AssetEditDao.takeRev`), failed ones included. A content key can come back (a file put back as it was), so one refresh
  of an asset at a time writes and deletes, its discard included (`FilesInFlight`).
- Read through `AssetService.ofCurrentImages`, which looks again if the version was replaced between reading the row and
  the file.
- Keep the asset's ID first in a stored name: a purge takes every file whose name begins with it, leftover versions too.

### Signed URLs

`ContentSigner` signs one item's path: whoever holds the URL gets the item without a login until it expires
(`@requireLoginOrSignature()`). Nothing issues one yet.

- The signature covers path and expiry alone. So `v` and `c` may be added, and **nothing that decides access may be a
  parameter**.
- Never change what `sign` signs or how it spells it: issued links would stop working.
- The key (`system.signing_key`, made once) also seals Curation's Undo, under a derived key (`UndoSigner`). Derive one
  for each new use, so that no signature passes for another kind's.
