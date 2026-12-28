# Import: the pipeline, uploads, Videos and stored content

How a file becomes an asset, what records it, and how its original and its Preview are served. The scans that find files
on the server are in [watch-folders.md](watch-folders.md) and [external-folders.md](external-folders.md).

## Do

The file and the stages:

- **Never move, write or delete a file by `AssetWithData.path`.** Ask `ownFile`, which has none for a file of an
  External folder: that one is the user's only original, read where it is (**Whose the file is**).
- **Have `PurgeService.discardImport` undo whatever a stage writes** before the completion, rows and files alike, so
  that the same file can be sent again at once.
- **Put nothing that can fail after `MarkAsCompleteFlow`.** The asset is in the Library by then and its file settled as
  imported: a later drop undoes nothing, and has a Watch folder count a failed attempt.
- **Build a stage with `PipelineUtils.stage`**, and one that stores files with `storingStage`. They bind the context, run
  the work on the import dispatcher, turn a throw into a drop and keep the order of the files, on which the matching of
  Faces and the settling of duplicates rely. The work may run more than once for one asset (**Failures**, **An Object
  store that is out**).
- **Give `app.importParallelism` only to a stage that works on files and no database.** A stage that reaches the
  database works on one asset at a time, and a new one adds a connection to the six that
  `TransactionManager.postgresPool` counts for an import.
- **Release a decoded image inside the stage that decodes it**, and put none on the element. `util/ImportParallelism`
  budgets one image for each import thread, which is why three stages each decode the same one.
- **What an import newly reads off a file, a refresh reads too.** Put the stage into `RefreshPipelineService` as well,
  and the column into `AssetDao.setOfFile`, or a rewritten file keeps the old value.
- **Never block a thread of the import dispatcher on a queue or on an Object store that may come back.** The scans of
  every Library run on it, and the stages need its threads to make room. Chain the offers (`ScanRun.offerAll`,
  `QueuedPipeline.offerAll`).

Failures:

- **Throw to drop an asset.** Catch a cause only to report it as another, and log nothing: the guard does.
- **Report a read that fails as an `UnreadableFileException`**, never as a file that makes no sense. A disk or a share
  may give the file again a moment later, while an `ImageException`, a `VideoException` or an
  `UnsupportedMediaTypeException` is the last word on a scanned file until it changes.
- **Let a `DuplicateException` out of a stage only for a content the Library has.** It settles the file as a copy of
  that content, for the history and for the scans. Turn any other into a cause of its own, as `RecognizeFacesFlow` and
  `IntakeService.sortInto` do.
- **Give a new drop cause its row in `DropCause.of`**, and judge a cause nowhere else, by its class or by its message.

Import records:

- **Write `import` and `import_file` through `ImportService` alone**, and settle every file that was added, there and
  then if it never gets to the pipeline: until then its Import stays in progress.
- **Once a file is recorded, answer its upload with a 200 and its outcome**, a failed one's too. The page sends a file
  again after a 5xx, and the history would hold it twice.
- **A reason is shown as stored**: a phrase in sentence case, no full stop, and never an exception's message unless that
  is a fixed text of ours, as a message can hold a path or SQL.
- **Log the names and paths of an Import through `Util.printable`**: they come from a client or a disk.

Content:

- **Build the URL of an asset's original or Preview with `Urls.Content.original` and `preview`**, and that of the image
  or Video shown in full with `shown`, as no browser can draw a Raw original. The server gives that URL to the client,
  which builds a Preview's itself with `common/content-urls.js`, handing on the content key that it is given
  (**Serving**).
- **Send stored content through `ContentViewController.withContentHeaders`.** An original is a user's upload served on
  the app's origin with its cookie; `nosniff` and the sandbox keep it from acting as the user. `immutable` is only for a
  URL whose bytes never change.

## Import Pipeline

A Pekko stream for the life of the app, with a substream per repository. The stream's actors only route: the import
dispatcher's threads do the work, and bound the imports and refreshes of every Library together.

### The stages

`ImportPipelineService.combinedFlow` has the order and says how many assets each stage takes at once. What a stage's place
rests on:

