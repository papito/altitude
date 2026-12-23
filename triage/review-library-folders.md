# Folder management (Library folders)

Review of commit `30cc7aad`. Scope: the folder tree of a Library (model, storage, add, rename, move, delete, restore,
counts, the tree routes, the explorer's tree, drag and drop, the Move to folder dialog), and where it meets imports,
Watch folders and External folders. The scanning and recovery machinery was left to the Watch/External review, and the
search to the Search review, apart from the folder filter's contract.

How each finding is known is stated on it. Everything run was on SQLite; no PostgreSQL test was run (not allowed).

## 1. Executive summary

The server side of folders is in good health. The rules are few and each has one home: one turn for every writer of
the tree (`FolderService.lockTree`), one place that decides what an add does with a name (`decided`), one fold for
names (`NameKey`), counts computed from the assets on every read rather than stored. The triage invariant ("nothing of
Browse under a Triaged folder") held against every sequence of delete, restore, move, adopt and import I could
construct by reading, and the suite that covers it (`FolderServiceTests`, 2,700 lines) is unusually thorough about
concurrency and the Trash. I found no data loss and no permission or Library-scoping hole.

What I did find sits at the edges that the tests do not reach:

- **One statement makes folders slow on SQLite, the default engine, exactly when a Library has just grown** (LF-1).
  The read of a folder's subtree is planned as a scan of every folder of the Library for each folder it returns until
  SQLite has statistics for the table, which it refreshes at most once an hour. With 5,052 folders a click on the top folder took
  6.6 s in the running app, with 20,202 it took 127 s, and four such clicks used up the read connections and the folder
  tree answered HTTP 500. A two-line change of the join removes it.
- **Nothing bounds the depth of the tree, and the tree is assembled by recursion** (LF-2). One upload request with a
  9,000-segment path left a Library's folder tree and Move to folder dialog answering HTTP 500 for every account.
- **Two name rules disagree at the seams**: a directory of an External folder whose name starts or ends with a space
  can never be followed after a move (LF-3), and the root folder's stored name, "root", is silently reserved at the
  top level, with an HTTP 500 for an External folder of that name (LF-4).

The frontend works as its guides say (I drove add, rename, delete and drags in a headless browser). Its gaps are
about access rather than correctness: a branch folder cannot be opened and no folder can be moved without a pointer (LF-5),
and after the folder on show is deleted the grid keeps its recycled assets as if they were live (LF-6). The explorer
builds 17 DOM elements for every folder up front, which READINESS already records in general terms; I add the numbers.

## 2. Architecture overview

**Storage.** One table, `folder`: `parent_id` (the root is its own parent), `name` with its `name_key`, and three
flags or references that carry all the state: `is_recycled` (a delete only marks), `is_triaged` (a Triaged folder,
cleared one way by `enterBrowse`), `external_folder_id` (a mirror of a directory, which no user write may touch).
`folder_02 (repository_id, parent_id, name_key)` keeps a name unique among siblings, live or recycled. Folders are not
directories: a managed asset's file is stored by its ID, so moving or renaming a folder touches no file. Only an
External folder's folders mirror a disk, and only its scans write them.

**Service.** `FolderService` (737 lines) owns the tree; `LibraryService` owns whatever also writes assets (folder
delete, restore, asset moves, sort, the External placement). Every writer takes the tree's turn, an advisory lock per
Library, before it reads what it decides on, and a name's turn before it reads the holder of a name. That replaces row
locks on folders altogether and is why there is no lock-order rule for folder rows. On SQLite the turns are no-ops, as
the one write connection serializes writers.

- **Add**: `parentOfAdd` refuses the parent, `decided` says what the name's holder does to the add: nothing (new),
  restore (a recycled folder of the name), adopt (a Triaged folder, for an add in Browse), or refuse.
- **Rename, move**: `claimName` takes the name from a recycled holder, which "moves aside" under a key no name folds to
  and keeps its visible name; a move checks the destination's ancestors under the turn.
- **Delete**: `LibraryService.deleteFolderById` marks the folder and its live subtree recycled and recycles their
  assets through the ordinary `recycleAssets`, so stats, memberships, covers and the asset Permission rules apply.
- **Restore**: there is no restore of a folder. Restoring an asset restores its folder and each folder above it
  (`restoreRecycled`), numbered ("Trips (2)") if the name was taken meanwhile.
- **Sweep**: `deleteSpent` deletes recycled folders that nothing refers to, at startup and daily.
- **Reads**: `getTree` loads every folder of the Library, counts assets by folder in one statement, and assembles and
  sorts the tree in memory. `getChildrenRecursive`, `getPaths` and four maintenance statements are recursive SQL.

**Routes.** `GET /api/folder/r/:repoId/tree` (any account of the Library; a Guest is refused `triaged=true`), and the
htmx routes of `FolderActionController` for the dialogs and for add, rename, move and delete, all under Organize.
Asset moves are `PUT /api/asset/.../move` (a drop) and `POST /htmx/batch/.../move` (the Move to folder dialog, picked
assets or a whole search, optionally into a new folder made in the same transaction).

**Frontend.** `js/common/folder-tree.js` builds the whole tree from the JSON and rebuilds it after every folder
operation; after every asset mutation it reads the JSON again and patches counts in place unless the shape changed.
`js/models/folder.js` owns expansion. `js/dragdrop/folders.js` turns a drop into `folderMoved` or `assetMoved`.
The Move to folder dialog is server-rendered with a tree of its own and a client-side filter.

**Where the complexity lies.** (1) Names in the Trash: a recycled folder keeps its sibling name until someone needs
it, which gives `decided`, `claimName`, `takeName`, `moveAside`, `restoreRecycled` and `freeNumberedName` their many
cases. (2) The triaged flag and `enterBrowse`, called from seven kinds of write. (3) Three kinds of folder (managed,
Triaged, External mirror) sharing one table and one name space. (4) On the client, the interleaving of reloads, count
refreshes and the External follower's polling in `folder-tree.js`.

## 3. Bugs and correctness concerns

### LF-1 — On SQLite, reading a folder's subtree scans every folder of the Library for each folder read

- **Severity**: High. **Confidence**: high. **Confirmed by test and by running the app.**
- **Where**: `altitude/src/altitude/core/dao/jdbc/FolderDao.scala:300-330` (`getChildrenRecursive`, the recursive arm
  at 312-319). Callers: `altitude/src/altitude/core/service/SearchService.scala:149-160` (every folder-scoped search
  request and page), `altitude/src/altitude/core/service/LibraryService.scala:392` (folder delete, under the tree's
  turn and the write connection) and `:288`, `altitude/src/altitude/core/service/WatchFolderService.scala:375` (the
  Delete folder dialog). Statistics: `altitude/src/altitude/core/transactions/TransactionManager.scala:466-478` and
  `:599-603`, `altitude/src/altitude/core/Altitude.scala:376`.
- **Problem**: the recursive arm is `FROM folder f JOIN children c ON f.parent_id = c.id WHERE f.repository_id = ? …`.
  With no statistics for `folder`, or with statistics taken while it held about 150 rows or fewer, SQLite puts `f`
  in the outer loop, found by `folder_02 (repository_id=?)`, and the recursion row inside it:

  ```
  RECURSIVE STEP
    SEARCH f USING INDEX folder_02 (repository_id=?)
    SCAN c
  ```

  So each folder the statement returns costs a pass over all folders of the Library: N × D row visits for a subtree
  of D folders in a Library of N, and more for a deep chain, where each visit also scans the growing `visited` text. Once
  `sqlite_stat1` describes a larger table the plan becomes `SCAN c` / `SEARCH f USING INDEX folder_03 (parent_id=? AND
  is_recycled=?)` and the cost is D lookups. The statistics come from `PRAGMA optimize`, run as the write connection
  opens, hourly and at shutdown, and SQLite analyzes a table again only when its row count has changed tenfold. So the
  slow plan holds from the moment a Library's folders grow (a first import of a directory tree, the first scan of an
  External folder) until the next hourly run or a restart. SQLite has no read time limit (READINESS records that), so
  each such read holds one of the four read connections (`reference.conf:58`) until it ends.
- **Failure scenario** (scratch instance, fresh SQLite database, an empty Library, folders added through the Add
  folder route under one top-level folder "Photos", 100 subfolders in each of its folders):

  | Folders in the Library | `GET /htmx/search/r/:repoId?folderId=<Photos>` | Delete folder dialog for Photos | Unscoped search |
  |---|---|---|---|
  | 2,022 | 1.1 s | 0.55 s | 0.003 s |
  | 5,052 | 6.6 s | 3.3 s | |
  | 20,202 | 126.8 s | | |
  | 20,202, after a restart (statistics written) | 0.23–0.34 s | 0.13 s | |

  With 20,202 folders and four searches of Photos in flight (sent at once with `curl`), `GET /api/folder/.../tree`
  answered **HTTP 500 after 30 s**
  (`SQLTransientConnectionException: sqlite-read - Connection is not available, request timed out after 30000ms`), and
  an unscoped search took 25 s. A delete of such a folder in that window runs the same statement while it holds the
  write connection, so every import, move and sort of every Library waits for it.

  Test, added to `FolderServiceTests` (reverted), run with `env -u JAVA_HOME make test-focused-sqlite`:

  ```scala
  test("Reading a subtree does not cost the Library's folders for each folder read", Focused) {
    val folders = testApp.service.folder
    val repoId = testContext.repository.persistedId
    val photos = folders.add("Photos")
    val insert = "INSERT INTO folder (id, repository_id, name, name_key, parent_id) VALUES (?, ?, ?, ?, ?)"
    def addBelow(tops: Range): Unit = testApp.txManager.withTransaction {
      for (i <- tops) {
        val topId = java.util.UUID.randomUUID.toString
        update(insert, topId, repoId, s"Top $i", s"top $i", photos.persistedId)
        for (j <- 0 until 100) update(insert, java.util.UUID.randomUUID.toString, repoId, s"Kid $j", s"kid $j", topId)
      }
    }
    def timed(): (Int, Long) = {
      val started = System.nanoTime
      (folders.getChildrenRecursive(photos.persistedId).size, (System.nanoTime - started) / 1000000)
    }
    addBelow(0 until 10); println(s"PROBE4 ${timed()}")
    addBelow(10 until 20); println(s"PROBE4 ${timed()}")
    addBelow(20 until 40)
    val (read, millis) = timed(); println(s"PROBE4 ${(read, millis)}")
    read shouldBe 4040
    (millis < 500L) shouldBe true
  }
  ```

  Observed: `PROBE4 (1010,182)`, `PROBE4 (2020,670)`, `PROBE4 (4040,2696)`, then
  `false was not equal to true`: the time quadruples as the folders double. `EXPLAIN QUERY PLAN` in the same
  test printed the plan above. A chain 2,000 folders deep took 72 s to read and 79 s to delete.
- **Impact**: on a new or freshly grown SQLite Library, opening a folder with many folders below it takes seconds to
  minutes, a few such requests stall every read of the instance, and a folder delete stalls every write. A smaller
  steady case remains afterwards: statistics taken at up to about 150 folders keep the slow plan until the table has
  grown tenfold (0.2–0.6 s for each read at 1,400–2,000 folders).
- **Recommendation**: fix the join order rather than rely on statistics. SQLite never reorders a `CROSS JOIN`:

  ```sql
  SELECT f.* …
    FROM children c
   CROSS JOIN folder f
   WHERE f.parent_id = c.id
     AND f.repository_id = ? AND f.is_recycled = ? AND f.id <> f.parent_id …
  ```

  I tried exactly this in `FolderDao` (reverted): the test above read the 4,040 folders in 22 ms instead of 2,696 ms,
  and the four existing tests of hierarchy, cycles and delete that I tagged passed on SQLite. In a scratch database
  without statistics, 13,100 folders with a 3,000-deep chain among them were read in 0.13 s. The form is standard SQL,
  but I could not run it on PostgreSQL. Add a plan test beside it, as `SearchPlans` has for the searches. The other
  five recursive statements climb by `(id, repository_id)` and plan well without statistics (checked with
  `EXPLAIN QUERY PLAN` and timings).
- **Effort**: S.

### LF-2 — The tree has no depth limit and is assembled by recursion: one upload can break a Library's folder tree

- **Severity**: Medium. **Confidence**: high. **Confirmed by running the app.**
- **Where**: `altitude/src/altitude/core/service/FolderService.scala:583-598` (`assembleTree`),
  `altitude/src/altitude/core/routes/api/FolderController.scala:38-52` (`toJson`),
  `altitude/src/altitude/core/util/RelPath.scala:18-26` (no bound on the number of names),
  `altitude/src/altitude/core/routes/web/ImportController.scala:80-90`,
  `altitude/src/altitude/core/service/FolderService.scala:235-250` (`ensurePath`); `addOrAdopt` and `move` set no limit
  either.
- **Problem**: a folder may be at any depth. `ensurePath` makes a folder for every name of an uploaded file's relative
  path, which the client chooses, and `getTree` and `getDestinationTree` recurse once per level on the request's
  thread.
- **Failure scenario**: as an account with Import and Organize, open an upload into the root folder and send one file
  with `relPath` = `Deep9000/d/d/…/d/4.jpg`, 9,000 names (`POST /import/r/:repoId/imports/:id/files?relPath=…`, a 36 KB
  URL, answered 200, the file imported). From then on:

  ```
  GET /api/folder/r/:repoId/tree                    -> HTTP 500
  java.lang.StackOverflowError
      at altitude.core.service.FolderService.assembleTree(FolderService.scala:589) …
  GET /htmx/folder/r/:repoId/dialogs/move-to-folder -> HTTP 500
  ```

  A chain of 3,000 was still served on this machine (macOS, arm64). In a test thread with a 1 MB stack, the default on
  Linux x86-64, `getTree` overflowed at 2,000 levels and not at 500. The same chain can be built with Organize alone,
  by repeated adds.
- **Impact**: the explorer's tree fails to load for every account of the Library and no folder can be chosen for a
  move; by reading, the grid's folder paths go with the tree. The way out is a `DELETE` of the chain's top folder by its ID, which
  the page cannot show any more. No data is lost. It takes an account trusted with Import and Organize, or a client
  bug, so this is a robustness and denial-of-service concern, not a breach.
- **Recommendation**: refuse a folder deeper than a fixed number of levels (64 would be generous) in the one place
  each writer passes: `parentOfAdd` for adds, `ensurePath` for imports and scans, `move` for the moved subtree's
  depth. That also bounds the `visited` text of the SQLite recursions, which grows with the square of the depth. An
  iterative `assembleTree` alone would move the limit to the JSON writer and the browser.
- **Effort**: S to M (the move needs the depth of the subtree it carries).

### LF-3 — Assets cannot follow files moved within an External folder's directory whose name starts or ends with a space

- **Severity**: Medium. **Confidence**: high. **Confirmed by test.**
- **Where**: `altitude/src/altitude/core/service/FolderService.scala:291-295` (`respell`) against `:514-515` (`named`
  trims); the caller `altitude/src/altitude/core/service/LibraryService.scala:971-978` (`mirrorOf`), used by
  `placeExternalAssets` (`:931`) and `returnExternalAsset` (`:998`).
- **Problem**: an import mirrors the directory `" Favorites"` as the folder "Favorites", since `named` trims. When a
  file is later moved into that directory or renamed inside it, `mirrorOf` sees that the folder's name is not the
  directory's and calls `respell(mirror, " Favorites")`, whose `require` compares name keys of the untrimmed name and
  fails. The whole placement is rolled back.
- **Failure scenario**, added to `ExternalFolderMoveTests` (reverted), `env -u JAVA_HOME make test-focused-sqlite`:

  ```scala
  test("A file moved into a directory whose name starts or ends with a space follows it", Focused) {
    val dir = directory()
    image(dir, " Favorites/a.png", size = 40)
    image(dir, "b.png", size = 41)
    image(dir, "Trips /c.png", size = 42)
    image(dir, "Trips /d.png", size = 43)
    val archive = external(dir)
    scanTwice(archive) shouldBe ScanResult.Scanned(4)
    val b = assetAt(archive, "b.png")
    val d = assetAt(archive, "Trips /d.png")

    move(dir, "b.png", " Favorites/b.png")
    move(dir, "Trips /d.png", "Trips /e.png")
    for (_ <- 1 to 4) scanAndSettle(archive)
    originalsOf(archive)(b.persistedId) shouldBe " Favorites/b.png"
    originalsOf(archive)(d.persistedId) shouldBe "Trips /e.png"
  }
  ```

  Observed: `"[]b.png" was not equal to "[ Favorites/]b.png"`, with these lines logged at WARN on every scan:

  ```
  Asset [...] cannot go with its file in External folder [...] from b.png to  Favorites/b.png:
    java.lang.IllegalArgumentException: requirement failed: [ Favorites] is another name than [Favorites]
  Asset [...] cannot go with its file in External folder [...] from Trips /d.png to Trips /e.png:
    java.lang.IllegalArgumentException: requirement failed: [Trips ] is another name than [Trips]
  ```
- **Impact**: the asset keeps pointing at a path that no longer exists. By the existing test "A move to a path without
  an available Library folder leaves the asset in place and allows other moves", such an asset puts the External
  folder on a Removal hold a day later, for an Admin to decide; I did not run that day forward for this case. A
  leading space is a common trick to sort a directory first, and a rename of one file inside such a directory is
  enough. A return of a Recoverable asset into such a directory goes through the same `mirrorOf`.
- **Recommendation**: have `respell` judge and store the name as `named` would. With `mirror.copy(name = name.trim)`
  and no write when the name is unchanged, the test above passed, and so did the existing "Changing only the case or
  accents in a path…" (tried, reverted). Better still, give `FolderService` one function for "the folder name of this
  directory name" and use it in `ensureChild`, `isNameOfExternal` and `mirrorOf`, so the three cannot drift.
- **Effort**: S.

### LF-4 — The root folder's stored name, "root", is reserved at the top level, and an External folder of that name is an HTTP 500

- **Severity**: Medium. **Confidence**: high. **Confirmed by test and by running the app.**
- **Where**: `altitude/src/altitude/core/service/RepositoryService.scala:86-92` and
  `altitude/src/altitude/core/FieldConst.scala:164` (the root is stored as "root", its own parent);
  `altitude/resources/migrations/sqlite/all.sql:570` and `postgres/all.sql:233` (`folder_02`);
  `altitude/src/altitude/core/dao/jdbc/FolderDao.scala:129-139` (`getChild` leaves the root out);
  `altitude/src/altitude/core/service/FolderService.scala:105-111` (`decided`), `:205-209` (`requireFree`),
  `:262-282` (`externalName`, `addExternal`);
  `altitude/src/altitude/core/routes/web/partial/ExternalFolderController.scala:687-693` (`saving`).
- **Problem**: the root's row holds the key `(repository, root, "root")` in `folder_02`, which is also the key of a
  top-level folder named "root" in any case or width. Every check of a name reads through `getChild`, which never
  returns the root, so each check passes and the insert or update then fails on the index. The code knows of it in
  one place only, a comment in `LibraryService.sortInto` ("or held by the root").
- **Failure scenario**: in a new Library with no folders, Add folder "Root" at the top level answers "A folder with
  this name already exists here" (run in the app). In a test added to `FolderServiceTests` (reverted, passing, so
  each line is what happens today):

  ```scala
  test("A top-level folder cannot be named as the root folder is stored", Focused) {
    val folders = testApp.service.folder
    val root = testContext.repository.rootFolderId
    // The check a refused form runs finds nothing against the name
    folders.requireAddable(List("Root"))
    childrenOf(root) shouldBe Nil
    // Yet no folder of the name can be added, renamed or moved to the top level
    intercept[DuplicateException](folders.add("Root")).message shouldBe None
    val parent = folders.add("Parent")
    val inner = folders.add("root", parentId = parent.id)
    intercept[DuplicateException](folders.move(inner.persistedId, root))
    intercept[DuplicateException](folders.rename(parent.persistedId, "ROOT"))
    // An import of a directory "root" into the root folder fails each of its files
    intercept[DuplicateException] {
      testApp.txManager.withTransaction {
        folders.lockTree()
        folders.ensurePath(root, Seq("root"))
      }
    }
    // The name check of an External folder passes it
    folders.externalName("Root") shouldBe "Root"
  }
  ```

  And in the app, `POST /htmx/external-folders/r/:repoId/add` with `{"name":"Root","path":"<a directory>"}` answers
  **HTTP 500** with the stack of `altitude.core.DuplicateException` from `BaseService.add`: `topName` passed the
  name, and `saving` catches a `ValidationException` alone.
