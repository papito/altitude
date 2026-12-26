# Import: the pipeline, uploads, Videos and stored content

How a file becomes an asset, what records it, and how its original and its Preview are served. Read it before you add or
move a pipeline stage, give a drop a new cause, change the upload routes or the Import record, or touch the content
route. The scans that find files on the server are in [watch-folders.md](watch-folders.md) and
[external-folders.md](external-folders.md), Faces in [faces.md](faces.md), and the measurements and Scene models in
[sequences.md](sequences.md). The words used here (Import, Import file, External asset, Refresh, Preview, Sampled frame)
are in [CONTEXT.md](../CONTEXT.md).

## Do

The file and the stages:

- **Never move, write or delete a file by `AssetWithData.path`.** Ask `ownFile`, which has none for a file of an
  External folder: that one is the user's only original, read where it is (**Whose the file is**).
- **Have `PurgeService.discardImport` undo whatever a stage writes** before the completion, rows and files alike. A
  dropped asset leaves nothing behind, so the same file can be sent again at once.
- **Put nothing that can fail after `MarkAsCompleteFlow`.** The asset is in the Library by then and its file settled as
  imported: a later drop undoes nothing, and has a Watch folder count a failed attempt.
- **Build a stage with `PipelineUtils.stage`**, which binds the context, runs the work on the import dispatcher, turns a
  throw into a drop and keeps the order. Wire it into `ImportPipelineService.combinedFlow` where its needs say
  (**The stages**). One that stores files is a `storingStage`, whose work may run several times (**An Object store that
  is out**).
- **Keep the order of the files**: `mapAsync`, never `mapAsyncUnordered`. Faces are matched, and duplicates settled, on
  the assets before them having passed.
- **Give `app.importParallelism` only to a stage that works on files and no database.** A stage that reaches the
  database works on one asset at a time, and a new one adds a connection to the six that
  `TransactionManager.postgresPool` counts for an import.
- **Release a decoded image inside the stage that decodes it**, and put none on the element. Memory then holds one image
  for each import thread, which `util/ImportParallelism` budgets by. That is why three stages each decode the same one.
- **What an import newly reads off a file, a refresh reads too.** Put the stage into `RefreshPipelineService` as well,
  and the column into `AssetDao.setOfFile`, or a rewritten file keeps the old value (**Refresh of an External asset**).
- **Never block a thread of the import dispatcher on a queue.** The scans run on it, and the stages need its threads to
  make room. Chain the offers (`ScanRun.offerAll`, `QueuedPipeline.offerAll`). Nor on an Object store that may come
  back: every Library's files need these threads.

Failures:

- **Throw to drop an asset.** Catch a cause only to report it as another, and log nothing: the guard does.
- **Report a read that fails as an `UnreadableFileException`**, never as a file that makes no sense. A disk or a share
  may give the file again a moment later, while an `ImageException`, a `VideoException` or an
  `UnsupportedMediaTypeException` is the last word on a scanned file until it changes.
- **Let a `DuplicateException` out of a stage only for a content the Library has.** It settles the file as a copy of
  that content, for the history and for the scans. Turn any other into a cause of its own, as `RecognizeFacesFlow` and
  `IntakeService.sortInto` do.
- **Give a new drop cause its row in `DropCause.of`**: its kind, its reason, and whether it is expected. Judge a cause
  nowhere else, by its class or by its message. A new kind is named by every asker, or the build fails (**Failures**).

Import records:

- **Write `import` and `import_file` through `ImportService` alone**, and settle every file that was added: until then
  its Import stays in progress.
- **Once a file is recorded, answer its upload with a 200 and its outcome**, a failed one's too. The page sends a file
  again after a 5xx, and the history would hold it twice (**Uploads**).
- **A reason is shown as stored**: a phrase in sentence case, no full stop, and never an exception's message unless that
  is a fixed text of ours, as a message can hold a path or SQL.

Content:

- **Build the URL of an asset's original or Preview with `Urls.Content.original` and `preview`**, and in the client with
  `common/content-urls.js`, handing on the content key that the server gives (**Serving**).