| Stage | Why it is there |
|---|---|
| `CheckDuplicateFlow` | Before anything is read of the file, so that a copy costs no decode. It sees every live asset of the content, one still importing too |
| `AssignIdFlow` | Every row and file after it is named by the ID. A duplicate dropped before it has none, and so nothing to undo |
| `ExtractMetadataFlow` | The insert needs what it reads. A file whose header no reader takes is dropped here, with no row written |
| `IndexFlow` | Inserts the asset, unfinished. The row takes the content, so a copy on its way at the same time fails here, before the costly stages, and Faces refer to it |
| `DetectFacesFlow` | Needs the type and the length: a Video's frames are sampled by the length, and an animated image, which has one, is not searched for Faces |
| `MeasureImageFlow` | Needs the detections: it scores the image by them and gives each its Face sharpness. The completion stores what it measured |
| `RecognizeFacesFlow` | Needs the row, and the detections with their sharpness, as a Face is stored in one insert |
| `AddPreviewFlow` | The last stage that reads the file. It also stores a raw asset's Camera picture |
| `FileStoreFlow` | The store renames or uploads the staged file, so nothing is at `path` from here on |
| `MarkAsCompleteFlow` | The last stage that writes the asset: a search finds it from this commit on |
| `DiscardDroppedFlow` | After every stage that can drop |
| `SettleImportFileFlow` | After the discard, so that a file that reads as failed can be sent again, and the earlier copy that a duplicate matched has completed or is gone |

- `IntakeService.completeImport` settles the Import file in the transaction that completes the asset. Its locks: **The one
  exception** (`docs/concurrency.md`).
- `DiscardDroppedFlow` and `SettleImportFileFlow` run outside the guard and swallow what they throw, at ERROR, so that the
  drop keeps its own cause. The next start puts right what they leave (**Startup**, `docs/runtime.md`).

### Whose the file is

An element carries its file's path, never its bytes: a Video would fill the heap. `AssetWithData.bytes` is for images
alone. For a raw asset it answers the Camera picture, which each stage takes from the raw file again: a staged copy would
be one more file to clean up.

- **A staged file** is the app's own copy, in `data/staging`, of an upload or of a Watch folder's file. One import
  consumes it: the store takes it, or it is deleted with the drop or as the queue refuses it.
- **A file of an External folder** is read where it is, and the app has no copy of it. `ownFile` and
  `InvalidAsset.stagedFile` are none for one. Behind them, `StagingService.holds` keeps the store and the discard from
  touching any path outside staging.
- A file's type is told by its content alone (`MetadataExtractionService.detectAssetType`). A name as a hint would give
  a file of an External folder another type than an upload of the same bytes. `RawFile.detect` comes before Tika, which
  takes some raw files for TIFFs: their thumbnails would be imported as the photos. A raw file in a format that
  `RawFormat` does not have is unsupported, and so is a Canon raw movie.

### The queues

The import, refresh, purge, edit-render and preview queues are each a `QueuedPipeline`, the last two through a
`RenderQueue` (**The render queue**, `docs/image-edits.md`). For a new one:

- Offer many elements through `offerAll`, and take the number that it answers, those left unqueued, off any count (**A
  tally**, `docs/progress.md`).
- End it with `shutdown()`, which drains it. Use `stop()`, which drops the buffer, only where the next start finds the
  elements again by itself. Give it its place in `Altitude.cleanup` (**Shutdown**, `docs/runtime.md`).
- Let no failure past a stage's guard. The queue's supervision resumes past one, but that element reaches no sink: it is
  neither reported nor discarded.
- A stream that fails loses what it held, reports none of it and stays down until the server restarts. If its elements
  are counted, pass a `whenFailed` that ends their tasks as failed. In development `dev.restart_pipeline` starts a failed
  stream again, without what it held.

### Failures

`PipelineUtils.guarded` makes whatever a stage throws the cause of a drop, and `DropCause.of` judges the cause once: its
kind, the reason that the Import history shows, and whether it is expected, which decides only how it is logged.
`DropCause.Kind` says what each kind means.

- A cause with no row in `DropCause.of` is `FaultOfFile`: a scan counts it as an attempt. A statement that the database
  refuses for what it says is the file's fault, and any other failure of the database is not.
- What a scan makes of a kind is in **The states of a file** (`docs/watch-folders.md`) and in **Do** and **A file that
  was rewritten** (`docs/external-folders.md`). A failure before the pipeline gets the same judgment
  (`WatchFolderService.take`, `ImportService.upload`, `ScanRun.offerAll`).
