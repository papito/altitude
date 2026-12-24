# Object stores

## In plain words

Altitude keeps photos on the server's own disk. If that disk dies, the photos die with it. This plan lets a Library keep
its files on a storage service such as Amazon S3, or a compatible one you run yourself.

You pick where a Library's files go when you create it, and that never changes. Everything else works as before: the
server fetches each photo and hands it to the browser.

```
Adding a photo                                  Looking at a photo

upload ─▶ server reads it, finds faces,         browser ─▶ server ─▶ may this person see it?
          makes a Preview                                              │ yes
              │                                                        ▼
              ▼                                                  fetch it from the
        copy everything to the Object store                      Object store, pass it on
              │
      did it all arrive?
       │ yes            │ no, after a minute
       ▼                ▼
   photo is in      "Storage error": nothing is
   the Library      kept, send the file again
```

What could go wrong, and what happens then:

| If… | Then… |
|---|---|
| the service is down | you see grey tiles and a message, not broken images, and nothing is lost |
| someone points the server at the wrong bucket | the server notices that its marker file is not there and stops using that Library's files |
| a deleted photo cannot be erased yet | it stays hidden, and the server keeps trying until it is gone |
| the server crashes while it replaces an edited image | the old image is still there |
| the server's disk dies | the files are safe, but folders, albums and names are in the database, which needs a backup of its own |

The work goes in this order: first the code stops assuming that files are on a local disk, then it stops ignoring
failures, and only then does it learn to use an Object store.

## Goals

- A Library can keep its files on an S3-compatible service (an **Object store**) instead of the server's disk.
- Losing the server's disk loses none of that Library's files. Data safety comes before disk space and speed.
- Libraries on This server and Libraries on Object stores live side by side on one server.
- A wrong, unreachable or failing Object store never loses a file, mixes up two buckets or makes photos look lost.

Sized for tens of thousands of assets and tens of gigabytes.

## Decisions

| Area | Decision |
|---|---|
| What is stored there | Every file of the Library: originals, Previews, edited images and all four images of each Face. An External asset's original stays in its External folder. |
| Local copy | None. A file is on the server's disk only while it is staged for its import. |
| Serving | Through the server. Content URLs, access checks and headers stay as they are. The browser never contacts the Object store. |
| Granularity | Each Library has its own Storage, chosen as it is created and fixed after that. |
| Definition | The operator names Object stores in the config file. A Library records only the name. Credentials are never in the database, the UI or a log. |
| Files that change | Each version has a name of its own. It is written before the transaction, the commit makes it current, and the old one is deleted after the commit. This holds for both kinds of Storage. |
| Database locks | No file is written or deleted while a transaction is open. |
| Import | An asset is complete only once the Object store has confirmed all its files. An upload is retried for about a minute, then the file fails with "Storage error". |
| Purge | An asset stays marked for purging until all its files are confirmed gone. It is tried again daily and at every start. |
| Wrong or unreachable | A check when the Library is created, and a marker file that is looked for at every start. Only the Library affected stops. |
| What people see | One notice and grey tiles. Uploads are refused until the files can be reached. |
| Where Storage is shown | The New library dialog and first-run setup, where it has to be chosen, and a read-only line on the Library overrides page. |
| Services | Any S3-compatible one. The tests run against Garage, and by hand against DigitalOcean Spaces. |
| Client | AWS SDK for Java 2.x, its synchronous client. Every upload carries `Content-MD5`; the SDK's own checksums are set to `WHEN_REQUIRED`, which more services accept. |
| Last resort | An original is uploaded with its file name and type as metadata. |
| Existing Libraries | None to migrate. No compatibility code. |

## Design

### Config

```hocon
storage.object_stores {
  archive {                                      # the name people see and a Library records
    endpoint   = "https://s3.example.com"        # left out for AWS itself
    region     = "eu-central-1"
    bucket     = "my-photos"
    access_key = ${ALTITUDE_ARCHIVE_ACCESS_KEY}
    secret_key = ${ALTITUDE_ARCHIVE_SECRET_KEY}
    path_style = true                            # the default where there is an endpoint
  }
}
```

An entry with a missing or empty value stops the start and names the key. `storage.engine.default` goes: nothing picks a
Storage for the whole server.

