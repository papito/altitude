package altitude.core.integration

import altitude.test.TestContext
import java.time.Duration
import java.time.Instant
import java.util.UUID
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.IllegalOperationException
import altitude.core.RequestContext
import altitude.core.models.Asset
import altitude.core.models.Folder
import altitude.core.models.ImportSource
import altitude.core.models.LibraryChange
import altitude.core.models.Person
import altitude.core.models.Undone
import altitude.core.models.WatchFolder
import altitude.core.service.UndoService
import altitude.core.util.SearchQuery

/** The Undo of each operation that has one: what it puts back, what it leaves alone, who can use it, and for how long */
@DoNotDiscover class UndoServiceTests(override val testApp: Altitude) extends Stacks {
  private def library = testApp.service.library
  private def folders = testApp.service.folder
  private def undos = testApp.service.undo

  /**
   * An operation on the assets given, which answers the change that it made, and what may become of one of them `since`.
   * `prepare` changes the assets before the operation.
   */
  private case class Operation(
      name: String,
      run: Set[String] => LibraryChange,
      since: List[(String, Asset => Unit)] = Nil,
      prepare: List[Asset] => Unit = _ => ())

  /**
   * In a folder, an asset that is in an album and at a Location, with the Face that is the cover of a Person, and a Stack of
   * three. In Triage, two assets of a Sequence, and one in a Triaged folder.
   */
  private class Fixture {
    private val folder = folders.add(s"Trip ${UUID.randomUUID}")
    val held: Asset = testContext.insertAssetIn(folder)
    private val album = testApp.service.album.add(s"Best ${UUID.randomUUID}")
    private val location = testApp.service.location.addLocation(s"Lisbon ${UUID.randomUUID}", 38.7, -9.1)
    testApp.service.album.addAssets(album.persistedId, ids(held))
    testApp.service.location.addAssets(location.persistedId, ids(held))
    testContext.addTestFace(testApp.service.person.addPerson(Person()), held, TestContext.unitVector(1))
    val stack: List[Asset] = List.fill(3)(testContext.insertAssetIn(folder))
    stacked(stack*)
    private val burst = List.fill(2)(testContext.insertAsset(testContext.makeAsset(isTriaged = true)))
    testContext.setAssetSequence(burst, UUID.randomUUID.toString)
    val triaged: Asset =
      testContext.insertAssetIn(folders.add(s"Drafts ${UUID.randomUUID}", fromTriage = true), isTriaged = true)

    /** All seven, the Stack by its primary alone */
    val all: List[Asset] = held :: triaged :: stack.head :: burst
  }

  private def operations: List[Operation] = {
    val List(elsewhere, further) =
      List("Elsewhere", "Further").map(name => folders.add(s"$name ${UUID.randomUUID}").persistedId): @unchecked
    def restore(asset: Asset): Unit = library.restoreRecycledAssets(ids(asset)): Unit
    def recycle(asset: Asset): Unit = library.recycleAssets(ids(asset)): Unit
    def purge(asset: Asset): Unit = testApp.service.purge.purgeSelectedAssets(ids(asset)): Unit
    def moveTo(folderId: String)(asset: Asset): Unit = library.moveAssetsToFolder(ids(asset), folderId): Unit
    def matching(assetIds: Set[String]): SearchQuery = {
      val view = SearchQuery.repositoryView(withTriaged = true)
      val others = testApp.service.search.matchingIds(new SearchQuery(params = view)) -- assetIds
      new SearchQuery(params = view, exceptIds = others)
    }

    List(
      Operation(
        "recycle",
        library.recycleAssets(_).change,
        List(
          "restored" -> restore,
          "restored and recycled again" -> (asset => { restore(asset); recycle(asset) }),
          "moved out of the Trash" -> moveTo(elsewhere),
          "purged" -> purge
        )
      ),
      Operation("recycle of a whole search", assetIds => library.recycleMatching(matching(assetIds), None).change),
      Operation(
        "move",
        library.moveAssetsToFolder(_, elsewhere).change,
        List(
          "moved on" -> moveTo(further),
          "put in the Trash" -> recycle,
          "purged" -> (asset => { recycle(asset); purge(asset) }))
      ),
      Operation(
        "move, of two out of the Trash",
        library.moveAssetsToFolder(_, elsewhere).change,
        prepare = assets => library.recycleAssets(ids(assets.take(2)*)): Unit),
      Operation("move of a whole search", assetIds => library.moveMatching(matching(assetIds), None, elsewhere).change),
      Operation(
        "move to a new folder",
        library
          .moveAssetsToNewFolder(_, s"New ${UUID.randomUUID}", elsewhere, fromTriage = false, isRecycled = None)
          ._2
          .change)
    )
  }