- **Send stored content through `ContentViewController.withContentHeaders`.** An original is a user's upload served on
  the app's origin with its cookie; `nosniff` and the sandbox keep it from acting as the user. `immutable` is only for a
  URL whose bytes never change.

## Import Pipeline

A Pekko stream for the life of the app, with a substream per repository. A stream's actor only routes; the work of the
stages is done by the import dispatcher's `Altitude.importParallelism` threads, which bound the imports and refreshes of
every Library together. The default dispatcher stays free for the stream actors, the status feed and the schedules.
`util/ImportParallelism` has the rule for the number and what it is measured on, and **Settings** (`docs/runtime.md`)
the Setting.

### The stages

In this order. "Many" is `importParallelism` assets of a repository at once.

| Stage | At once | Touches | Why it is there |
|---|---|---|---|
| `CheckMediaTypeFlow` | one, in the actor | nothing | No later stage knows what to do with another type |
| `CheckDuplicateFlow` | one | database | Before anything is read of the file, so a copy costs no decode. It sees every live asset of the content, one still importing too |
| `AssignIdFlow` | one, in the actor | nothing | Every row and file after it is named by the ID. A duplicate dropped before it has none, and so nothing to undo |
| `ExtractMetadataFlow` | many | the file | The insert needs the dates, the coordinates, the dimensions and the length. No image is decoded, but a file whose header no reader takes is dropped here, with no row written |
| `IndexFlow` | one | database | Inserts the asset, unfinished, with its Search document. The row takes the content, so a copy on its way at the same time fails here, before the costly stages, and Faces refer to it |
| `DetectFacesFlow` | many | the file | Needs the type and the length: a Video's frames are sampled by the length, and an animated image, which has one, is not searched for Faces |
| `MeasureImageFlow` | many | the file | Needs the detections: it scores the image by them and gives each its Face sharpness. It writes nothing: the completion stores what it measured |
| `RecognizeFacesFlow` | one | database, face files | Needs the row, and the detections with their sharpness, as a Face is stored in one insert. One asset at a time, so a Face can join a Person the asset before it started |
| `AddPreviewFlow` | many | the file, the Preview | Last of the stages that read the file |
| `FileStoreFlow` | many | the staged file, which the store takes: it renames or uploads it | Nothing is at `path` from here on, and the store gives no path to an original. A file of an External folder is passed on as it is |
| `MarkAsCompleteFlow` | one | database | Last of the stages that write the asset: a search finds it from this commit on |
| `DiscardDroppedFlow` | one | database, files | After every stage that can drop |
| `SettleImportFileFlow` | one | database, a Watch folder's file | After the discard, so a file that reads as failed can be sent again, and the earlier copy a duplicate matched has completed or is gone |
| `StripBinaryDataFlow` | one, in the actor | nothing | The sinks get the asset alone |

Each stage commits a short transaction of its own, opened by the service it calls, before the next reads the asset. The
completion's one transaction (`IntakeService.completeImport`) stores the measurements, places the asset, counts it and
settles its Import file, so a file is recorded as imported exactly when its asset is complete, and a failure of any of
these is a drop. Its locks: **The one exception** (`docs/concurrency.md`).

`DiscardDroppedFlow` and `SettleImportFileFlow` run outside the guard and swallow what they throw, at ERROR, so the drop
keeps its own cause. What they leave is put right by the next start (**Startup**, `docs/runtime.md`).

### Whose the file is

An element carries its file's path, never its bytes: a Video would fill the heap. `AssetWithData.bytes` is for images
alone.

- **A staged file** is the app's own copy, in `data/staging`. An upload and a Watch folder's scan stream it there. One
  import consumes it: the store takes it, or it is deleted with the drop. `ImportPipelineService.addToQueue` deletes
  it when the queue refuses it.
- **A file of an External folder** is read where it is, and the app has no copy of it. `ownFile` and
  `InvalidAsset.stagedFile` are none for one. Behind them, `StagingService.holds` keeps the store and the discard from
  touching any path outside staging.
- A file's type is told by its content alone (`MetadataExtractionService.detectAssetType`). A name as a hint would give
  a file of an External folder another type than an upload of the same bytes.