- **Impact**: a user is told that a folder exists which no list shows; every file of an uploaded or watched directory
  named "root" (or "Root", "ROOT") sorted into the root folder fails with a reason about a taken name; an Admin
  naming an External folder "Root" gets a server error.
- **Recommendation**: take the root out of the name space instead of teaching every check about it: give its row a
  `name_key` that no name folds to, as `moveAside` does for recycled folders (folded keys are lower case, so any key
  with an upper-case letter is free). `FolderDao.add` writes the key from the model, so it needs the one exception
  there or a key passed by `RepositoryService`. Then delete the "held by the root" clause.
- **Effort**: S.

### LF-5 — A branch folder cannot be opened, and no folder moved, without a pointer

- **Severity**: Medium for keyboard users, Low otherwise. **Confidence**: high. **Confirmed by running the app.**
- **Where**: `altitude/static/js/common/folder-tree.js:418-445` (`_buildFolderIconCtrl`), `:493-500`
  (`_buildFolderNameEl`), `:341-360` (the root row), `:556-588` (`_folderActions`);
  `altitude/static/js/dragdrop/folders.js`.
- **Problem**: a folder's results are opened by its name, a `<span>` with no `tabindex` and no role. A leaf's icon
  button opens it too, but a branch's icon button only expands it, and the root's icon is an `<i>`. In the browser the
  focusable controls of a branch row were the ⋯ trigger, its menu items and "Subfolders of …"; the name's `tabIndex`
  was -1. The only keyboard path to a branch folder's assets is ⋯ → Search here → the search panel, which is disabled
  while the folder counts as empty. A folder can be moved only by dragging: the menu has Add folder, Rename and
  Delete. The tree's elements carry no tree roles either.