  /** Every row of the Library, but for when each was written */
  private def rows: Map[String, List[String]] =
    testContext
      .rowsOf(RequestContext.getRepository)
      .map((table, rows) => table -> rows.map(_.replaceAll("\\b(created|updated)_at=[^,]*", "")).sorted)

  /** Those of the [[rows]] that name the asset; none once it is marked for purging, as the purge deletes them in its own time */
  private def rowsNaming(asset: Asset): List[String] =
    if (testApp.txManager.asReadOnly(testApp.DAO.asset.isMarkedForPurging(asset.persistedId))) Nil
    else rows.values.flatten.filter(_.contains(asset.persistedId)).toList.sorted

  test("Undo puts the Library back as it was before the change") {

    /**
     * Setup:
     *
     * For each operation, in a Library with one more of each kind of asset (`Fixture`): it takes all seven assets, the Stack by
     * its primary alone, then the last asset of a Stack by itself, and then none. Each time it is undone, and the sweep of spent
     * folders runs. Two of the seven are in the Trash before one of the moves.
     *
     * Assertions:
     *
     * An operation has an Undo exactly when it changes a row of the Library, as it does with all seven. The Undo leaves no asset.
     * Every row is then as it was before the operation, with no folder left of a move that added one.
     *
     * Edge cases:
     *
     * A search finds no asset that a Stack hides, so with that one alone a whole search changes nothing. A move to a new folder
     * has an Undo even with no asset, which takes the folder away.
     */
    for (operation <- operations) withClue(s"${operation.name}: ") {
      val fixture = new Fixture
      operation.prepare(fixture.all)

      for (assets <- List(fixture.all, List(fixture.stack.last), Nil)) withClue(s"${assets.size} assets: ") {
        val before = rows
        val undo = undos.remember(operation.run(ids(assets*)))
        undo.isDefined shouldBe (rows != before)
        if (assets == fixture.all) undo shouldBe defined

        undo.foreach(undos.undo(_).left shouldBe 0)
        folders.deleteSpent()
        rows shouldBe before
      }
    }
  }

  test("Undo leaves what has changed since the operation, and says how many it left") {

    /**
     * Setup:
     *
     * Each operation takes two triaged assets of a folder. One of them is then changed in each of the ways that its row of the
     * table has, once before the Undo begins, and once by a writer that has not committed yet as the Undo comes to that asset.
     *
     * Assertions:
     *
     * The Undo says that one asset is back and one is left. The rows that name the first are as they were before the operation,
     * and those that name the changed one are as the later change left them.
     *
     * Edge cases:
     *
     * An asset in the Trash whose content was imported again meanwhile stays there, and is counted as left.
     */
    def inFolder(): List[Asset] = {
      val folder = folders.add(s"Trip ${UUID.randomUUID}")
      List.fill(2)(testContext.insertAssetIn(folder, isTriaged = true))
    }

    for (operation <- operations; (what, happens) <- operation.since; isUnderWay <- List(false, true))
      withClue(s"${operation.name}, then $what, under way: $isUnderWay: ") {
        val assets @ List(kept, changed) = inFolder(): @unchecked
        operation.prepare(assets)
        val before = rowsNaming(kept)
        val change = operation.run(ids(assets*))
        val undo = undos.remember(change).get

        @volatile var after = List.empty[String]
        @volatile var undone: Option[Undone] = None
        def changeOne(): Unit = { happens(changed); after = rowsNaming(changed) }
        def press(): Unit = undone = Some(undos.undo(undo))
        if (isUnderWay) contend(first = changeOne(), second = press()) else { changeOne(); press() }

        undone shouldBe Some(Undone(change.kind, isUndone = true, back = 1, left = 1))
        rowsNaming(kept) shouldBe before
        rowsNaming(changed) shouldBe after
      }

    val List(kept, copied) = inFolder(): @unchecked
    val undo = undos.remember(library.recycleAssets(ids(kept, copied)).change).get
    testContext.insertAsset(testContext.makeAsset().copy(checksum = copied.checksum))
    undos.undo(undo) shouldBe Undone("recycle", isUndone = true, back = 1, left = 1)
    List(kept, copied).map(now(_).isRecycled) shouldBe List(false, true)
  }