A Library has `file_store_type` `fs` or `s3`, and for `s3` a `file_store_config` of `{"store": "archive"}`. Both columns
exist already.

### File names

The same below `data/repositories/` and in a bucket, so a Library can later be moved by copying:

| File | Name |
|---|---|
| Original | `<Library ID>/files/<xx>/<asset ID>` |
| Preview | `<Library ID>/preview/<xx>/<asset ID>.webp` |
| Preview of an External asset | `<Library ID>/preview/<xx>/<asset ID>-c<content key>.webp` |
| Edited Preview, Display image | `<Library ID>/preview/<xx>/<asset ID>-r<revision>.webp`, `<Library ID>/display/<xx>/<asset ID>-r<revision>.webp` |
| Face images | `<Library ID>/faces/<xx>/<Face ID>-{display,detected,aligned,aligned-gs}.png` |
| Marker, on an Object store alone | `<Library ID>/library.json`, with the Library's ID |

`<xx>` is the first two characters of the ID. The content key is `Asset.contentKeyOf` and the revision `asset.edit_rev`,
so no column is added.

A purge finds an asset's files by listing the names that start with its ID. It therefore also takes old versions that a
crash or a failed delete left behind. The names of one asset fit in a single answer: DigitalOcean lists paging through
longer ones as a known gap.

### The store

`FileStoreService` loses every `Path` it returns and its six stage, publish and discard methods. What remains is write,
read, list and delete:

- An original opens as its size and a stream of any part of it. `RangeStreaming` works over that. On This server it is
  still a `FileChannel` sent with `transferTo`, as is an External asset's original.
- Adding an original consumes the staged file, which is deleted only once the store has it.
- A delete of a missing file succeeds. Any other failure is a `StorageException`.
- A write or a delete inside an open transaction is an `IllegalStateException`.

`app.service.fileStore` passes each call to the store of the context's Library: the one on disk, or the
`ObjectStoreService` of its Object store. Large originals go up in parts, and an upload that fails is aborted.

### Reachable, Unreachable

The server keeps a state for each Library on an Object store:

| State | When | Reads | Writes |
|---|---|---|---|
| Not checked | Since the start, until its marker is found | Wait for the check | Wait for the check |
| Reachable | The marker is there and the last call succeeded | Yes | Yes |
| Unreachable, may recover | A call and the check after it failed | Fail at once | Retried until it has been Unreachable for a minute, then fail at once |
| Unreachable, needs an Admin | The keys are refused, the name is not in the config, or the marker is not there | Fail at once | Fail at once |

The check looks for the marker. It runs at the start, after a failed call, and every 30 seconds while a Library is
Unreachable. A start does not wait for it. When a Library is Reachable again, its waiting Edit renders and purges are
queued.

## Risks

| Risk | What the plan does |
|---|---|
| A name in the config points at another bucket, and the Library splits across two | The marker (task 11) |
| An outage makes an Edit render give up for good and drop its images, as a missing original does today | The render waits (task 13) |
| A Watch folder deletes the last copy of a photo on the word of a database row | The stored original is checked first (task 7) |
| A sweep of files without rows runs after an older database is restored, and deletes the only copy | There is no sweep |
| `StorageException` is no `IOException`, so code that catches the latter takes an outage for a bad file | Task 1 goes through every reader |
| The first view of a page is slow, at 50 reads a page | Measured in the cloud run (task 19). An in-memory cache of Previews can be added without changing the design |

## Tasks

Tasks 1 to 14 are test-driven. Each group can be reviewed and merged on its own, and A goes first: it makes files on
This server safer even without the rest. Until group D, nobody can create a Library on an Object store.

### A. The store without local paths or ignored failures

Only This server exists in this group.

1. **Open an original as a size and a stream.** Replace `assetFile`, `AssetService.originalOf` and the `FileChannel` of
   `openOriginal`, and move `RangeStreaming` onto it. The Watch folders' check that a file is not the stored original
   itself moves into the store. Make each reader tell a `StorageException` from a file it cannot decode. *Why: an Object
   store has no path to hand out.*
2. **Store the original last.** Move `FileStoreFlow` after `AddPreviewFlow`, so every stage reads the staged file, and
   run it for `importParallelism` assets at once. *Why: nothing can read a local file after it has been uploaded.*