- **A file of an External folder can change while the stages read it.** Whatever a stage throws then, the guard reports
  a `FileChangedException`: what a decoder makes of half a file says nothing of the file.
- **Such a file is undecodable, or of an unsupported type, only on a second look**, because that verdict is final. The
  guard reads the file again, whole, and does the work once more (`PipelineUtils.lookedAtTwice`); for the type, the scan
  does so (`ExternalRun.readSurely`).
- **A failed measurement is no drop.** `AssetService.measureImage` logs it and the asset is imported unmeasured, as every
  reader handles a NULL there. An unreadable file and an embedder closed by a stop do drop the asset, since nothing
  measures it again later.
- **What a dropped asset has stored may outlast it for a while.** `discardImport` marks the asset for purging, which
  frees its content for another import at once, and deletes its files and then its row. While a file cannot be deleted
  the asset stays marked, and the purge queue takes it (**The purge queue**, `docs/library-operations.md`). The same
  happens where an Object store failed one of its uploads, which may still arrive after the delete.

### An Object store that is out

An upload of an import or a refresh that fails is tried again for a minute, and then the file fails with "Storage error",
which counts no attempt against a scanned file (`FileStores.retrying`, through `PipelineUtils.storingStage`). It is not
tried again where the store needs an Admin or the server stops, nor for a failure that is not the Object store's.

- The stage's work is done again from its start, so it has to store the same files under the same names. The IDs of the
  Faces are therefore given as they are detected.
- **Delete nothing between two tries**: the Object store may carry the delete out after the next try has stored the file
  again. Give the stage a `discard`, which runs once, after the last try, for an asset that the stage drops.
- **The minute is the Library's, not each file's** (`Reachability.awaitReachable`), so files that fail one after another
  all fail at once after the first minute.
- **Nothing of another Library waits for it.** No import thread is held between the tries, and each Library has a buffer
  as large as the queue ahead of its stages. Without the buffer, the one stream that all share would stop at the first
  file for which its Library has no room.
- An upload is refused as it opens its Import, and a file of one under way before it is staged
  (`FileStores.refuseUnreachable`). The scans offer no more files of the Library meanwhile (**Not scanned while its files
  cannot be reached**, `docs/watch-folders.md`).

### Refresh of an External asset

An External asset whose file was rewritten goes through the stages that read the file on a queue of its own
(`RefreshPipelineService`). What it replaces and what it keeps of the asset is **A file that was rewritten**
(`docs/external-folders.md`).

- **No stage before the completion may write anything of the asset** but the Preview and the Camera picture of the new
  content, beside those it has. A drop has only these to undo, and no stage that undoes an import is in this flow: the
  asset is live, with what its users gave it.
- `ExternalAssetService.completeRefresh` writes all rows in one transaction, whose commit makes these images the asset's
  (**Versions of an image**).
- A refresh is no file of an Import. `AssetWithData.refresh` says that the element is one.
- Every element has to reach `SettleRefreshFlow`, a dropped one too: a stage that took one out of the stream would keep
  the External folder's Background task from ending (**A refresh**, `docs/progress.md`).

## Import records

An Import and its Import files are the tables `import` and `import_file`. A file's outcome and its Import's five
counters move in one transaction, and a file keeps its first outcome.

- An element carries its Import file as `AssetWithData.origin`. One without an origin, as the tests import one
  (`TestContext.addAsset`), settles nothing.
- The completion settles an imported file. `SettleImportFileFlow` settles a dropped one, then tells the Watch folder or
  the External folder what became of its file, imported or dropped.
- A file is a `duplicate` only of an asset whose own import is complete. With none, as where the copy it matched was
  dropped, it is `failed` (`COPY_NOT_IN_LIBRARY`): the history never says that the Library has what it has not.
- A start fails what a stop left pending and closes its Imports (`ImportService.startup`). That has to run before anything
  is offered to the queue, or it would fail files of the new run.

## Uploads

The Import page opens an Import, sends each file as a request of its own and closes the Import, all through
`ImportController` (**Import page**, `docs/ui/pages.md`). What an answer to a file means to the page:

| Answer | When | The page |
|---|---|---|
| 200 with an outcome | The file is recorded, pending or failed | Never sends it again |
| 400 | It is refused and not recorded: a bad or ignored path, an empty file | Counts it as failed and goes on |
| 503 with a reason, 401, 403, 404, 409 | The Library is Unreachable; the account may not send the file; no such Import, or one that takes no more files | Ends the upload |
| Any other 5xx, or none | The server failed, or the connection did | Tries twice more, then has the file recorded through `…/failures` |

- An account sends files only into an upload it opened itself, so it never fills one whose destination it may not hold
  Organize for (`ImportService.ownUpload`). Organize is asked again for every file, but not by `close`, so that an account
  that lost it can still close its Import.
- The path is judged before the body is read. A file that is bound to fail whatever it holds is recorded as failed by
  `failOnArrival`, unread and unstaged, and `upload` asks the same again. A new reason of the kind goes into
  `failedOnArrival`, which both share.
- `util/IgnoredFiles` is the one list of names an import never takes, for the page, the uploads and the scans.
- **An upload has no size limit.** Stream it to a file, never into memory.

## Sorted on arrival

An Import with a destination folder sorts each file as its import completes, out of Triage and in no Sequence. One
without leaves them in Triage, or in the root folder where the Library has Triage off (**Triage turned off**,
`docs/organizing.md`).

- **A folder is born with the first asset completed in or below it** (`FolderService.ensurePath`). Create none earlier, as
  the Import is opened or a file arrives: one whose files are all duplicates or unsupported must never appear.
- `ensurePath` reuses a live folder of the name, restores a recycled one alone and adds a missing one, and brings the
  whole path into Browse (**Triaged folders and Locations**, `docs/organizing.md`).
- **The completion decides.** It reads the destination under the tree's turn (`FolderService.lockTree`), as whatever is
  given a folder or puts something into one does, so a folder's delete is seen done or has not begun (**Lock order**,
  `docs/concurrency.md`). Every check before that only spares the work of a file bound to fail.
- A destination in the Trash, or a name that cannot be had, fails the file with an `ImportDestinationException` and
  leaves nothing of the path.

**A deleted folder never keeps its name from another.** An add and an import restore the recycled folder of the name. A
rename, a move and the top folder of an External folder take the name instead: the recycled folder moves aside
(`FolderService.moveAside`) under a `name_key` made of its ID. So a recycled folder's `name_key` is not always the key of
its `name`. It comes back under its own name, or as "name (2)" where a live folder has that by now (`restoreRecycled`).
A recycled folder of an External folder is restored by that one's own scan alone, and moves aside for any other add or
import.

**An External folder in the way.** Such a folder takes no file of an import, so in an Import into the root folder each
file below a folder of its name fails, with that reason, and the rest is imported. Do not sort it under another name,
which nobody asked for. The first folder of the path alone can meet one (`ImportService.externalInTheWay`).

## Import history and the status feed

Every holder of Import in a Library reads its Import history, whoever delivered each Import; only the upload routes are
for an Import's own account. The page is kept live over a WebSocket (`ImportController.pipelineStatus`,
`ImportStatusWsActor`).

- `ImportService` tells its listeners of an Import after the commit that changes it. Changes committed at once may be told
  out of order, so the actor drops a state no further along than the one it has, by `Import.progress`: **a new kind of
  change to an Import must raise that number**, or it is never pushed. The progress feed orders by the same number (**How
  a process reports**, `docs/progress.md`).
- The actor has no request context, so what renders a message takes all it shows as parameters.
- Where an Import went is its folder's path as that is now, so a rename shows. A folder deleted for good leaves its last
  path on the Import (`import.dest_path`; **Spent folders**, `docs/library-operations.md`).

## Video

A Video is an asset whose media type is `video`; no column flags one. Never tell one by `duration_ms`, which an animated
GIF has too: `Asset.isStillImage` is the test for an image of one picture. `VideoService` gives sizes and Sampled frames
upright, with the container's rotation applied. A Video's Preview is one of its Sampled frames, in the same WebP as an
image's. Its Faces are in `docs/faces.md`.

**Dates and places.** `CaptureDateResolver` and `GeoLocationResolver` read only what is stored, `extracted_metadata` and
the file's name, so that they can be run again later without the file. A new source goes through the extraction, never
straight to the file. A container's creation time is a UTC instant that metadata-extractor spells in the JVM's zone.
`WallClockParser.parseUtcInstant` turns it back, or the stored time would depend on the server's zone. Any other tag that
the extractor holds as a date needs that too.