  test("The Undo of a move brings back a folder deleted since, and takes away the one that the move added") {

    /**
     * Setup:
     *
     * An asset is moved out of a subfolder that also holds a second asset. Before the Undo the subfolder is deleted with the
     * folder above it, or is deleted and its name taken, or is deleted for good once the second asset has left it. Then an asset,
     * or none, is moved to a new folder, once of a free name and once of the name of a deleted folder, which is brought back.
     * Before each Undo but one, something changes the new folder from what the move left: an asset or a folder in it, another
     * name or place, a Watch folder or an Import in progress that sorts into it.
     *
     * Assertions:
     *
     * The folder deleted since comes back, with the one above it and as "2024 (2)" where its name is taken, but not the second
     * asset, which was deleted with it. An asset whose folder is gone for good stays where it was moved. The folder that a move
     * added goes to the Trash, the one brought back under its former spelling, only if nothing has happened to it. The asset goes
     * back all the same. The Undo says that it undid nothing where neither the asset nor the folder went.
     *
     * Edge cases:
     *
     * Of two triaged assets that are moved and then sorted, the one from no folder stays, as a sorted asset is always in one, and
     * the one from a Triaged folder takes that into Browse. An asset that goes back to the Trash leaves the folder that was
     * deleted with it there.
     */
    val elsewhere = folders.add("Elsewhere")
    def moveTo(folder: Folder, assets: Asset*): LibraryChange =
      library.moveAssetsToFolder(ids(assets*), folder.persistedId).change
    def undone(change: LibraryChange): Undone = undos.undo(undos.remember(change).get)
    def delete(folder: Folder): Unit = library.deleteFolderById(folder.persistedId)
    def rename(folder: Folder, name: String): Unit = folders.rename(folder.persistedId, name): Unit
    def pathOf(asset: Asset): List[String] = folders.getPath(now(asset).folderId).map(_.name)
    // On no disk, so nothing scans it
    def watchFor(folder: Folder): Unit = testApp.txManager.withTransaction {
      testApp.DAO.watchFolder.add(
        WatchFolder(
          name = "Scanner",
          path = s"/no-such-directory/${UUID.randomUUID}",
          destFolderId = folder.id,
          accountId = testContext.user.persistedId)): Unit
    }

    for (
      (what, top, since, path) <- List[(String, String, (Folder, Folder, Asset) => Unit, List[String])](
        ("deleted", "Trips", (top, _, _) => delete(top), List("Trips", "2024")),
        (
          "its name taken",
          "Tours",
          (top, folder, _) => { delete(folder); rename(folders.add("2025", top.id), "2024") },
          List("Tours", "2024 (2)")),
        (
          "deleted for good",
          "Travels",
          (_, folder, second) => { moveTo(elsewhere, second); delete(folder); folders.deleteSpent() shouldBe 1 },
          List("Elsewhere"))
      )
    ) withClue(s"$what: ") {
      val topFolder = folders.add(top)
      val folder = folders.add("2024", topFolder.id)
      val List(moved, second) = List.fill(2)(testContext.insertAssetIn(folder))
      val change = moveTo(elsewhere, moved)
      since(topFolder, folder, second)
      val secondBefore = rowsNaming(second)

      val back = if (path == List("Elsewhere")) 0 else 1
      undone(change) shouldBe Undone("move", isUndone = back == 1, back, left = 1 - back)
      pathOf(moved) shouldBe path
      folders.getPath(now(moved).folderId).filter(_.isRecycled) shouldBe Nil
      rowsNaming(second) shouldBe secondBefore
    }

    for (
      (what, since) <- List[(String, Folder => Unit)](
        "nothing" -> (_ => ()),
        "an asset in it" -> (moveTo(_, testContext.insertAsset()): Unit),
        "a folder in it" -> (folder => folders.add("Below", folder.id): Unit),
        "renamed" -> (folder => rename(folder, s"${folder.name} again")),
        "moved" -> (folder => folders.move(folder.persistedId, elsewhere.persistedId): Unit),
        "a Watch folder" -> watchFor,
        "an Import in progress" -> (folder => testApp.service.imports.open(ImportSource.Upload, destFolderId = folder.id): Unit)
      );
      isBroughtBack <- List(false, true);
      assets <- List(List(testContext.insertAsset()), Nil)
    ) withClue(s"$what, brought back: $isBroughtBack, ${assets.size} assets: ") {
      val name = s"$what $isBroughtBack ${assets.size}"
      if (isBroughtBack) delete(folders.add(name))
      val (added, move) = library
        .moveAssetsToNewFolder(ids(assets*), name.toUpperCase, elsewhere.parentId, fromTriage = false, isRecycled = None)
      since(added.row)

      val isFolderGone = what == "nothing"
      undone(move.change) shouldBe
        Undone("move", isUndone = isFolderGone || assets.nonEmpty, back = assets.size, left = 0)
      assets.map(now(_).folderId) shouldBe assets.map(_.folderId)
      val folder = folders.getById(added.row.persistedId)
      folder.isRecycled shouldBe isFolderGone
      if (folder.isRecycled) folder.name shouldBe (if (isBroughtBack) name else name.toUpperCase)
    }

    val drafts = folders.add("Drafts", fromTriage = true)
    val loose = testContext.insertAsset(testContext.makeAsset(isTriaged = true))
    val drafted = testContext.insertAssetIn(drafts, isTriaged = true)
    val moveOfTriaged = moveTo(elsewhere, loose, drafted)
    testApp.service.triage.sortAssets(ids(loose, drafted)) shouldBe 2
    undone(moveOfTriaged) shouldBe Undone("move", isUndone = true, back = 1, left = 1)
    List(loose, drafted).map(pathOf) shouldBe List(List("Elsewhere"), List("Drafts"))
    (folders.getById(drafts.persistedId): Folder).isTriaged shouldBe false

    val gone = folders.add("Gone")
    val deleted = testContext.insertAssetIn(gone)
    delete(gone)
    val before = rows
    undone(moveTo(elsewhere, deleted)) shouldBe Undone("move", isUndone = true, back = 1, left = 0)
    rows shouldBe before
  }