### The queues

The import, refresh, purge, edit-render and preview queues are each a `QueuedPipeline`, whose comments say what an
offer, a refusal and a restart do. The last two are set up by `RenderQueue` (**The render queue**, `docs/image-edits.md`).
For a new one:

- Offer many elements through `offerAll`. It ends at the first refusal, which means that the server is stopping, and
  logs the refusal and how many were left, rather than a line for each. It answers that number, and those left are the
  last ones offered. A caller that counts what it offers takes them off its count (**A tally**, `docs/progress.md`).
- End it with `shutdown()`, which drains it. Use `stop()`, which drops the buffer, only where the next start finds the
  elements again by itself.
- Give it its place in `Altitude.cleanup` (**Shutdown**, `docs/runtime.md`).
- A queue whose stream fails stays down until the server restarts, so a stage never lets a failure past its guard. The
  queue's supervision resumes past one, but that element reaches no sink: it is neither reported nor discarded. In
  development `dev.restart_pipeline` starts a failed stream again, without what it held.
- A stream that fails loses what it held and reports none of it. A queue whose elements are counted is given a
  `whenFailed` that ends their tasks as failed (**A tally**, `docs/progress.md`).

### Failures

No single asset can stop the pipeline. `PipelineUtils.guarded` makes whatever a stage throws the cause of a drop, an
`InvalidAsset`, and each drop is logged once. The cause is judged once, as the drop is made (`DropCause.of`): its kind,
the reason that the Import history shows, and whether it is expected. An expected cause is logged in one line at INFO,
any other at ERROR with its stack trace.

| Kind | What it says of the file | Its Import file |
|---|---|---|
| `Duplicate` | The Library has its content | `duplicate` of a completed asset, else `failed` |
| `Unsupported` | No import takes its type | `unsupported` |
| `Undecodable` | Its type is supported, and it cannot be decoded | `failed` |
| `ExternalInTheWay` | Its folder would have the name of an External folder (**Sorted on arrival**) | `failed` |
| `NoFaultOfFile` | Nothing: the server stopped, the app's own store or database failed, as on a full disk, the importer is gone, the destination is in the Trash, the External folder takes no more files, or the file changed while it was read | `failed` |
| `FaultOfFile` | It may fail again: any other cause | `failed` |

A cause with no row in `DropCause.of` is `FaultOfFile`, unexpected, and an "Unknown error" in the history. A statement
that the database refuses for what it says, which it would refuse again, is the file's fault. Any other failure of the
database is its own. What a scan makes of a kind is in **The states of a file** (`docs/watch-folders.md`) and in **Do**
and **A file that was rewritten** (`docs/external-folders.md`). A failure before the pipeline gets the same judgment
(`WatchFolderService.take`, `ImportService.upload`, `ScanRun.offerAll`).

- **A file of an External folder can change while the stages read it.** Whatever a stage throws then, the guard reports
  a `FileChangedException`: what a decoder makes of half a file says nothing of the file.
- **It is undecodable, or of an unsupported type, only on a second look**, because that verdict is final. The guard
  reads the file again, whole, and does the work once more (`PipelineUtils.lookedAtTwice`); of the type, the scan does
  (`ExternalRun.readSurely`). So the work of a stage may run twice for one asset, and must bear it.
- **A failed measurement is no drop.** `AssetService.measureImage` logs it and the asset is imported unmeasured, as every
  reader handles a NULL there. An unreadable file and an embedder closed by a stop do drop the asset, since nothing
  measures it again later.
- **What a dropped asset has stored may outlast it for a while.** `discardImport` marks the asset for purging, which
  frees its content for another import at once, and deletes its files and then its row. While a file cannot be deleted
  the asset stays marked, and the purge queue takes it (**The purge queue**, `docs/library-operations.md`). So it does
  where an Object store failed one of its uploads, which may still arrive after the delete: a later purge looks for its
  files once more.

### An Object store that is out

An import and a refresh store the images of the Faces, the Preview and the original. An upload that fails is tried again
for a minute, and then the file fails with "Storage error", which counts no attempt against a scanned file
(`FileStores.retrying`, through `PipelineUtils.storingStage`).