3. **Name each version of an edited image and of an External asset's Preview.** Write it before the transaction, delete
   the old one after the commit, and remove the stage, publish and discard methods. A read that misses because its
   version was just replaced looks up the current one, once. *Why: an Object store has no rename, and a failed commit
   must leave the old image in place.*
4. **Write Face images before the transaction.** Give Faces their IDs up front, and delete the images of those that are
   not stored. Then refuse any write or delete inside a transaction. *Why: a group photo would hold the database lock
   for dozens of uploads.*
5. **Report a failed delete.** Deletes throw; callers outside the purge log the file that was left and go on. *Why: today
   the store swallows it.*
6. **Keep an asset marked until its files are gone.** A purge whose delete failed stops before the row, and the daily job
   queues it again, as a start does. *Why: otherwise a photo that was purged stays in the bucket, and nothing knows.*
7. **Check the stored original before a Watch folder deletes its file.** It has to be there, with the asset's size. If
   unsure, the file stays. *Why: a row is no proof of a file.*

### B. Object stores

8. **Run Garage for the tests.** Add `dxflrs/garage:v2.6.0` to `compose.test.yaml`, single node, with a test bucket,
   fixed keys and a health check (`garage bucket info`). Give it its config inline, so it does not depend on the
   worktree that started it. **`make db` then brings up both PostgreSQL and Garage**, and `make test-db` waits for both.
   Add `ObjectStoreSuiteBundle`, `make test-object-store` and `make test-focused-object-store`; `make test` includes the
   bundle. It uses Garage unless environment variables name another endpoint, bucket and keys. *Why: the next tasks need
   a real server to fail against.*
9. **Read Object stores from the config.** Add the keys with their checks and remove `storage.engine.default`. *Why: a
   typo should stop the start, not the first import.*
10. **Add `ObjectStoreService` and choose the store by Library.** The SDK, uploads in parts, `Content-MD5`, the file name as
    percent-encoded metadata, time limits, and a connection pool that fits the request and import threads. *Why: the
    feature itself.*

### C. When an Object store cannot be reached

11. **Keep each Library's state.** The marker, the checks and the table above. *Why: a Library must never write to a
    bucket that is not its own.*
12. **Hold imports back.** Retry an upload for about a minute. Skip the scans of an Unreachable Library's Watch folders and
    External folders, which would otherwise record every file as failed each time. *Why: an outage is no fault of the
    files.*
13. **Let Edit renders wait.** A render whose original or upload cannot be reached waits, as one for an External asset
    does, and is queued when the Library is Reachable. *Why: an outage must not undo an Edit.*
14. **Answer content with a `503` that is not cached.** Access checks still come first. *Why: a `404` would say that the
    photo is gone.*

### D. Choosing and seeing it

15. **Choose Storage as a Library is created.** With an Object store in the config, the New library dialog and first-run
    setup have a Storage field with nothing selected and the hint "You can't change this later." Before the row is
    written, the server writes, reads, lists and deletes a test file and leaves the marker; a failure creates nothing
    and says why. *Why: this is the only moment Storage can be chosen, so a mistake should show here.*
16. **Show it to Admins.** A read-only Storage line on the Library overrides page. *Why: an Admin plans backups by it.*
17. **Say when files cannot be reached.** Grey tiles and one notice above the results: "This Library's files can't be
    reached right now. Nothing has been lost." The Import page has a similar one, and refuses uploads before a file is
    sent. An Admin also sees the reason. *Why: a page of broken images looks like lost photos.*

    An open main page learns of a change without a reload: the progress feed's message (`docs/progress.md`) also says
    whether the socket's Library can be reached. The state's owner tells the progress actor of each change, and the actor
    sends it to that Library's sockets. The notice then appears or goes, and the grey tiles load their images once the
    Library is Reachable. The feed carries no reason. Guests, who have no feed, and the Import page see a change at their
    next load. *Why: an outage can start and end while a page is open.*

### E. Before release

18. **Update the tools and the guides.** `make clear-db` says that it leaves Object stores alone. The READMEs cover the
    setup, the config file under Docker, what a backup must cover, HTTPS, and bucket versioning where a service has it.
    Update `docs/import.md`, `docs/image-edits.md`, `docs/faces.md`, `docs/watch-folders.md`, `docs/runtime.md`,
    `docs/testing-patterns.md`, `docs/progress.md`, `docs/ui/user-facing-messages.md` and the gaps in
    `docs/READINESS.md` that this closes.