  test("An Undo works once, for its account and Library alone, and only while it is one of the last three") {

    /**
     * Setup:
     *
     * For each reason to refuse an Undo, an asset is recycled. Its Undo is then requested after a first press, by another
     * account, in another Library, after three newer changes, and an hour after the change.
     *
     * Mocks:
     *
     * The clock, so that an hour passes at once.
     *
     * Assertions:
     *
     * Each time both the read of the change and the Undo are refused in the same words, and no row of the Library changes.
     *
     * Edge cases:
     *
     * A refusal takes nothing from the account that has the Undo: it works afterwards, unless it was used, pushed out or has
     * expired. After two newer changes of the account in the Library and three of others, and just before the hour, it still
     * works. On PostgreSQL, a second press is refused while the first still waits to begin.
     */
    var passed = Duration.ZERO
    val service = new UndoService(library) {
      override protected def now(): Instant = Instant.now.plus(passed)
    }
    val (owner, home) = (testContext.user, testContext.repository)
    val (otherAccount, otherLibrary) = (testContext.persistUser(), testContext.persistRepository())
    def recycled(): String = {
      val asset = testContext.insertAsset(testContext.makeAsset(repository = Some(home), user = Some(owner)))
      service.remember(library.recycleAssets(ids(asset)).change).get
    }
    def refuses(attempt: => Any): Unit =
      intercept[IllegalOperationException](attempt).getMessage shouldBe Const.Msg.Err.UNDO_GONE
    def asOwner(): Unit = {
      switchContextUser(owner)
      switchContextRepo(home)
      passed = Duration.ZERO
    }
    val works = Undone("recycle", isUndone = true, back = 1, left = 0)
    // The new Library took the context
    asOwner()

    for (
      (reason, meanwhile, worksLater) <- List[(String, String => Unit, Boolean)](
        ("a second press", undo => service.undo(undo): Unit, false),
        ("another account", _ => switchContextUser(otherAccount), true),
        ("another Library", _ => switchContextRepo(otherLibrary), true),
        ("three newer changes", _ => List.fill(3)(recycled()): Unit, false),
        ("an hour later", _ => passed = Const.Undo.LIFETIME, false)
      )
    ) withClue(s"$reason: ") {
      val undo = recycled()
      meanwhile(undo)
      val before = testContext.rowsOf(home)
      refuses(service.changeOf(undo))
      refuses(service.undo(undo))
      testContext.rowsOf(home) shouldBe before

      asOwner()
      if (worksLater) service.undo(undo) shouldBe works
    }

    val undo = recycled()
    List.fill(2)(recycled())
    for (switch <- List(() => switchContextUser(otherAccount), () => switchContextRepo(otherLibrary))) {
      switch()
      List.fill(3)(service.remember(LibraryChange.Recycle(Set(UUID.randomUUID.toString), None)))
      asOwner()
    }
    passed = Const.Undo.LIFETIME.minusMinutes(1)
    service.changeOf(undo).kind shouldBe "recycle"
    service.undo(undo) shouldBe works
    asOwner()

    if (testApp.dataSourceType == Const.DbEngineName.POSTGRES) {
      val pressedTwice = recycled()
      whileHolding(folders.lockTree())(
        () => service.undo(pressedTwice) shouldBe works: Unit,
        ends(refuses(service.undo(pressedTwice))))
    }
  }
}