- The stage's work is done again from its start, so it has to store the same files under the same names. The IDs of the
  Faces are therefore given as they are detected.
- **Delete nothing between two tries**: the Object store may carry the delete out after the next try has stored the file
  again. Give the stage a `discard`, which runs once, after the last try, for an asset that the stage drops.
- While uploads wait, the Library is checked every 10 seconds, so that it is found Reachable within the minute.
- It is not tried again where the store needs an Admin or the server stops, nor for a failure that is not the Object
  store's, as of a staged file that cannot be read.
- **The minute is the Library's, not each file's.** It counts from the failure of the upload, from when the Library
  became Unreachable, and from when its uploads began to fail with none succeeding since, whichever ends first. So files
  that fail one after another all fail at once after the first minute. Five minutes after its uploads began to fail the
  Library has a new minute, as the cause may have passed.
- **Nothing of another Library waits for it.** No import thread is held between the tries. Each Library has a buffer as
  large as the queue ahead of its stages, or the one stream that all share would stop at the first file for which its
  Library has no room. What can still hold up the others is a request under way: it has its thread until it fails, up to
  a minute for a small file.
- The scans offer no more files of the Library meanwhile (**Not scanned while its files cannot be reached**,
  `docs/watch-folders.md`). An upload is refused as it opens its Import, and a file of one under way before it is staged
  (`FileStores.refuseUnreachable`). The files that were taken by then have their minute.

### Refresh of an External asset

An External asset whose file was rewritten is refreshed on a queue of its own (`RefreshPipelineService`): the stages that
read the file (`CheckMediaTypeFlow`, `ExtractMetadataFlow`, `DetectFacesFlow`, `MeasureImageFlow`, `AddPreviewFlow`),
then `CompleteRefreshFlow` and `SettleRefreshFlow`. What it replaces and what it keeps of the asset is **A file that was
rewritten** (`docs/external-folders.md`).

- No stage before the completion writes anything of the asset but the Preview of the new content, beside the one it has.
  So a drop has only that to undo, and no stage that undoes an import is in this flow. Keep it so: the asset is live,
  with what its users gave it.
- `ExternalAssetService.completeRefresh` writes all rows in one transaction, whose commit makes that Preview the asset's
  (**Versions of an image**).
- A refresh is no file of an Import. `AssetWithData.refresh` says that the element is one.
- Every element reaches `SettleRefreshFlow`, a dropped one too: its External folder's Background task counts it there
  (**A refresh**, `docs/progress.md`). A stage that took one out of the stream would keep that task from ending.

## Import records

An Import and its Import files are the tables `import` and `import_file`. A file's outcome and its Import's five
counters move in one transaction, and a file keeps its first outcome.

- An element carries its Import file as `AssetWithData.origin`, with the folders it goes into and what holds the file
  (`ImportOrigin.Source`). One without an origin, as the tests import one (`TestContext.addAsset`), settles nothing.
- The completion settles an imported file. `SettleImportFileFlow` settles a dropped one, then tells the Watch folder or
  the External folder what became of its file, imported or dropped. Whoever adds a file that never gets to the pipeline
  settles it there and then, since nothing else would.
- A dropped file whose settle by its cause fails is `failed` with its drop reason instead, in a transaction of its own
  (`ImportService.settleDropped`), so its Import can close. Only when that fails too does it stay pending until the next
  start.
- A file is a `duplicate` only of an asset whose own import is complete. With none, as where the copy it matched was
  dropped, it is `failed` (`COPY_NOT_IN_LIBRARY`): the history never says that the Library has what it has not.
- A start fails what a stop left pending and closes its Imports (`ImportService.startup`). That runs before anything is
  offered to the queue, or it would fail files of the new run.
- The names and paths of an Import come from a client or a disk. They go into a log line through `Util.printable`.

## Uploads

The Import page opens an Import, sends each file as a request of its own and closes the Import, all through
`ImportController`. The client's side is **Import page** (`docs/ui/pages.md`). What an answer to a file means to the
page:

| Answer | When | The page |
|---|---|---|
| 200 with an outcome | The file is recorded, pending or failed | Never sends it again |
| 400 | It is refused and not recorded: a bad or ignored path, an empty file | Counts it as failed and goes on |
| 503 with a reason | The Library is Unreachable. Nothing is staged or recorded, though a browser sends the whole file before it takes the answer | Ends the upload |
| 401, 403, 404, 409 | No login any more; not the account's own upload, or no Permission for it any more; no such Import; one that takes no more files | Ends the upload |
| Any other 5xx, or none | The server failed, or the connection did | Tries twice more, then has the file recorded through `…/failures` |

- An account sends files only into an upload it opened itself, so it never fills one whose destination it may not hold
  Organize for (`ImportService.ownUpload`). Organize is asked again for every file, but not by `close`, so the page of
  an account that lost it can still close its Import.
- The path is judged before the body is read. A file that is bound to fail whatever it holds (a NUL in its path, the
  destination in the Trash, an External folder in the way) is recorded as failed by `failOnArrival`, unread and
  unstaged. `upload` asks the same again, for a body of no stated length and for what changed meanwhile: a new reason of
  the kind goes into `failedOnArrival`, which both share.
- `util/IgnoredFiles` is the one list of names an import never takes, for the page, the uploads and the scans.
- **An upload has no size limit** ([READINESS.md](READINESS.md)). It is streamed to a file, never read into memory.

## Sorted on arrival

An Import with a destination folder sorts each file as its import completes, out of Triage and in no Sequence. One
without leaves them in Triage, or in the root folder where the Library has Triage off (**Triage turned off**,
`docs/organizing.md`). `completeImport` puts the asset into the folder that `FolderService.ensurePath` answers
for the destination and the file's own folders.

- **A folder is born with the first asset completed in or below it.** One whose files are all duplicates or unsupported
  never appears. Create none earlier, as the Import is opened or a file arrives.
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
its `name`. Restoring one of its assets, or the Undo of its delete, brings it back under its own name, or as "name (2)"
where a live folder has that by now (`restoreRecycled`).

A recycled folder of an External folder is restored by that one's own scan alone. For any other add or import it moves
aside.

**An External folder in the way.** Such a folder takes no file of an import, so in an Import into the root folder each
file below a folder of its name fails, with that reason, and the rest is imported. It is not sorted under another name,
which nobody asked for. The first folder of the path alone can meet one (`ImportService.externalInTheWay`). A Watch
folder's file then waits with no attempt counted: scans pass over it, and the first that finds the name free imports it.

## Import history and the status feed

Every holder of Import in a Library reads its Import history, whoever delivered each Import; only the upload routes are
for an Import's own account. The page is kept live over a WebSocket (`ImportController.pipelineStatus`,
`ImportStatusWsActor`).

- `ImportService` tells its listeners of an Import after the commit that changes it, so a change that is rolled back is
  told to nobody. Changes committed at once may be told out of order. The actor therefore drops a state no further along
  than the one it has, by `Import.progress`: a new kind of change to an Import must raise that number, or it is never
  pushed. Every Import also reports to the progress feed, which orders by the same number (**How a process reports**,
  `docs/progress.md`).
- The actor has no request context, so what renders a message takes all it shows as parameters.
- A change to a Library's Watch folders is a message of its own, at which the page reads the cards again.
- Where an Import went is its folder's path as that is now, so a rename shows. A folder deleted for good leaves its last
  path on the Import (`import.dest_path`; **Spent folders**, `docs/library-operations.md`). With neither, it went to
  Triage.

## Video

A Video is an asset whose media type is `video`; no column flags one. Never tell one by `duration_ms`, which an animated
GIF has too: `Asset.isStillImage` is the test for an image of one picture. Audio is no supported type.

`VideoService` decodes through FFmpeg. Its sizes and frames are upright, with the container's rotation applied. The
Faces of a Video are in `docs/faces.md`, and its player in **Detail navigation** (`docs/ui/detail.md`).

**Preview.** A Video's Preview is one of its Sampled frames, made into the same WebP as an image's, so the grid and the
map treat it as they treat any.