## Serving

One route serves every asset's original and Preview, a raw asset's Camera picture, the Display image and the Faces' crops
(`ContentViewController`). An original is streamed by `RangeStreaming`, never read into the heap. A Camera picture has
the original's access check and is otherwise served like an unedited Preview. An Export's downloads have routes of their
own (`ExportController`).

| What | `Cache-Control` |
|---|---|
| A Preview, a Camera picture, a Face's crop, an original in the store, an edited image under its current `v` | `private`, a year, `immutable` |
| An edited image under an earlier `v` | `no-store`, a redirect to the current (**Edited images and caching**, `docs/image-edits.md`) |
| An External asset's original, whatever its key | `private, no-cache`, with an `ETag`: the file may be rewritten at any time |
| An External asset's Preview or Camera picture under the key of its content | as the first row |
| The same under any other key | `no-store`: no cache may keep it under the key of another content |
| A refusal of the route: a 400, a 404 or a 503 | `no-store`: a shared cache may keep a 404 that does not forbid it |

**A file that cannot be reached** is a 503, as a 404 would say that the photo is gone, and only for whoever may see the
item: read the asset and check the access before the store is asked. A failure of the server's own disk stays a 500.

**A body that breaks off is cut, never ended as if whole.** The client can tell only by a connection that ends short of
the `Content-Length`. Where no byte has been sent yet, Undertow changes that header to the length of what it has, and
the browser would keep half a photo for good. So `RangeStreaming` has the headers sent as a read fails. A new body that
is read while it is sent needs the same.

**The content key.** An External asset's content changes under its one ID, so the URLs of its original, its Camera
picture and its unedited Preview carry `?c=` (`Asset.contentKey`, none for any other asset).

- Whatever shows External assets hands the key on. An External Preview or Camera picture asked for with no key is cached
  for good, and goes on showing the old content after a refresh. Curation builds the URLs of its Previews without one,
  which is safe only because it shows no External asset.
- The `ETag` is the checksum of what the file holds as the scans have read it (`ExternalFolderService.contentOf`), not
  the asset's, which is of the old content until the refresh. A file touched since the last scan has none and is sent
  whole, so a player never joins parts of two contents.

### Versions of an image

An image that changes under its asset's ID has a name for each version (`AssetImage`): the edited images by revision,
the unedited Preview and the Camera picture of an External asset by content key. The asset's row says which is current
(`edit_rev`, `checksum`), so the commit that changes the row is what replaces the image. For a new version, in this
order:

1. **Write it before the transaction** (`FileStoreService.addImage`), beside the current one.
2. **Commit the row.** Where that fails, the old version is still current. `AssetService.discardImages` deletes the new
   one, unless it is current after all: a commit may have gone through though its answer was lost.
3. **Delete the old version by its name after the commit.** Never delete all but the current: another version may have
   been written for a commit still to come. A version that is replaced during a backup stays (**The hold**,
   `docs/library-operations.md`).

- **A deleted name must not become current again under the delete.** No two renders take the same revision
  (`AssetEditDao.takeRev`), a failed one's included. A content key can come back, as where a file is put back as it was,
  so one refresh of an asset at a time writes and deletes (`FilesInFlight`), its discard included.
- **Read an image through `AssetService.ofCurrentImages`**, which looks once more where the version was replaced between
  the read of the row and that of the file.
- A crash between two steps, or a delete that fails, leaves a version that nothing serves. The asset's purge takes every
  file whose name begins with the asset's ID, so keep the ID first in the name.

### Signed URLs

`ContentSigner` signs the path of one item, so whoever holds the URL gets that item without a login until it expires
(`@requireLoginOrSignature()`; **Request Lifecycle**, `docs/requests-and-access.md`). Nothing issues one yet.

- The signature covers the path and the expiry, no other parameter. So `v` and `c` may be added to a signed URL, and
  **nothing that decides access may be a parameter**.
- Never change what `sign` signs or how it spells it: links already issued would stop working.
- The key (`system.signing_key`) is made once and stored. It seals Curation's Undo too, under a key derived from it
  (`UndoSigner`). Derive one for any new use, so that no signature passes for another kind's.