- **Impact**: keyboard and assistive-technology users cannot browse by folder beyond leaves and cannot reorganize
  folders at all. By reading, a pointer user must open the destination's branch before starting a drag, as a hover
  opens nothing.
- **Recommendation**: make the name a `<button>`, and add "Move to…" to the
  folder menu, reusing the Move to folder dialog's tree, which is keyboard-complete, with the folder's own subtree
  left out as External folders are.
- **Effort**: M.

### LF-6 — After the folder on show is deleted, the grid keeps its recycled assets as live cells

- **Severity**: Low. **Confidence**: high. **Confirmed by running the app** (headless Chrome, then the drop's request).
- **Where**: `altitude/static/js/listeners/folders.js:71-86`; the consequence through
  `altitude/src/altitude/core/routes/api/AssetController.scala:18-35` and
  `altitude/src/altitude/core/service/LibraryService.scala:517` (`isRecycled = None` takes assets out of the Trash).
- **Problem**: `docs/ui/explorer.md` says a folder's delete "leaves the results on show", and it does: the listener
  reloads the nav and the tree and nothing else. The cells then show assets that are in the Trash, and nothing says so.
  The same listener leaves the album, Location and People counts and the Sequences to curate as they were;
  `triage/bugs.md` records that for the Locations alone.
- **Failure scenario**: open folder "Viewed" (2 assets), delete it from its menu. The snackbar says "Folder "Viewed"
  deleted", the row is gone, and the grid still shows both cells. Drag one onto another folder: the request the drop
  sends, `PUT /api/asset/.../move`, answered `{"restored":["bb5c…"],"moved":1,…}`, and the asset is live again in that
  folder, out of the Trash, while its sibling stays recycled.
- **Impact**: confusing rather than harmful: nothing is lost, but the page shows deleted assets as present and lets
  the user partly undo the delete without meaning to.
- **Recommendation**: after a folder delete, run the search on show again where its folder is the deleted one or one
  below it (the tree before the reload says so), and call `refreshCounts` in place of the two reloads, which also
  closes the triage note.
- **Effort**: S.

### LF-7 — The Delete folder dialog does not say how much it deletes, and a refusal speaks of "selected assets"

- **Severity**: Low. **Confidence**: high. **Confirmed by reading** (the dialog's text also seen in the app).
- **Where**: `altitude/views/htmx/delete_folder_dialog.scala.html:19`;
  `altitude/src/altitude/core/service/LibraryService.scala:383-400`;
  `altitude/src/altitude/core/service/AssetRules.scala:25`;
  `altitude/static/js/common/folder-tree.js:576-584`.
- **Problem**: the dialog says "Delete "X" and all its subfolders? Their assets will be moved to the Trash." for an
  empty folder and for one holding 50,000 assets alike. In Browse with "Show triaged items" off it also takes the
  Triaged folders below, which the tree does not list, and their triaged assets, which the row's number does not
  count. Each asset is then judged by `AssetRules`: a triaged one takes a Curate Permission, so an account with
  Organize and Recycle but no Curate is refused with "You can't move 3 selected assets to Trash." over assets it never
  selected and may not see. The menu disables Delete by Recycle and the row's count alone, so it is enabled there, and
  disabled for an account with Curate all but no Recycle over a folder of triaged assets that the server would let it
  delete.
- **Recommendation**: count in the dialog, as the Batch op confirmation does (`countByFolder` over the subtree, sorted
  and triaged apart), name the hidden Triaged folders where there are any, and word the refusal for a folder.
- **Effort**: S.

### LF-8 — Small things

All Low, each **confirmed by running the app** unless marked.

- A `DELETE` of a folder that is in the Trash already answers 200 and the page announces the delete again;
  `deleteFolderById` asks `requireManaged` but not `requireLive`
  (`altitude/src/altitude/core/service/LibraryService.scala:389`). The dialog's Delete button has no `hx-sync` or
  `hx-disable`, unlike the other confirming dialogs, so a second press sends a second request (by reading).
- The rename and delete dialogs render for the root folder, showing the name "root" that no page is meant to show
  (`altitude/src/altitude/core/routes/web/partial/FolderActionController.scala:29-58`); the submits are refused.
- `htmxMoveFolder` does not validate its two IDs (`FolderActionController.scala:141-156`): a non-UUID is echoed in the
  400's text ("Destination folder ID not-a-uuid⏎forged does not exist") and written to the log at DEBUG by
  `FolderService.move` (`FolderService.scala:677`), a line break included. `BaseController.uuid` and `uuidOf` exist
  for this and the asset routes use them. The IDs in 409 messages are already in `triage/bugs.md`.
- A name of a no-break space alone is accepted and shows as an empty row: `trim` strips ASCII white space only
  (`FolderService.scala:515`). A zero-width space is refused.
- `respell` stores a directory's name as the disk spells it, so an NFD name from macOS is stored unnormalized, against
  the rule that a stored name is the one `validName` answers (`docs/organizing.md`, **Do**). The existing test expects
  it, and nothing compares by the name, so it only matters as a rule with an exception nobody wrote down (by reading).

## 4. Improvement opportunities

- **Resolve a folder's scope once, as IDs.** Even with the good plan, a search of a folder above 20,000 others took
  0.23–0.34 s on an empty Library against 3 ms unscoped: `withResolvedFolderScope` reads whole folder rows, with their
  `visited` text on SQLite, apparently twice for one search request (a search took twice the Delete folder dialog's
  one read), and then binds 20,000 IDs. A
  `descendantIds` that selects the ID alone, called once per request, or the recursion as a subquery of the search,
  would remove most of it. Effort S to M.
- **Build the explorer's rows lazily.** Already known in general: READINESS says "the folder tree and the album and
  Location lists come back whole" [MEDIUM]. The numbers, with 20,207 folders in headless Chrome: the JSON is 3.9 MB and
  the server needs 0.12 s, but the page builds 343,513 DOM elements, 17 for each folder, a context menu with its items
  among them, in 5.3 s, and does so again after every folder add, rename, move and delete (6.3 s from pressing Delete
  to the snackbar). A count refresh is 0.2 s. The Move to folder dialog lists the same folders in 121,658 elements
  that parse and lay out in 55 ms, as its closed branches are `hidden`. Building a branch's children when it first
  opens, and one shared menu, would bring the explorer to the same order of magnitude. Effort M.
- **One function for "a directory's folder name"** (see LF-3), and one definition of a folder's depth (LF-2).

**Worth preserving**

- The tree's turn in place of row locks on folders, taken before the first read, with the name turns under it. It
  makes every writer's reasoning local, and `docs/concurrency.md` states it precisely.
- `decided` and `parentOfAdd` as the single place of the add rules, shared by the add, the batch add, the move's new
  folder and the check of a refused form.
- Counts computed from the assets on each read. There is no counter to drift, and every count test passes by
  construction.
- A delete that only marks, with restore-by-asset and the "move aside" key, so a deleted folder never blocks a name
  and never loses its own.
- The `Acyclic` guard on recursive reads, and the sweep's "ask every foreign key" test that reads the catalog.
- `NameKey` and `SortKey` as the one fold and the one order, mirrored once in the browser.
- The Move to folder dialog's markup, light enough for thousands of rows, and its unit tests of the rendered form.
- Folder names reach the page as text everywhere I looked: a folder named `<img src=x onerror=…>` went through the
  tree, the rename and delete dialogs and the snackbar without running.

## 5. Testing gaps

- No test reads a folder statement's plan or its cost at size. `FolderServiceTests` counts statements for the sweep
  only, and `SearchPlans` covers the searches. A plan test of `getChildrenRecursive` on a database without statistics
  would have caught LF-1.
- No test names a top-level folder, an imported directory or an External folder "root" (LF-4).
- No External folder test has a directory name with outer spaces, in a move, a rename or a return (LF-3); the case
  and accent test covers respelling only where trimming changes nothing.
- No test builds a tree deeper than about ten levels, in the service, the tree route or the Move to folder dialog
  (LF-2).
- No controller test deletes a folder twice, or sends the folder move a malformed ID.
- No test deletes a folder as an account that holds Recycle without Curate, over triaged assets in it or in a Triaged
  folder below it, nor checks what the refusal says (LF-7).
- On the client, `folder-menu.test.mjs` covers the menu and expansion; nothing covers what follows `folderDeleted`
  (LF-6) or that every row's opening control is focusable (LF-5).
- The folder JSON has no test with a few thousand folders that would notice a regression in its size or time.

## 6. Recommended priorities

1. **LF-1**: rewrite the recursive arm's join and add a plan test. A few hours, and it removes the one way I found to
   make a healthy SQLite instance unresponsive in ordinary use.
2. **LF-4** and **LF-3**: two small name fixes, each with the test above as its red test.
3. **LF-2**: a depth limit in the three writers.
4. **LF-6** with the triage note on Location counts: one listener change.
5. **LF-5**: a focusable name and a "Move to…" menu item, then the lazy rows of the explorer if Libraries with
   thousands of folders are expected.
6. LF-7 and LF-8 as they are touched.

## 7. Remaining uncertainties

- **PostgreSQL.** Nothing here was run on it. LF-1 comes from SQLite's planner; PostgreSQL runs a recursion level by
  level and may or may not use `folder_03`, which I could not check. The lock order of the folder writers was reviewed
  by reading against `docs/concurrency.md` only; I found nothing wrong.
- **The hourly `PRAGMA optimize`.** I did not wait an hour in the app. That statistics end the slow plan was observed
  across a restart of the scratch instance (126.8 s before, 0.3 s after, `sqlite_stat1` written in between), and the
  conditions under which SQLite analyzes again were measured with the `sqlite3` module on the same schema and
  statement, not in the app.
- **LF-3's Removal hold** is inferred from an existing test of another unfollowable move, not run for this case.
- **The Move to folder dialog and the Move to menu** were not driven in a browser: I read the code and measured the
  dialog's markup. The dialog's keys, the filter box and the Recent destinations rest on their unit tests.
- **The explorer's interleaving** of reloads, count refreshes and the External follower was read, not exercised
  under concurrent requests.
- **Stack sizes** differ by platform, so the depth at which LF-2 fails is between 500 and 2,000 at 1 MB and between
  3,000 and 9,000 on this machine; I did not bisect further.
- **Watch folders**: that a deleted destination pauses its Watch folder, and what the dialog promises about it, was
  left to the Watch/External review.

**What was run.** SQLite focused tests (`make test-focused-sqlite`) with probe tests in `FolderServiceTests` and
`ExternalFolderMoveTests`; timing experiments in Python's `sqlite3` on a copy of the `folder` schema; a scratch
instance on port 8105 with a SQLite database under the scratch folder, driven by `curl` and by an isolated headless
Chrome over the DevTools protocol (tree render times, rename, delete, folder drags, focusability). Two trial fixes
(the join in `FolderDao`, the trim in `respell`) were applied, tested and reverted.

**Cleanup.** Every experiment is reverted and `git status --short` prints nothing; the scratch instance and the
headless Chrome are stopped; the worktree's Mill daemon is shut down; the original branch is checked out again.