19. **Run `ObjectStoreSuiteBundle` against DigitalOcean Spaces**, and time the first view of a page of 50 Previews. The
    bucket and its key are yours to create, and stay in local environment variables. *Why: Garage on the same machine
    shows no delays, HTTPS or rate limits.*

    Run `ObjectStoreServiceTests` there already when task 10 is done. DigitalOcean's docs do not say whether a damaged
    upload is refused or whether the file name is kept as metadata, and an early answer is cheaper. What they do say:
    - The endpoint is `https://<region>.digitaloceanspaces.com`, with `us-east-1` as the region. Path-style works.
    - The bucket's name has no periods, which its HTTPS certificate does not cover.
    - A bucket takes 800 operations a second, then answers `503 Slow Down`. That is retried and is no outage.
    - Versioning is turned on through the API alone.

## Tests

Tests 1 to 3 are one set of cases that runs against both stores.

| # | Proves | Suite | Task |
|---|---|---|---|
| 1 | A stored file reads back whole and by range; a missing one is not found | `FileStoreServiceTests`, `ObjectStoreServiceTests` | 1, 10 |
| 2 | Only staged files are taken, and the staged file goes only once the store has it | the same | 2, 10 |
| 3 | A second delete succeeds; a delete that fails is reported | the same | 5, 10 |
| 4 | A large original goes up in parts and arrives intact, with a non-English file name | `ObjectStoreServiceTests` | 10 |
| 5 | A missing marker stops that Library alone, and nothing is written to the wrong bucket | `ObjectStoreStateTests` | 11 |
| 6 | An Unreachable Object store fails in time, other Libraries work, and access returns by itself | `ObjectStoreStateTests` | 11 |
| 7 | Import, edit and purge: every file is on the Object store, none on the server, and none after the purge | `ObjectStoreLibraryTests` | 10 |
| 8 | An import in an outage fails with "Storage error" and leaves nothing; the file imports afterwards | `ObjectStoreLibraryTests` | 12 |
| 9 | After a failed commit the old edited images are served. An outage makes a render wait and drops no image | `EditRenderServiceTests` | 3, 13 |
| 10 | A request for a version that was just replaced gets the current one | `ContentViewControllerTests` | 3 |
| 11 | After a refresh whose commit fails, the old Preview is served | `ExternalFolderRefreshTests` | 3 |
| 12 | No Face image is written in a transaction, and unused ones are deleted | `FaceRecognitionServiceTests` | 4 |
| 13 | A purge whose delete fails keeps the asset marked, and the next one finishes it | `PurgePipelineServiceTests` | 6 |
| 14 | A Watch folder keeps its file if the stored original is missing or has another size | `WatchFolderDeletionTests` | 7 |
| 15 | An incomplete Object store in the config stops the start and names the key | `StartupConfigTests` | 9 |
| 16 | A Library needs a Storage choice, and a failed check creates nothing | `LibraryActionControllerTests`, `SetupFormControllerTests` | 15 |
| 17 | An upload is refused while the Library is Unreachable | `ImportControllerTests` | 17 |
| 18 | Content of an Unreachable Library is a `503` that is not cached, after the access checks | `ContentViewControllerTests` | 14 |
| 19 | A change of a Library's state reaches that Library's open sockets alone, and a new socket is told the state at once | `ProgressWsActorTests` | 17 |

The bundles that run without Docker use an Object store at a closed port. The Storage field, the grey tiles and the
notices are checked in the browser.

## Follow-up plans

Each needs a plan of its own:

- **Database backup, next.** Automatic, encrypted and with a tested restore, for SQLite and PostgreSQL. Without the
  database, the files of a Library have no folders, albums, people or Edits. Have it before an Object store holds photos
  that are nowhere else.
- **Moving a Library to another Storage**, by the operator, with the server stopped: copy, check every file, switch.
- **A report of files without rows and rows without files.** It deletes nothing.

## Out of scope

- A local cache or copy, and links that lead the browser to the Object store.
- Encrypting files before they are uploaded.
- Object stores that are added or edited in the app.
- Imports that survive a restart.