**Dates and places.** `CaptureDateResolver` and `GeoLocationResolver` read only what is stored, `extracted_metadata` and
the file's name, so that they can be run again later without the file. A new source goes through the extraction, never
straight to the file. A container's creation time is a UTC instant that metadata-extractor spells in the JVM's zone.
`WallClockParser.parseUtcInstant` turns it back, or the stored time would depend on the server's zone. Any other tag that
the extractor holds as a date needs that too.

## Serving

One route serves every asset's original and Preview, the Display image and the Faces' crops (`ContentViewController`). An
original is streamed by `RangeStreaming` as it was opened, never read into the heap. The downloads of an Export have
routes of their own (`ExportController`), and no cache keeps them.

| What | `Cache-Control` | Why |
|---|---|---|
| A Preview, a Face's crop, an original in the store | `private`, a year, `immutable` | Written once under its ID |
| An edited image under its current `v` | the same | Each render takes a new revision (**Edited images and caching**, `docs/image-edits.md`) |
| An edited image under an earlier `v` | `no-store`, a redirect to the current | The next render moves it on |
| An External asset's original, whatever its key | `private, no-cache`, with an `ETag` | The file may be rewritten at any time, so the browser asks each time |
| An External asset's Preview under the key of its content | as the first row | Another content has another key |
| The same under any other key | `no-store` | It is the Preview there is. No cache may keep it under the key of another content |
| A refusal of the route: a 400, a 404 or a 503 | `no-store` | The item may be there later. A shared cache may keep a 404 that does not say so |

**A file that cannot be reached** is a 503, and only for whoever may see the item: read the asset and check the access
before the store is asked. A 404 would say that the photo is gone. It has no `Retry-After`: browsers ignore one for an
image, and nobody knows when an outage ends. A failure of the server's own disk stays a 500, logged at ERROR.

**A body that breaks off is cut, never ended as if whole.** The status is sent by then, so all that tells the client is
a connection that ends short of the `Content-Length`. Where no byte has been sent yet, Undertow changes that to the
length of what it has, and the browser would keep half a photo for good. So `RangeStreaming` has the headers sent as a
read fails. A new body that is read while it is sent needs the same.

**The content key.** An External asset's content changes under its one ID, so the URLs of its original and its unedited
Preview carry `?c=` (`Asset.contentKey`, none for any other asset).

- Whatever shows External assets hands the key on, as a grid cell, Asset detail and a map cell do. An External Preview
  asked for with no key is cached for good, and goes on showing the old content after a refresh. Curation builds URLs
  without one, which is safe only because it shows no External asset.
- The `ETag` is the checksum of what the file holds as the scans have read it (`ExternalFolderService.contentOf`), not
  the asset's, which is of the old content until the refresh. A file touched since the last scan has none and is sent
  whole, so a player never joins parts of two contents.

### Versions of an image

An image that changes under its asset's ID has a name for each version (`AssetImage`): the edited images by revision,
the unedited Preview of an External asset by content key. The asset's row says which is current (`edit_rev`,
`checksum`), so the commit that changes the row is what replaces the image. For a new version, in this order:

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
- A crash between two steps, or a delete that fails, leaves a version that is not current. Nothing serves it, and the
  asset's purge deletes it: `purgeAssetById` takes every file whose name begins with the asset's ID, whatever follows.

### Signed URLs

`ContentSigner` signs the path of one item, so whoever holds the URL gets that item without a login until it expires
(`@requireLoginOrSignature()`; **Request Lifecycle**, `docs/requests-and-access.md`). Nothing issues one yet: share
links are open in [READINESS.md](READINESS.md).

- The signature covers the path and the expiry, no other parameter. So `v` and `c` may be added to a signed URL, and
  nothing that decides access may be a parameter.
- Never change what `sign` signs or how it spells it: links already issued would stop working. `ContentSignerTests` fails
  on that, by an answer computed outside the app.
- The key (`system.signing_key`) is made once and stored. It seals Curation's Undo too, under a key derived from it
  (`UndoSigner`). Derive one for any new use, so that no signature passes for another kind's.
