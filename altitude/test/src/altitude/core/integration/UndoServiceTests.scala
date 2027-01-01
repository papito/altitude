package altitude.core.integration

import altitude.test.TestContext
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.util.UUID
import org.scalatest.DoNotDiscover
import org.scalatest.concurrent.Eventually
import org.scalatest.matchers.should.Matchers.*
import org.scalatest.time.Seconds
import org.scalatest.time.Span

import scala.compiletime.constValueTuple
import scala.deriving.Mirror
import scala.util.Try

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.FeatureOffException
import altitude.core.IllegalOperationException
import altitude.core.NotFoundException
import altitude.core.RequestContext
import altitude.core.UndoGoneException
import altitude.core.models.AccountSnapshot
import altitude.core.models.Album
import altitude.core.models.Asset
import altitude.core.models.CaptureDateSource
import altitude.core.models.CurationOutcome
import altitude.core.models.CustomFieldType
import altitude.core.models.Feature
import altitude.core.models.FieldChange
import altitude.core.models.FieldValue
import altitude.core.models.Folder
import altitude.core.models.HistoryAction
import altitude.core.models.ImportSource
import altitude.core.models.LibraryChange
import altitude.core.models.LibraryChange.FieldValuesChange
import altitude.core.models.LibraryChange.HeldValue
import altitude.core.models.Location
import altitude.core.models.Person
import altitude.core.models.RestoreResult
import altitude.core.models.Undone
import altitude.core.models.User
import altitude.core.models.WatchFolder
import altitude.core.service.UndoService
import altitude.core.util.CaptureDate
import altitude.core.util.SearchQuery

/** The Undo of each operation that has one: what it puts back, what it leaves alone, who can use it, and for how long */
@DoNotDiscover class UndoServiceTests(override val testApp: Altitude) extends NearDuplicatePhotos with CustomFields {

  private def library = testApp.service.library
  private def folders = testApp.service.folder
  private def albums = testApp.service.album
  private def locations = testApp.service.location
  private def triage = testApp.service.triage
  private def undos = testApp.service.undo
  private def stacks = testApp.service.stack
  private def curation = testApp.service.curation
  private def history = testApp.service.libraryHistory
  private def entries = testContext.historyEntries
  private def nearDuplicates = testApp.service.nearDuplicate

  /** Undoes the change, which says that so many of its assets are back and so many left */
  private def undoes(change: LibraryChange, back: Int, left: Int = 0, isUndone: Boolean = true): Unit =
    undos.undo(remembered(change).get) shouldBe Undone(change.kind, isUndone, back, left)

  private def moveTo(folder: Folder, assets: Asset*): LibraryChange =
    library.moveAssetsToFolder(ids(assets*), folder.persistedId).change
  private def moveInto(parent: Folder, folder: Folder): LibraryChange = folders.move(folder.persistedId, parent.persistedId)
  private def delete(folder: Folder): Unit = library.deleteFolderById(folder.persistedId)
  private def rename(folder: Folder, name: String): Unit = folders.rename(folder.persistedId, name): Unit
  private def pathOf(asset: Asset): List[String] = folders.getPath(now(asset).folderId).map(_.name)
  private def triagedAsset(): Asset = testContext.insertAsset(testContext.makeAsset(isTriaged = true))

  /** An asset with a date from its camera; without a folder it is in Triage or the root folder */
  private def datedAsset(folder: Option[Folder] = None, isTriaged: Boolean = false): Asset =
    testContext.insertAsset(
      testContext.makeAsset(
        folder = folder,
        isTriaged = isTriaged,
        originalCreatedAt = Some(LocalDateTime.parse("2024-02-28T23:30:15.250")),
        originalCreatedAtSource = Some(CaptureDateSource.ExifOriginal)
      ))

  /** Remembers changes of its own, by a clock that is ahead by what `passed` says when it is read */
  private def undosAfter(passed: => Duration): UndoService =
    new UndoService(
      library,
      folders,
      albums,
      locations,
      triage,
      values,
      stacks,
      curation,
      testApp.service.nearDuplicate,
      history) {
      override protected def now(): Instant = Instant.now.plus(passed)
    }

  /** Stores the account outside the test context, where a second one would leave a fixture asset with no owner to default to */
  private def storedAccount(account: User): User = testApp.service.user.add(account, password = TestContext.USER_PASSWORD)

  /** A change of as many assets, which are not in the Library */
  private def recycleOf(size: Int): LibraryChange =
    LibraryChange.Recycle(List.tabulate(size)(number => s"asset $number").toSet, recycledAt = None)

  /** A Stack of new assets in the folder, the primary first */
  private def stackIn(folder: Folder, size: Int): List[Asset] = {
    val assets = List.fill(size)(datedAsset(Some(folder)))
    stacked(assets*)
    assets
  }

  private def isTriaged(folder: Folder): Boolean = (folders.getById(folder.persistedId): Folder).isTriaged

  private def openImportInto(folder: Folder): Unit =
    testApp.service.imports.open(ImportSource.Upload, destFolderId = folder.id): Unit

  /** Adds a Watch folder that sorts into the folder. Its own directory is on no disk, so nothing scans it. */
  private def watchFor(folder: Folder): Unit = testApp.txManager.withTransaction {
    testApp.DAO.watchFolder.add(
      WatchFolder(
        name = "Scanner",
        path = s"/no-such-directory/${UUID.randomUUID}",
        destFolderId = folder.id,
        accountId = testContext.user.persistedId)): Unit
  }

  private def withTriageOff(f: => Unit): Unit = {
    testApp.settings.saveOverrides(Map(Feature.Triage.setting -> Some("false")))
    try f
    finally testApp.settings.saveOverrides(Map(Feature.Triage.setting -> None))
  }

  /**
   * An operation on the assets given, which answers the change that it made, and what may become of one of them `since`.
   * `prepare` changes the assets before the operation.
   */
  private case class Operation(
      name: String,
      run: Set[String] => LibraryChange,
      since: List[Since] = Nil,
      prepare: List[Asset] => Unit = _ => ())

  /** What becomes of an asset, which the Undo then leaves, or with `isBack` has join its album or Location out of the Trash */
  private case class Since(what: String, happens: Asset => Unit, isBack: Boolean = false)

  /** An album or a Location, whose assets are added and removed alike */
  private case class Holder(
      kind: String,
      make: String => String,
      add: (String, Set[String]) => LibraryChange,
      remove: (String, Set[String]) => LibraryChange,
      addMatching: (String, SearchQuery, Option[String]) => LibraryChange,
      removeMatching: (String, SearchQuery, Option[String]) => LibraryChange,
      delete: String => LibraryChange,
      stored: String => (String, Option[LocalDateTime], Set[String]))

  private def holders: List[Holder] = List(
    Holder(
      "an album",
      albums.add(_).persistedId,
      albums.addAssets,
      albums.removeAssets,
      albums.addMatching,
      albums.removeMatching,
      albums.delete,
      id => { val album: Album = albums.getById(id); (album.name, album.createdAt, albums.getAssetIds(id)) }
    ),
    Holder(
      "a Location",
      locations.addLocation(_, 38.7, -9.1).persistedId,
      locations.setLocation,
      locations.removeAssets,
      locations.setMatching,
      locations.removeMatching,
      locations.delete,
      id => { val location: Location = locations.getById(id); (location.name, location.createdAt, locations.getAssetIds(id)) }
    )
  )

  /**
   * In a folder, an asset that is in an album and at a Location, with the Face that is the cover of a Person, and a Stack of
   * three. In Triage, two assets of a Sequence, and one in a Triaged folder. All but this last one have a date.
   */
  private class Fixture {
    private val folder = folders.add(s"Trip ${UUID.randomUUID}")
    val held: Asset = datedAsset(Some(folder))
    holders.foreach(holder => holder.add(holder.make(s"Best ${UUID.randomUUID}"), ids(held)))
    testContext.addTestFace(testApp.service.person.addPerson(Person()), held, TestContext.unitVector(1))
    val stack: List[Asset] = List.fill(3)(datedAsset(Some(folder)))
    stacked(stack*)
    private val burst = List.fill(2)(datedAsset(isTriaged = true))
    testContext.setAssetSequence(burst, UUID.randomUUID.toString)
    val triaged: Asset =
      testContext.insertAssetIn(folders.add(s"Drafts ${UUID.randomUUID}", fromTriage = true), isTriaged = true)

    /** All seven, the Stack by its primary alone */
    val all: List[Asset] = held :: triaged :: stack.head :: burst
  }

  private def operations: List[Operation] = {
    val List(elsewhere, further) =
      List("Elsewhere", "Further").map(name => folders.add(s"$name ${UUID.randomUUID}")): @unchecked
    def toFolder(folder: Folder)(assetIds: Set[String]): LibraryChange =
      library.moveAssetsToFolder(assetIds, folder.persistedId).change
    def toNewFolder(parent: Folder, name: String)(assetIds: Set[String]): LibraryChange =
      library.moveAssetsToNewFolder(assetIds, name, parent.persistedId, fromTriage = false, isRecycled = None)._2.change
    def restore(asset: Asset): Unit = library.restoreRecycledAssets(ids(asset)): Unit
    def recycle(asset: Asset): Unit = library.recycleAssets(ids(asset)): Unit
    def purge(asset: Asset): Unit = testApp.service.purge.purgeSelectedAssets(ids(asset)): Unit
    def purgeLive(asset: Asset): Unit = { recycle(asset); purge(asset) }
    def matching(assetIds: Set[String], view: Map[String, Any] = SearchQuery.repositoryView(withTriaged = true)): SearchQuery = {
      val others = testApp.service.search.matchingIds(new SearchQuery(params = view)) -- assetIds
      new SearchQuery(params = view, exceptIds = others)
    }

    val ofAny = List(Since("put in the Trash", recycle), Since("purged", purgeLive))
    val ofMembers = holders.flatMap {
      holder =>
        val List(target, source) = List.fill(2)(holder.make(s"Best ${UUID.randomUUID}")): @unchecked
        def fill(assets: List[Asset]): Unit = holder.add(source, ids(assets*)): Unit
        // Of the operation's own assets alone, as a delete takes all that it holds
        var deleted = ""
        def fillAnother(assets: List[Asset]): Unit = {
          deleted = holder.make(s"Best ${UUID.randomUUID}")
          holder.add(deleted, ids(assets*)): Unit
        }
        List(
          Operation(
            s"add to ${holder.kind}",
            holder.add(target, _),
            Since("taken out", asset => holder.remove(target, ids(asset)): Unit) :: ofAny),
          Operation(
            s"add to ${holder.kind} that two are in already",
            holder.add(target, _),
            prepare = assets => holder.add(target, ids(assets.take(2)*)): Unit),
          Operation(s"add of a whole search to ${holder.kind}", assetIds => holder.addMatching(target, matching(assetIds), None)),
          Operation(
            s"removal from ${holder.kind}",
            holder.remove(source, _),
            Since("added again", asset => holder.add(source, ids(asset)): Unit) :: ofAny,
            prepare = fill
          ),
          Operation(
            s"removal of a whole search from ${holder.kind}",
            assetIds => holder.removeMatching(source, matching(assetIds), None),
            prepare = fill),
          Operation(
            s"delete of ${holder.kind}",
            _ => holder.delete(deleted),
            List(Since("put in the Trash", recycle, isBack = true), Since("purged", purgeLive)),
            prepare = fillAnother
          ),
          Operation(
            s"delete of ${holder.kind} with two of its assets in the Trash",
            _ => holder.delete(deleted),
            List(Since("restored", restore, isBack = true), Since("purged", purge)),
            prepare = assets => { fillAnother(assets); library.recycleAssets(ids(assets.take(2)*)): Unit }
          )
        )
    }

    val List(cleared, alsoCleared) =
      List("Rome", "Oslo").map(name => locations.addLocation(s"$name ${UUID.randomUUID}", 38.7, -9.1).persistedId): @unchecked
    def fillTwoLocations(assets: List[Asset]): Unit = {
      locations.setLocation(cleared, ids(assets.take(2)*))
      locations.setLocation(alsoCleared, ids(assets.drop(2)*)): Unit
    }

    val category = locations.addCategory(s"Portugal ${UUID.randomUUID}", fromTriage = true)
    val porto = List("Porto", "Lisbon")
      .map(name => locations.addLocation(s"$name ${UUID.randomUUID}", 38.7, -9.1, category.id, fromTriage = true))
      .head
    def toNewLocation(name: String, fromTriage: Boolean)(assetIds: Set[String]): LibraryChange =
      locations.setNewLocation(name, 38.7, -9.1, category.id, assetIds, fromTriage)
    def fillTriaged(assets: List[Asset]): Unit =
      locations.setLocation(porto.persistedId, ids(assets.filter(_.isTriaged)*)): Unit

    val moved = folders.add(s"Moved ${UUID.randomUUID}", further.id)
    var (planted, gone) = (further, further)
    def plant(assets: List[Asset]): Unit = {
      planted = folders.add(s"Trips ${UUID.randomUUID}", further.id)
      val drafts = folders.add("Drafts", planted.id, fromTriage = true)
      folders.add("Empty", drafts.id, fromTriage = true)
      gone = folders.add("Gone", planted.id)
      testContext.insertAssetIn(gone)
      delete(gone)
      val (triaged, sorted) = assets.partition(_.isTriaged)
      moveTo(drafts, triaged*)
      moveTo(planted, sorted*): Unit
    }

    val drafts = folders.add(s"Drafts ${UUID.randomUUID}", fromTriage = true)
    val List(inner, discarded) = List("Inner", "Discarded").map(folders.add(_, drafts.id, fromTriage = true)): @unchecked
    // The sweep of spent folders would delete it without an asset
    testContext.insertAssetIn(discarded, isTriaged = true)
    delete(discarded)

    val ofTrash = List(
      Since("restored", restore),
      Since("restored and recycled again", asset => { restore(asset); recycle(asset) }),
      Since("moved out of the Trash", moveTo(elsewhere, _): Unit),
      Since("purged", purge)
    )
    val ofLive = Since("moved on", moveTo(further, _): Unit) :: ofAny
    val ofShifted = List(
      Since("shifted again", asset => library.shiftDates(ids(asset), minutes = 60): Unit),
      Since(
        "given the same date by its file",
        asset =>
          testApp.txManager.withTransaction(
            update(
              "UPDATE asset SET original_created_at_source = ? WHERE id = ?",
              CaptureDateSource.ExifOriginal.dbValue,
              asset.persistedId)): Unit
      )
    ) ::: ofAny
    val manualDate = CaptureDate(LocalDateTime.parse("2020-02-29T00:00"), CaptureDateSource.ManualDateOnly)
    val ofDated = List(
      Since("shifted", asset => set(asset, "original_created_at = '2020-02-29 01:00:00'")),
      Since(
        "given the same date with a time",
        asset => library.setDate(ids(asset), manualDate.copy(source = CaptureDateSource.Manual)): Unit)
    ) ::: ofAny
    def shiftOne(assets: List[Asset]): Unit = library.shiftDates(ids(assets.head), minutes = -90): Unit

    import FieldChange.Action.{ Add, Clear, Remove }
    val mood =
      testContext.addFieldWithPresets(s"Mood ${UUID.randomUUID}", CustomFieldType.Keyword, isMultiple = true, "Calm", "Wild")
    val List(notes, client) = List(CustomFieldType.Text, CustomFieldType.Keyword)
      .map(fieldType => fields.add(s"Field ${UUID.randomUUID}", fieldType, isMultiple = Some(false)).persistedId): @unchecked
    // The first two have other values than the rest, and the last has none but a note
    def fillFields(assets: List[Asset]): Unit = {
      values.add(ids(assets.take(2)*), mood, Seq("Wild"))
      values.add(ids(assets.drop(2).dropRight(1)*), mood, Seq("Calm", "Wild"))
      values.add(ids(assets.take(2)*), client, Seq("ACME"))
      assets.foreach(asset => values.add(ids(asset), notes, Seq(s"About\n${asset.persistedId}")))
    }
    def editFields(changes: FieldChange*)(assetIds: Set[String]): LibraryChange =
      values.change(assetIds, changes).undoable.get
    val inSeveral = Seq(FieldChange(mood, Add, Seq("Calm")), FieldChange(notes, Add, Seq("New")), FieldChange(client, Clear))

    def storedAmong(assetIds: Set[String]): List[Asset] =
      testApp.txManager.asReadOnly(testApp.DAO.asset.getByIds(assetIds))
    def curateAll(assetIds: Set[String]): LibraryChange =
      curation.recycle(storedAmong(assetIds).filter(_.isTriaged).map(_.persistedId).toSet).change
    def curateSequence(assetIds: Set[String]): LibraryChange =
      storedAmong(assetIds).filter(_.sequenceId.isDefined).map(_.persistedId) match {
        case pick :: others => curation.resolve(Set(pick), others.toSet, None).change
        case Nil => curation.recycle(Set.empty).change
      }

    val shared = albums.add(s"Shared ${UUID.randomUUID}").persistedId
    // Each set of two photos that match, the one to keep first
    var duplicates = List.empty[(Asset, Asset)]
    def matchDuplicates(setsOf: List[Asset] => List[(Asset, Asset)])(assets: List[Asset]): Unit = {
      duplicates = setsOf(assets)
      for ((kept, copy) <- duplicates; asset <- List(kept, copy)) set(asset, "needs_duplicate_check = FALSE")
      for ((kept, copy) <- duplicates) pair(kept, copy -> 1)
      albums.addAssets(shared, ids(duplicates.map(_._2)*)): Unit
    }
    def setsIn(assetIds: Set[String]): List[(Asset, Asset)] =
      duplicates.filter((kept, copy) => assetIds(kept.persistedId) && assetIds(copy.persistedId))
    def acceptDuplicates(assetIds: Set[String]): LibraryChange =
      nearDuplicates.accept(setsIn(assetIds).map((kept, copy) => choice(kept, copy))).change
    def dismissDuplicates(assetIds: Set[String]): LibraryChange =
      nearDuplicates.dismiss(setsIn(assetIds).map((kept, copy) => ids(kept, copy)))

    ofMembers ++ List(
      Operation(
        "accept of Duplicate sets that keeps the last",
        acceptDuplicates,
        List(
          Since("put in the Trash", recycle),
          Since("taken out of the album", asset => albums.removeAssets(shared, ids(asset)): Unit)),
        prepare = matchDuplicates {
          case List(held, _, primary, one, other) => List(other -> held, primary -> one)
          case assets => List(assets.last -> assets.head)
        }
      ),
      Operation(
        "accept of Duplicate sets that keeps the first",
        acceptDuplicates,
        ofTrash.filterNot(_.what == "purged"),
        prepare = matchDuplicates(assets => List(assets.head -> assets.last))
      ),
      Operation(
        "dismissal of Duplicate sets",
        dismissDuplicates,
        prepare = matchDuplicates(assets => List(assets.head -> assets.last))),
      Operation(
        "clear of the Locations",
        locations.clearLocation,
        Since("set to a Location again", asset => locations.setLocation(cleared, ids(asset)): Unit) :: ofAny,
        prepare = fillTwoLocations
      ),
      Operation(
        "clear of the Locations of a whole search",
        assetIds => locations.clearMatching(matching(assetIds), None),
        prepare = fillTwoLocations),
      Operation("delete of a Triaged Location", _ => locations.delete(porto.persistedId), prepare = fillTriaged),
      Operation(
        "delete of a triaged Category with two Triaged Locations",
        _ => locations.delete(category.persistedId),
        prepare = fillTriaged),
      Operation("add to a new album", albums.addAssetsToNewAlbum(s"New ${UUID.randomUUID}", _)),
      Operation(
        "add of a whole search to a new album",
        assetIds => albums.addMatchingToNewAlbum(s"New ${UUID.randomUUID}", matching(assetIds), None)),
      Operation("set to a new Location", toNewLocation(s"New ${UUID.randomUUID}", fromTriage = false)),
      Operation("set to a new Location, from Triage", toNewLocation(s"New ${UUID.randomUUID}", fromTriage = true)),
      Operation(
        "set of a whole search to a new Location",
        assetIds =>
          locations.setMatchingToNewLocation(s"New ${UUID.randomUUID}", 38.7, -9.1, category.id, matching(assetIds), None)
      ),
      Operation("set to a new Location that adopts a Triaged Location", toNewLocation(porto.name, fromTriage = false)),
      Operation("recycle", library.recycleAssets(_).change, ofTrash),
      Operation("recycle of a whole search", assetIds => library.recycleMatching(matching(assetIds), None).change),
      Operation("move", toFolder(elsewhere), ofLive),
      Operation(
        "move, of two out of the Trash",
        toFolder(elsewhere),
        prepare = assets => library.recycleAssets(ids(assets.take(2)*)): Unit),
      Operation(
        "move, of some deleted with their folder",
        toFolder(elsewhere),
        prepare = assets => library.deleteFolderById(assets.head.folderId)),
      Operation(
        "move of a whole search",
        assetIds => library.moveMatching(matching(assetIds), None, elsewhere.persistedId).change),
      Operation("move to a new folder", toNewFolder(elsewhere, "New")),
      Operation("move to a Triaged folder", toFolder(inner)),
      Operation("move to a new folder in a Triaged folder", toNewFolder(inner, "New")),
      Operation("move to a new folder that adopts a Triaged folder", toNewFolder(drafts, "INNER")),
      Operation("move to a new folder that brings back a Triaged folder", toNewFolder(drafts, "DISCARDED")),
      Operation("add to a Triaged Location", locations.setLocation(porto.persistedId, _)),
      Operation("move of a folder into a Triaged folder", _ => moveInto(inner, moved)),
      Operation(
        "move of a folder (with no asset: to the folder it is already in)",
        assetIds => moveInto(if (assetIds.isEmpty) further else elsewhere, moved)),
      Operation(
        "delete of a folder (with no asset: one already in the Trash)",
        assetIds => library.deleteFolderById((if (assetIds.isEmpty) gone else planted).persistedId),
        ofTrash,
        prepare = plant
      ),
      Operation("sort", triage.sortAssets(_), ofLive, prepare = fillTriaged),
      Operation(
        "sort of a whole search",
        assetIds => triage.sortMatching(matching(assetIds, SearchQuery.TRIAGE_VIEW), None),
        prepare = fillTriaged),
      Operation("date shift", library.shiftDates(_, minutes = 28 * 60), ofShifted, prepare = shiftOne),
      Operation(
        "date shift of a whole search",
        assetIds => library.shiftDatesMatching(matching(assetIds), None, minutes = 28 * 60),
        prepare = shiftOne),
      Operation("set of a date", library.setDate(_, manualDate), ofDated, prepare = shiftOne),
      Operation(
        "set of the date of a whole search",
        assetIds => library.setDateMatching(matching(assetIds), None, manualDate),
        prepare = shiftOne),
      Operation("change of several fields", editFields(inSeveral*), ofAny, prepare = fillFields),
      Operation(
        "removal of a value from a field",
        editFields(FieldChange(mood, Remove, Seq("Wild"))),
        List(Since("given another value there", asset => values.add(ids(asset), mood, Seq("Calm")): Unit)),
        prepare = fillFields
      ),
      Operation(
        "change of several fields of a whole search",
        assetIds => values.changeMatching(matching(assetIds), None, inSeveral).undoable.get,
        prepare = fillFields),
      Operation("Curation of the triaged ones that keeps none", curateAll, ofTrash),
      Operation("Curation of a Sequence that keeps one frame", curateSequence)
    )
  }

  /**
   * Every row of the Library, but for its history, which keeps what was undone, and for when each was updated, and created, which
   * only an album or a Location that comes back keeps
   */
  private def rows: Map[String, List[String]] =
    (testContext.rowsOf(RequestContext.getRepository) - "library_history").map {
      (table, rows) =>
        val dates = if (table == "album" || table == "location") "updated_at" else "(created|updated)_at"
        table -> rows.map(_.replaceAll(s"\\b$dates=[^,]*", "")).sorted
    }

  /** Gives every album and Location a creation date in the past, since SQLite's default has whole seconds */
  private def age(): Unit =
    testApp.txManager.withTransaction(
      List("album", "location").foreach(table => update(s"UPDATE $table SET created_at = '2020-01-02 03:04:05.678901'")))

  /** Those of the [[rows]] that name the asset; none once it is marked for purging, as the purge deletes them in its own time */
  private def rowsNaming(asset: Asset): List[String] =
    val marked = testApp.txManager.asReadOnly(query("SELECT id FROM asset WHERE id = ? AND is_purged = TRUE", asset.persistedId))
    if (marked.nonEmpty) Nil
    else rows.values.flatten.filter(_.contains(asset.persistedId)).toList.sorted

  test("Undo puts the Library back as it was before the change") {

    /**
     * Setup:
     *
     * For each operation, in a Library with one more of each kind of asset (`Fixture`): it takes all seven assets, the Stack by
     * its primary alone, then the last asset of a Stack by itself, and then none. Each time it is undone, and the sweep of spent
     * folders runs. Some of the seven are in the Trash before two of the moves, once with their folder, and before one of the
     * deletes, and two are in the album or at the Location before one of the adds. A delete always takes an album, a Location, a
     * Category or a folder that holds all seven, or a Triaged Location that holds the triaged ones, whichever assets the round is
     * for. That folder has the triaged ones in a Triaged subfolder, which also holds an empty folder. Another subfolder, with an
     * asset of its own, was deleted before. The move of a folder takes none of the seven. In the round with no assets, the folder
     * is moved to the parent it already has, and the folder deleted is the one that was deleted before. Five of the moves go into
     * a Triaged folder or its two Triaged subfolders, one of which was deleted with an asset in it, and one of the adds goes to a
     * Triaged Location. The sorts take the triaged ones, which were first added to that Location. Among the assets of the date
     * shifts and of the sets of a date, one was shifted before and one has no date. The sets to a new Location name a triaged
     * Category, and one of them the name of a Triaged Location. The changes of Custom fields replace, add and take values at
     * once, and the assets had different ones before, or none. An accept or a dismissal of Duplicate sets takes one or two pairs
     * of them, whose copies are in an album.
     *
     * Assertions:
     *
     * An operation has an Undo exactly when it changes a row of the Library, as it does with all seven, and only then an entry in
     * the Library history, whose ID the Undo has. The Undo leaves no asset. Every row is then as it was before the operation,
     * with no folder left of a move that added one, no album or Location left of an add that made one, and the assets that an add
     * found in its album or Location still there. Each date has its former source again: the camera, or an earlier shift.
     *
     * Edge cases:
     *
     * A search finds no asset that a Stack hides, so with that one alone a whole search changes nothing. A move to a new folder
     * and an add to a new album or Location have an Undo even with no asset, which takes the folder, the album or the Location
     * away, or back to Triage where it was adopted. An asset that a sort put into the root folder is in none again. What is
     * deleted comes back with its ID and its creation date, a triaged one still triaged, and what was kept aside for it with the
     * assets in the Trash too.
     */
    for (operation <- operations) withClue(s"${operation.name}: ") {
      val fixture = new Fixture
      operation.prepare(fixture.all)
      age()

      for (assets <- List(fixture.all, List(fixture.stack.last), Nil)) withClue(s"${assets.size} assets: ") {
        val before = rows
        val (undo, entryId) = RequestContext.libraryHistoryEntryId.withValue(None) {
          val change = operation.run(ids(assets*))
          val entryId = RequestContext.libraryHistoryEntryId.value
          (undos.remember(change, entryId), entryId)
        }
        undo shouldBe entryId
        undo.isDefined shouldBe (rows != before)
        if (assets == fixture.all) undo shouldBe defined

        undo.foreach(undos.undo(_).left shouldBe 0)
        folders.deleteSpent()
        rows shouldBe before
      }
    }
  }

  test("An Admin can undo a change of every kind that another account made, and another User cannot") {

    /**
     * Setup:
     *
     * A User runs each operation on all seven assets of a Library (`Fixture`), of which it is the owner, and takes an asset out
     * of a Stack. Another User, holding every Permission, and then an Admin press the Undo of each.
     *
     * Assertions:
     *
     * The other User is refused as for an unknown Undo, and no row of the Library changes. The Undo of the Admin leaves no asset,
     * and every row is as it was before the operation. The operations make a change of every kind there is.
     */
    val maker = testContext.user
    val (otherUser, admin) = (storedAccount(testContext.makeUser()), storedAccount(testContext.makeAdminUser()))
    val stack = stackIn(folders.add("Stacked"), size = 3)
    val removal = Operation("removal from a Stack", _ => stacks.remove(stack.last.persistedId).change)

    val kinds = for (operation <- removal :: operations) yield withClue(s"${operation.name}: ") {
      val assets = new Fixture().all
      operation.prepare(assets)
      age()
      val before = rows
      val change = operation.run(ids(assets*))
      val undo = remembered(change).get
      val after = rows

      switchContextUser(otherUser)
      an[UndoGoneException] should be thrownBy undos.undo(undo)
      rows shouldBe after

      switchContextUser(admin)
      undos.undo(undo).left shouldBe 0
      folders.deleteSpent()
      rows shouldBe before
      switchContextUser(maker)
      change.productPrefix
    }
    val everyKind = summon[Mirror.SumOf[LibraryChange]]
    kinds.toSet shouldBe constValueTuple[everyKind.MirroredElemLabels].toList.map(_.toString).toSet
  }

  test("Undo leaves what has changed since the operation, and says how many it left") {

    /**
     * Setup:
     *
     * Each operation takes two triaged assets of a folder. One of them is then changed in each of the ways that its row of the
     * table has, once before the Undo begins, and once by a writer that has not committed yet as the Undo comes to that asset.
     * Then an asset, or none, is moved to a new folder, once of a free name and once of the name of a deleted folder, which is
     * brought back, and an asset is added to a new album. Before each Undo but that of one move, something changes the new folder
     * or the new album from what the operation left. A folder is moved, and then it is moved on or deleted, or its former parent
     * is moved into it. Last, an asset loses two values in a Custom field and gets one in another. Then the first field is
     * deleted, or the Preset of one of the two values is, or the field is limited to one value.
     *
     * Assertions:
     *
     * The Undo says that one asset is back and one is left. The rows that name the first are as they were before the operation,
     * and those that name the changed one are as the later change left them. The folder that a move added goes to the Trash, the
     * one brought back under its former spelling, only if nothing has happened to it. The album that an add made goes only if it
     * has its name and no asset, one that would come back from the Trash included. An asset that is still there goes back all the
     * same. The Undo says that it undid nothing where neither the asset nor the folder or the album went. The Undo of each move
     * of a folder says so too, and changes no row. The Undo of the change of two Custom fields takes the value out of the second,
     * and says that it left the asset, as the first no longer takes both of its former values.
     *
     * Edge cases:
     *
     * An asset of a deleted album or Location counts as back while it is in the Trash, and is in there again once it is restored.
     * An asset in the Trash whose content was imported again meanwhile stays there, and is counted as left. Of two triaged assets
     * that are moved and then sorted, the one from no folder stays, as a sorted asset is always in one, and the one from a
     * Triaged folder takes that into Browse. Of two shifts of a date, the older can be undone only after the newer. An album that
     * is gone by the Undo of the add is no error.
     */
    def inFolder(): List[Asset] = {
      val folder = folders.add(s"Trip ${UUID.randomUUID}")
      List.fill(2)(datedAsset(Some(folder), isTriaged = true))
    }

    def holding(asset: Asset): Set[String] =
      albums.getMemberships(ids(asset)).keySet ++ locations.getMemberships(ids(asset)).keySet

    for (operation <- operations; since <- operation.since; isUnderWay <- List(false, true))
      withClue(s"${operation.name}, then ${since.what}, under way: $isUnderWay: ") {
        val assets @ List(kept, changed) = inFolder(): @unchecked
        operation.prepare(assets)
        val before = rowsNaming(kept)
        val change = operation.run(ids(assets*))
        val undo = remembered(change).get

        @volatile var after = List.empty[String]
        @volatile var undone: Option[Undone] = None
        def changeOne(): Unit = { since.happens(changed); after = rowsNaming(changed) }
        def press(): Unit = undone = Some(undos.undo(undo))
        if (isUnderWay) contend(first = changeOne(), second = press()) else { changeOne(); press() }

        val left = if (since.isBack) 0 else 1
        undone shouldBe Some(Undone(change.kind, isUndone = true, back = 2 - left, left))
        rowsNaming(kept) shouldBe before
        if (since.isBack) {
          library.restoreRecycledAssets(ids(assets*))
          holding(changed) should have size 1
          holding(changed) shouldBe holding(kept)
        } else rowsNaming(changed) shouldBe after
      }

    val List(kept, copied) = inFolder(): @unchecked
    val recycle = library.recycleAssets(ids(kept, copied)).change
    testContext.insertAsset(testContext.makeAsset().copy(checksum = copied.checksum))
    undoes(recycle, back = 1, left = 1)
    List(kept, copied).map(now(_).isRecycled) shouldBe List(false, true)

    val elsewhere = folders.add("Elsewhere")
    val drafts = folders.add("Drafts", fromTriage = true)
    val (loose, drafted) = (triagedAsset(), testContext.insertAssetIn(drafts, isTriaged = true))
    val moveOfTriaged = moveTo(elsewhere, loose, drafted)
    triage.sortAssets(ids(loose, drafted)).numOfAssets shouldBe 2
    undoes(moveOfTriaged, back = 1, left = 1)
    List(loose, drafted).map(pathOf) shouldBe List(List("Elsewhere"), List("Drafts"))
    isTriaged(drafts) shouldBe false

    val shifted = datedAsset()
    val beforeShifts = rowsNaming(shifted)
    val List(older, newer) = List.fill(2)(library.shiftDates(ids(shifted), minutes = 60)): @unchecked
    undoes(older, back = 0, left = 1, isUndone = false)
    List(newer, older).foreach(undoes(_, back = 1))
    rowsNaming(shifted) shouldBe beforeShifts

    for (
      (what, since) <- List[(String, Folder => Unit)](
        "nothing" -> (_ => ()),
        "an asset in it" -> (moveTo(_, testContext.insertAsset()): Unit),
        "a folder in it" -> (folder => folders.add("Below", folder.id): Unit),
        "renamed" -> (folder => rename(folder, s"${folder.name} again")),
        "moved" -> (moveInto(elsewhere, _): Unit),
        "a Watch folder" -> watchFor,
        "an Import in progress" -> openImportInto
      );
      isBroughtBack <- List(false, true);
      assets <- List(List(testContext.insertAsset()), Nil)
    ) withClue(s"a new folder, $what, brought back: $isBroughtBack, ${assets.size} assets: ") {
      val name = s"$what $isBroughtBack ${assets.size}"
      if (isBroughtBack) delete(folders.add(name))
      val (added, move) = library
        .moveAssetsToNewFolder(ids(assets*), name.toUpperCase, elsewhere.parentId, fromTriage = false, isRecycled = None)
      since(added.row)

      val isFolderGone = what == "nothing"
      undoes(move.change, back = assets.size, isUndone = isFolderGone || assets.nonEmpty)
      assets.map(now(_).folderId) shouldBe assets.map(_.folderId)
      val folder = folders.getById(added.row.persistedId)
      folder.isRecycled shouldBe isFolderGone
      if (folder.isRecycled) folder.name shouldBe (if (isBroughtBack) name else name.toUpperCase)
    }

    for (
      (what, since, back, isThere) <- List[(String, (Album, Asset) => Unit, Int, Boolean)](
        ("another asset in it", (album, _) => albums.addAssets(album.persistedId, ids(testContext.insertAsset())): Unit, 1, true),
        ("renamed", (album, _) => albums.rename(album.persistedId, "Other"): Unit, 1, true),
        ("its asset in the Trash", (_, asset) => library.recycleAssets(ids(asset)): Unit, 0, true),
        ("its asset taken out", (album, asset) => albums.removeAssets(album.persistedId, ids(asset)): Unit, 0, false),
        ("deleted", (album, _) => albums.delete(album.persistedId): Unit, 0, false)
      )
    ) withClue(s"a new album, $what: ") {
      val asset = testContext.insertAsset()
      val add = albums.addAssetsToNewAlbum(s"New, $what", ids(asset))
      since(add.album, asset)
      undoes(add, back, left = 1 - back, isUndone = back == 1 || what == "its asset taken out")
      albums.getAll.exists(_.id == add.album.id) shouldBe isThere
    }

    for (
      (what, since) <- List[(String, (Folder, Folder) => Unit)](
        "moved on" -> ((folder, _) => moveInto(drafts, folder): Unit),
        "deleted" -> ((folder, _) => delete(folder)),
        "its former parent moved into it" -> ((folder, parent) => moveInto(folder, parent): Unit)
      )
    ) withClue(s"a moved folder, $what: ") {
      val parent = folders.add(s"From, $what")
      val folder = folders.add(what, parent.id)
      val move = moveInto(elsewhere, folder)
      since(folder, parent)
      val after = rows
      undoes(move, back = 0, isUndone = false)
      rows shouldBe after
    }

    for (
      (what, since) <- List[(String, String => Unit)](
        "deleted" -> (fields.delete(_, confirmed = 0)),
        "a Preset deleted" -> (field => testContext.saveField(field)(deleting("Calm")): Unit),
        "limited to one value" -> (field => testContext.saveField(field)(_.copy(isMultiple = false)): Unit)
      )
    ) withClue(s"a Custom field cleared, $what: ") {
      val asset = testContext.insertAsset()
      val mood = testContext.addFieldWithPresets(s"Mood, $what", CustomFieldType.Keyword, isMultiple = true, "Calm", "Wild")
      val client = fields.add(s"Client, $what", CustomFieldType.Keyword).persistedId
      values.add(ids(asset), mood, Seq("Calm", "Wild"))
      val changes = List(FieldChange(mood, FieldChange.Action.Clear), FieldChange(client, FieldChange.Action.Add, Seq("ACME")))
      val change = values.change(ids(asset), changes).undoable.get
      since(mood)
      undoes(change, back = 0, left = 1)
      valuesOf(asset) shouldBe Nil
    }
  }

  test("Undo brings back what was deleted since, renamed, at the top level or in Browse where it has to be") {

    /**
     * Setup:
     *
     * An asset, or a folder with an asset in it, is moved out of a subfolder that also holds a second asset. Before the Undo the
     * subfolder is deleted with the folder above it, or is deleted and its name taken, or is deleted for good once the second
     * asset has left it. Two assets are removed one by one from an album and from a Location that keep a third. The album or the
     * Location is then deleted, and its name is taken, once with "(2)" too. A triaged Category with four Triaged Locations is
     * deleted after one of them. Since then one was moved into another Category, one was deleted, and the Category's name was
     * taken. The last is at the top level still, once as a Triaged Location and once in Browse. The delete of the first is undone
     * too, before or after the Category's. A Triaged Location in a triaged Category loses a triaged asset and is deleted, or is
     * deleted with it, and the asset is sorted since or not. In one more case a sorted asset is first added to the Location,
     * which takes both into Browse, and is removed again. That add is undone after the Location is deleted. A Triaged folder is
     * moved out of another, and is then renamed, or has its name taken there by a folder that is live or in the Trash, or gets a
     * sorted asset. A folder is deleted that holds a subfolder with two assets, an empty one, and one that was already deleted.
     * Since then the folder above it was deleted, its name was taken, an asset was restored and its folder renamed and moved, or
     * the empty one was deleted for good. Last, a triaged Category and its Triaged Location are deleted, and Triage is turned off
     * before both are undone.
     *
     * Assertions:
     *
     * The folder comes back, with the one above it and as "2024 (2)" where its name is taken, but not the second asset, which was
     * deleted with it. What was moved out of a folder that is gone for good stays where it was moved. The Undo of the first
     * removal brings the album or the Location back with its ID and its creation date, as "(2)" or "(3)" where its name is taken,
     * and with the asset of that removal alone. The Undos of the second and of the delete add their own assets to it. The
     * Category is back with its ID, as "Portugal (2)", with the last Location alone under it, and is of Browse exactly where that
     * Location is. The Location deleted before its Category is back in it, or at the top level where its own Undo comes first. A
     * Triaged Location enters Browse with its Category for a sorted asset, one that would come back to it from the Trash
     * included. A Location of Browse takes its Category into Browse too, which the Undo of the add had made triaged again. A
     * moved folder is back in its former parent under the name that it has by now, numbered only where a live folder has that
     * name, and takes the parent into Browse only with the sorted asset. A deleted folder is back with the folder above it and
     * those below it, numbered where its name is taken, but without the one deleted before it and the one deleted for good. The
     * one that was restored stays where it was moved, under its new name.
     *
     * Edge cases:
     *
     * Nothing comes back by the Undo of a removal for an asset that is in the Trash by now. The Undo of a delete that finds
     * everything there again says that it undid nothing. With Triage off, nothing comes back triaged.
     */
    val elsewhere = folders.add("Elsewhere")
    for (
      (what, since, nameAfter) <- List[(String, (Folder, Folder, Asset) => Unit, Option[String])](
        ("deleted", (top, _, _) => delete(top), Some("2024")),
        ("its name taken", (top, folder, _) => { delete(folder); rename(folders.add("2025", top.id), "2024") }, Some("2024 (2)")),
        (
          "deleted for good",
          (_, folder, second) => { moveTo(elsewhere, second); delete(folder); folders.deleteSpent() shouldBe 1 },
          None)
      );
      isFolderMoved <- List(false, true)
    ) withClue(s"a folder, $what, after the move of a folder out of it: $isFolderMoved: ") {
      val top = folders.add(s"Trips, $what $isFolderMoved")
      val folder = folders.add("2024", top.id)
      val rome = Option.when(isFolderMoved)(folders.add("Rome", folder.id))
      val List(moved, second) = List(rome.getOrElse(folder), folder).map(testContext.insertAssetIn(_)): @unchecked
      val change = rome.fold(moveTo(elsewhere, moved))(moveInto(elsewhere, _))
      since(top, folder, second)
      val secondBefore = rowsNaming(second)

      val back = if (nameAfter.isDefined) change.numOfAssets else 0
      undoes(change, back, left = change.numOfAssets - back, isUndone = nameAfter.isDefined)
      pathOf(moved) shouldBe nameAfter.fold(List("Elsewhere"))(List(top.name, _)) ++ rome.map(_.name)
      folders.getPath(now(moved).folderId).filter(_.isRecycled) shouldBe Nil
      rowsNaming(second) shouldBe secondBefore
    }

    for (
      holder <- holders;
      (what, taken, suffix) <- List(
        ("deleted", Nil, ""),
        ("its name taken", List(""), " (2)"),
        ("the next name taken too", List("", " (2)"), " (3)"))
    ) withClue(s"${holder.kind}, $what: ") {
      val name = s"Best, $what"
      val assets @ List(first, second, _) = List.fill(3)(testContext.insertAsset()): @unchecked
      val id = holder.make(name)
      age()
      val (_, created, _) = holder.stored(id)
      holder.add(id, ids(assets*))
      val List(ofFirst, ofSecond, ofNone) = List(first, second, first).map {
        asset =>
          holder.add(id, ids(asset))
          holder.remove(id, ids(asset))
      }: @unchecked
      val deletion = holder.delete(id)
      taken.foreach(suffix => holder.make(name.toUpperCase + suffix))

      library.recycleAssets(ids(first))
      undoes(ofNone, back = 0, left = 1, isUndone = false)
      a[NotFoundException] should be thrownBy holder.stored(id)
      library.restoreRecycledAssets(ids(first))

      for ((change, held) <- List(ofFirst -> List(first), ofSecond -> List(first, second), deletion -> assets)) {
        undoes(change, back = 1)
        holder.stored(id) shouldBe (name + suffix, created, ids(held*))
      }
      undoes(deletion, back = 0, left = 1, isUndone = false)
    }

    def stored(location: Location): Location = locations.getById(location.persistedId)
    def category(name: String): Location = stored(locations.addCategory(name, fromTriage = true))
    def within(category: Location, name: String): Location =
      stored(locations.addLocation(name, 38.7, -9.1, category.id, fromTriage = true))
    val spain = category("Spain")

    for (isInBrowse <- List(false, true)) withClue(s"a Category, a Location of it in Browse: $isInBrowse: ") {
      val name = s"Portugal $isInBrowse"
      val portugal = category(name)
      val List(porto, lisbon, faro, braga) =
        List("Porto", "Lisbon", "Faro", "Braga").map(place => within(portugal, s"$place $isInBrowse")): @unchecked
      val deletions @ List(_, _) = List(braga, portugal).map(row => locations.delete(row.persistedId)): @unchecked
      locations.moveToCategory(lisbon.persistedId, spain.id)
      locations.delete(faro.persistedId)
      category(name.toUpperCase)
      if (isInBrowse) locations.enterBrowse(Set(porto.persistedId))

      val isCategoryFirst = !isInBrowse
      (if (isCategoryFirst) deletions.reverse else deletions).foreach(undoes(_, back = 0))
      stored(portugal) shouldBe portugal.copy(name = s"$name (2)", isTriaged = !isInBrowse)
      stored(porto) shouldBe porto.copy(isTriaged = !isInBrowse)
      stored(lisbon) shouldBe lisbon.copy(categoryId = spain.id)
      stored(braga) shouldBe (if (isCategoryFirst) braga else braga.copy(categoryId = None))
      a[NotFoundException] should be thrownBy stored(faro)
    }

    def sort(asset: Asset): Unit = triage.sortAssets(ids(asset)).numOfAssets shouldBe 1
    def removed(location: Location, asset: Asset): LibraryChange = {
      val removal = locations.removeAssets(location.persistedId, ids(asset))
      locations.delete(location.persistedId)
      removal
    }
    def deleted(location: Location, asset: Asset): LibraryChange = locations.delete(location.persistedId)
    def deletedInBrowse(location: Location, asset: Asset): LibraryChange = {
      val sorted = ids(testContext.insertAsset())
      val add = locations.setLocation(location.persistedId, sorted)
      locations.removeAssets(location.persistedId, sorted)
      val deletion = deleted(location, asset)
      undoes(add, back = 0, left = 1)
      deletion
    }
    for (
      (what, change, since, isTriaged) <- List[(String, (Location, Asset) => LibraryChange, Asset => Unit, Boolean)](
        ("a triaged asset", removed, _ => (), true),
        ("a sorted asset", removed, sort, false),
        ("a sorted asset in the Trash", deleted, asset => { sort(asset); library.recycleAssets(ids(asset)) }, false),
        ("in Browse as it was deleted", deletedInBrowse, _ => (), false)
      )
    ) withClue(s"a Triaged Location, $what: ") {
      val greece = category(s"Greece, $what")
      val athens = within(greece, s"Athens, $what")
      val asset = triagedAsset()
      locations.setLocation(athens.persistedId, ids(asset))
      val undone = change(athens, asset)
      since(asset)
      undoes(undone, back = 1)
      List(greece, athens).map(stored) shouldBe List(greece, athens).map(_.copy(isTriaged = isTriaged))
    }

    for (
      (what, since, nameAfter, isTriaged) <- List[(String, (Folder, Folder) => Unit, String, Boolean)](
        ("renamed", (milan, _) => rename(milan, "Milano"), "Milano", true),
        ("its name taken", (_, from) => folders.add("MILAN", from.id, fromTriage = true): Unit, "Milan (2)", true),
        ("its name taken in the Trash", (_, from) => delete(folders.add("MILAN", from.id, fromTriage = true)), "Milan", true),
        ("a sorted asset in it", (milan, _) => sort(testContext.insertAssetIn(milan, isTriaged = true)), "Milan", false)
      )
    ) withClue(s"a moved folder, $what: ") {
      val from = folders.add(s"Italy, $what", fromTriage = true)
      val milan = folders.add("Milan", from.id, fromTriage = true)
      val move = moveInto(elsewhere, milan)
      since(milan, from)
      undoes(move, back = 0)
      folders.getPath(milan.persistedId).map(folder => (folder.name, folder.isTriaged)) shouldBe
        List(from.name -> isTriaged, nameAfter -> isTriaged)
    }

    for (
      (what, since, tree, back) <- List[(String, (Folder, Folder, Asset) => Unit, List[String], Int)](
        ("the folder above it deleted", (top, _, _) => delete(top), List("2024", "2024/Empty", "2024/May"), 2),
        (
          "its name taken",
          (top, _, _) => rename(folders.add("2025", top.id), "2024"),
          List("2024", "2024 (2)", "2024 (2)/Empty", "2024 (2)/May"),
          2),
        (
          "one below it renamed and moved, with an asset restored",
          (top, may, asset) => {
            library.restoreRecycledAssets(ids(asset))
            rename(may, "June")
            moveInto(top, may): Unit
          },
          List("2024", "2024/Empty", "June"),
          1),
        ("the empty one below it deleted for good", (_, _, _) => folders.deleteSpent(): Unit, List("2024", "2024/May"), 2)
      )
    ) withClue(s"a deleted folder, $what: ") {
      val top = folders.add(s"Years, $what")
      val folder = folders.add("2024", top.id)
      val List(may, _, gone) = List("May", "Empty", "Gone").map(folders.add(_, folder.id)): @unchecked
      val asset = List.fill(2)(testContext.insertAssetIn(may)).head
      delete(gone)
      val deletion = library.deleteFolderById(folder.persistedId)
      since(top, may, asset)

      undoes(deletion, back, left = 2 - back)
      def below(folder: Folder): List[String] =
        folder.children.flatMap(child => child.name :: below(child).map(name => s"${child.name}/$name"))
      folders.getTree().children.filter(_.id == top.id).flatMap(below) shouldBe tree
      undoes(deletion, back = 0, left = 2, isUndone = false)
    }

    val france = category("France")
    val paris = within(france, "Paris")
    val deletions = List(paris, france).map(row => locations.delete(row.persistedId))
    withTriageOff {
      deletions.reverse.foreach(undoes(_, back = 0))
      List(france, paris).map(stored) shouldBe List(france, paris).map(_.copy(isTriaged = false))
    }
  }

  test("Undo makes a folder or a Location triaged again only if the change took it into Browse and nothing else keeps it there") {

    /**
     * Setup:
     *
     * Three Triaged folders, one inside the other, and a triaged Category with a Triaged Location. A sorted asset is moved into
     * the lowest folder, and another is added to the Location, which takes all five into Browse. Before each Undo, something is
     * put into one of the folders, the Location or the Category, or a Watch folder or an Import is given one of the folders as
     * its destination.
     *
     * Mocks:
     *
     * The purge queue is held, so that an asset marked for purging still has its row.
     *
     * Assertions:
     *
     * The asset goes back each time. The folders, the Location and the Category are triaged again, up to the first that holds
     * something sorted or of Browse, or that a Watch folder or an Import in progress sorts into. That one stays in Browse, and so
     * does what it is in.
     *
     * Edge cases:
     *
     * A sorted asset or a folder of Browse keeps them in Browse from the Trash too. An asset marked for purging does not, nor
     * does anything triaged. Of two moves into a folder, the first took it into Browse, so the Undo of the second leaves it
     * there, even with nothing in it. With Triage off, nothing is triaged again.
     */
    def sorted(): Asset = testContext.insertAsset()
    def inTrash(asset: Asset): Unit = library.recycleAssets(ids(asset)): Unit
    def purged(asset: Asset): Unit = { inTrash(asset); testApp.service.purge.purgeSelectedAssets(ids(asset)): Unit }
    def addTo(location: Location, asset: Asset): LibraryChange = locations.setLocation(location.persistedId, ids(asset))
    def addWithin(category: Location, isInBrowse: Boolean): Unit =
      locations.addLocation(s"Milan, ${category.name}", 45.5, 9.2, category.id, fromTriage = !isInBrowse): Unit

    testApp.service.purgePipeline.holding {
      for (
        (what, since, numTriaged) <- List[(String, (Folder, Folder, Folder) => Unit, Int)](
          ("a triaged asset", (_, _, lowest) => moveTo(lowest, triagedAsset()): Unit, 3),
          ("a sorted asset", (_, middle, _) => moveTo(middle, sorted()): Unit, 1),
          ("a sorted asset in the Trash", (_, middle, _) => inTrash(testContext.insertAssetIn(middle)), 1),
          ("a sorted asset marked for purging", (_, middle, _) => purged(testContext.insertAssetIn(middle)), 3),
          ("a Triaged folder", (_, _, lowest) => folders.add("Below", lowest.id, fromTriage = true): Unit, 3),
          ("a folder of Browse", (_, _, lowest) => folders.add("Below", lowest.id): Unit, 0),
          ("a folder of Browse in the Trash", (top, _, _) => delete(folders.add("Beside", top.id)), 2),
          ("a Watch folder", (_, middle, _) => watchFor(middle), 1),
          ("an Import in progress", (top, _, _) => openImportInto(top), 2)
        )
      ) withClue(s"folders, $what: ") {
        val top = folders.add(s"Top, $what", fromTriage = true)
        val middle = folders.add("Middle", top.id, fromTriage = true)
        val lowest = folders.add("Lowest", middle.id, fromTriage = true)
        def areTriaged = List(lowest, middle, top).map(isTriaged)
        val move = moveTo(lowest, sorted())
        areTriaged shouldBe List(false, false, false)
        since(top, middle, lowest)
        undoes(move, back = 1)
        areTriaged shouldBe List.tabulate(3)(_ < numTriaged)
      }

      for (
        (what, since, numTriaged) <- List[(String, (Location, Location) => Unit, Int)](
          ("a triaged asset", (_, rome) => addTo(rome, triagedAsset()): Unit, 2),
          ("a sorted asset", (_, rome) => addTo(rome, sorted()): Unit, 0),
          ("a sorted asset in the Trash", (_, rome) => { val one = sorted(); addTo(rome, one); inTrash(one) }, 0),
          ("a sorted asset marked for purging", (_, rome) => { val one = sorted(); addTo(rome, one); purged(one) }, 2),
          ("another Triaged Location", (italy, _) => addWithin(italy, isInBrowse = false), 2),
          ("a Location of Browse", (italy, _) => addWithin(italy, isInBrowse = true), 1)
        )
      ) withClue(s"a Location, $what: ") {
        val italy = locations.addCategory(s"Italy, $what", fromTriage = true)
        val rome = locations.addLocation(s"Rome, $what", 41.9, 12.5, italy.id, fromTriage = true)
        def areTriaged = List(rome, italy).map(row => (locations.getById(row.persistedId): Location).isTriaged)
        val add = addTo(rome, sorted())
        areTriaged shouldBe List(false, false)
        since(italy, rome)
        undoes(add, back = 1)
        areTriaged shouldBe List.tabulate(2)(_ < numTriaged)
      }
    }

    val drafts = folders.add("Drafts", fromTriage = true)
    List.fill(2)(moveTo(drafts, sorted())).foreach(undoes(_, back = 1))
    isTriaged(drafts) shouldBe false

    val later = folders.add("Later", fromTriage = true)
    val oslo = locations.addLocation("Oslo", 59.9, 10.7, fromTriage = true)
    val changes = List(moveTo(later, sorted()), locations.setLocation(oslo.persistedId, ids(sorted())))
    withTriageOff(changes.foreach(undoes(_, back = 1)))
    isTriaged(later) shouldBe false
    (locations.getById(oslo.persistedId): Location).isTriaged shouldBe false
  }

  test("The Undo of a set puts each asset back in the Location it was in, and leaves one that has changed since") {

    /**
     * Setup:
     *
     * Six assets: two in one Location, two in another, one in a third, and one in none. All are set to a new Location. Then one
     * of the first Location is set elsewhere, one of the second is taken out of the new Location, and the third Location is
     * deleted.
     *
     * Assertions:
     *
     * The Undo counts four back and two left. Each of the four is where it was, the one from the deleted Location in it again,
     * under the ID it had. The two that changed stay as they are, and the new Location is empty.
     *
     * Edge cases:
     *
     * A second Undo of the same change finds nothing as it left it.
     */
    val List(first, second, third, target, elsewhere) =
      List("First", "Second", "Third", "Target", "Elsewhere").map(locations.addLocation(_, 38.7, -9.1)): @unchecked
    val assets @ List(back1, reset, back2, removed, back3, none) =
      List.fill(6)(testContext.insertAsset()): @unchecked
    locations.setLocation(first.persistedId, ids(back1, reset))
    locations.setLocation(second.persistedId, ids(back2, removed))
    locations.setLocation(third.persistedId, ids(back3))

    val change = locations.setLocation(target.persistedId, ids(assets*))
    locations.setLocation(elsewhere.persistedId, ids(reset))
    locations.removeAssets(target.persistedId, ids(removed))
    locations.delete(third.persistedId)

    undoes(change, back = 4, left = 2)
    locations.getMemberships(ids(assets*)) shouldBe Map(
      first.persistedId -> ids(back1),
      second.persistedId -> ids(back2),
      third.persistedId -> ids(back3),
      elsewhere.persistedId -> ids(reset))
    (locations.getById(third.persistedId): Location).name shouldBe "Third"

    undoes(change, back = 0, left = 6, isUndone = false)
  }

  test("The Undo of a set to a new Location deletes that one, unless it has changed since or was adopted") {

    /**
     * Setup:
     *
     * An asset in a Location is set to a new one in a triaged Category, from Browse and from Triage. Before each Undo, something
     * happens to the new Location, or to the asset. Then an asset, and then none, is set from Browse to a new Location that has
     * the name of a Triaged Location in a triaged Category.
     *
     * Assertions:
     *
     * The asset goes back unless it has left the new Location. The new Location is gone if it is empty, with its name and its
     * Category as given, and the Category is triaged again unless a Location of Browse is in it. The adopted Location stays, and
     * is triaged again with its Category. All of these count as undone, with no asset back too.
     *
     * Edge cases:
     *
     * An asset in the Trash that would come back to the new Location keeps it. A new Location deleted since is not added again.
     * One from Triage that the asset took into Browse is triaged again where it stays.
     */
    def byId(id: String): Option[Location] = locations.getAll.find(_.persistedId == id)
    def addTo(id: String): Asset = { val one = testContext.insertAsset(); locations.setLocation(id, ids(one)); one }

    for (
      (what, since, isBack, isKept, holdsSorted) <- List[(String, (String, Asset) => Unit, Boolean, Boolean, Boolean)](
        ("nothing", (_, _) => (), true, false, false),
        ("the Location renamed", (id, _) => locations.rename(id, s"Renamed ${UUID.randomUUID}"): Unit, true, true, false),
        ("the Location moved", (id, _) => locations.moveToCategory(id, None): Unit, true, true, false),
        ("given another asset", (id, _) => addTo(id): Unit, true, true, true),
        ("given one that is in the Trash", (id, _) => library.recycleAssets(ids(addTo(id))): Unit, true, true, true),
        ("the asset taken out", (id, asset) => locations.removeAssets(id, ids(asset)): Unit, false, false, false),
        ("the Location deleted", (id, _) => locations.delete(id): Unit, false, false, false)
      );
      fromTriage <- List(false, true)
    ) withClue(s"$what, from ${if (fromTriage) "Triage" else "Browse"}: ") {
      val home = locations.addLocation(s"Home ${UUID.randomUUID}", 38.7, -9.1)
      val italy = locations.addCategory(s"Italy ${UUID.randomUUID}", fromTriage = true)
      val asset = addTo(home.persistedId)
      val set =
        locations.setNewLocation(s"Rome ${UUID.randomUUID}", 41.9, 12.5, italy.id, ids(asset), fromTriage)
      val id = set.location.persistedId
      since(id, asset)

      undoes(set, back = if (isBack) 1 else 0, left = if (isBack) 0 else 1)
      locations.getLocationOfAsset(asset.persistedId).map(_.persistedId) shouldBe Option.when(isBack)(home.persistedId)
      val kept = byId(id)
      kept.map(_.isTriaged) shouldBe Option.when(isKept)(fromTriage && !holdsSorted)
      byId(italy.persistedId).map(_.isTriaged) shouldBe Some(!kept.exists(row => row.categoryId == italy.id && !row.isTriaged))
    }

    val spain = locations.addCategory("Spain", fromTriage = true)
    val madrid = locations.addLocation("Madrid", 40.4, -3.7, spain.id, fromTriage = true)
    for (assets <- List(List(testContext.insertAsset()), Nil)) withClue(s"adopted, ${assets.size} assets: ") {
      val set = locations.setNewLocation("MADRID", 0, 0, None, ids(assets*), fromTriage = false)
      List(madrid, spain).map(row => byId(row.persistedId).map(_.isTriaged)) shouldBe List(Some(false), Some(false))
      undoes(set, back = assets.size)
      List(madrid, spain).map(row => byId(row.persistedId).map(_.isTriaged)) shouldBe List(Some(true), Some(true))
      locations.getAssetIds(madrid.persistedId) shouldBe Set.empty
    }
  }

  test("The Undo of a removal or a delete leaves an asset that has another Location by then") {

    /**
     * Setup:
     *
     * Two assets in a Location, one taken out of it, and then the Location deleted. Both are set to another Location, and one of
     * them is recycled there.
     *
     * Assertions:
     *
     * The Undo of the delete adds the Location again, empty, and that of the removal undoes nothing. The two stay in the other
     * Location, the one in the Trash once it is restored.
     */
    val List(former, current) = List("Former", "Current").map(locations.addLocation(_, 38.7, -9.1)): @unchecked
    val List(taken, member) = List.fill(2)(testContext.insertAsset()): @unchecked
    locations.setLocation(former.persistedId, ids(taken, member))
    val removal = locations.removeAssets(former.persistedId, ids(taken))
    val deletion = locations.delete(former.persistedId)
    locations.setLocation(current.persistedId, ids(taken, member))
    library.recycleAssets(ids(member))

    undoes(deletion, back = 0, left = 1)
    undoes(removal, back = 0, left = 1, isUndone = false)
    library.restoreRecycledAssets(ids(member))
    locations.getMemberships(ids(taken, member)) shouldBe Map(current.persistedId -> ids(taken, member))
  }

  test("The Undo of a removal from a Stack puts the asset back as what it was there") {

    /**
     * Setup:
     *
     * Stacks of three and of two assets in a folder. A hidden asset is taken out of one of each, and the primary out of the
     * others.
     *
     * Assertions:
     *
     * The Undo says that the asset is back, and every row is as it was: the former primary hides the others again.
     *
     * Edge cases:
     *
     * An asset stacked with the rest after the primary was taken out stays in the Stack, under the former primary.
     */
    for (size <- List(3, 2); (what, taken) <- List("hidden" -> 1, "primary" -> 0)) withClue(s"$what of $size: ") {
      val assets = stackIn(folders.add(s"Trip ${UUID.randomUUID}"), size)
      val before = rows
      val change = stacks.remove(assets(taken).persistedId).change
      rows should not be before

      undoes(change, back = 1)
      rows shouldBe before
    }

    val folder = folders.add("Grown")
    val List(primary, second, third) = stackIn(folder, 3): @unchecked
    val change = stacks.remove(primary.persistedId).change
    val newcomer = datedAsset(Some(folder))
    stacks.stack(List(change.primaryId, newcomer.persistedId))
    undoes(change, back = 1)
    (stackWith(primary).head, stackWith(primary).toSet) shouldBe (primary.persistedId, ids(primary, second, third, newcomer))
  }

  test("The Undo of a removal from a Stack leaves an asset that can no longer go back") {

    /**
     * Setup:
     *
     * For each row of the table, a hidden asset is taken out of a Stack of three. Then it, the primary or the whole Stack is
     * changed.
     *
     * Assertions:
     *
     * The Undo says that it undid nothing and left the asset, and changes no row.
     */
    val elsewhere = folders.add("Elsewhere")
    for (
      (what, happens) <- List[(String, (Asset, Asset, Asset) => Unit)](
        "it was put in the Trash" -> ((_, _, taken) => library.recycleAssets(ids(taken)): Unit),
        "it was moved" -> ((_, _, taken) => moveTo(elsewhere, taken): Unit),
        "it hides another" -> ((_, _, taken) => stacked(taken, datedAsset(Some(folders.getById(taken.folderId): Folder)))),
        "the Stack was moved" -> ((primary, _, _) => moveTo(elsewhere, primary): Unit),
        "the Stack was put in the Trash" -> ((primary, _, _) => library.recycleAssets(ids(primary)): Unit),
        "the Stack has another primary" -> ((_, other, _) => stacks.makePrimary(other.persistedId): Unit)
      )
    ) withClue(s"$what: ") {
      val List(primary, other, taken) = stackIn(folders.add(s"Trip ${UUID.randomUUID}"), 3): @unchecked
      val change = stacks.remove(taken.persistedId).change
      happens(primary, other, taken)
      val before = rows

      undoes(change, back = 0, left = 1, isUndone = false)
      rows shouldBe before
    }
  }

  test("An Undo works once, for its account or an Admin, in its Library alone, and for an hour") {

    /**
     * Setup:
     *
     * For each reason to refuse an Undo, an asset is recycled. Its Undo is then requested after a first press, by its account or
     * by an Admin, by another User, in another Library, there by an Admin too, once three newer changes push it out, one of them
     * very large, and an hour after the change. Four assets are also sorted out of Triage, and the Undo of each sort fails, as
     * Triage is off: one after two newer changes and before a very large third, one with no newer change, one while three newer
     * changes are made, one of them very large, and one that an Admin with three such changes of its own presses, after two newer
     * changes of its account.
     *
     * Mocks:
     *
     * The clock, so that an hour passes at once.
     *
     * Assertions:
     *
     * Each time both the read of the change and the Undo are refused in the same words, and no row of the Library changes. An
     * Undo that failed works once Triage is on again.
     *
     * Edge cases:
     *
     * A refusal takes nothing from the account that made the change: its Undo works afterwards, unless it was used, pushed out or
     * has expired. After two newer changes of the account in the Library and three of others, and just before the hour, it still
     * works. One that failed is as old as before, so it is the first that a newer change pushes out, and those made while it ran
     * push it out too. One that failed for an Admin is still a change of its account: it pushes out none of the Admin's, and is
     * the first that a newer change of its account pushes out. What has expired is forgotten without another change: it stays
     * refused with the clock set back. A change without an entry in the Library history is not remembered, as that is an error of
     * its operation. On PostgreSQL, an Admin's press is refused while that of the account still waits to begin.
     */
    var passed = Duration.ZERO
    val service = undosAfter(passed)
    val (owner, home) = (testContext.user, testContext.repository)
    val (otherUser, admin, otherLibrary) =
      (testContext.persistUser(), testContext.persistAdmin(), testContext.persistRepository())
    def asset(isTriaged: Boolean = false): Asset =
      testContext.insertAsset(testContext.makeAsset(repository = Some(home), user = Some(owner), isTriaged = isTriaged))
    def recycled(): String = remembered(library.recycleAssets(ids(asset())).change, service).get
    def sorted(): String = remembered(triage.sortAssets(ids(asset(isTriaged = true))), service).get
    def veryLarge(): String = remembered(recycleOf(Const.Undo.MAX_ASSETS), service).get
    def fails(undo: String): Unit = a[FeatureOffException] should be thrownBy service.undo(undo)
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
        ("a press after an Admin's", undo => { switchContextUser(admin); service.undo(undo); asOwner() }, false),
        ("an Admin's press after the owner's", undo => { service.undo(undo); switchContextUser(admin) }, false),
        ("another User", _ => switchContextUser(otherUser), true),
        ("another Library", _ => switchContextRepo(otherLibrary), true),
        ("an Admin in another Library", _ => { switchContextUser(admin); switchContextRepo(otherLibrary) }, true),
        ("three newer changes, one very large", _ => { veryLarge(); List.fill(2)(recycled()) }, false),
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

    an[IllegalStateException] should be thrownBy service.remember(recycleOf(1), entryId = None)

    val undo = recycled()
    List.fill(2)(recycled())
    for (switch <- List(() => switchContextUser(otherUser), () => switchContextRepo(otherLibrary))) {
      switch()
      List.fill(3)(remembered(recycleOf(1), service))
      asOwner()
    }
    passed = Const.Undo.LIFETIME.minusMinutes(1)
    service.dropExpired()
    service.changeOf(undo).kind shouldBe "recycle"
    service.undo(undo) shouldBe works
    asOwner()

    val expired = recycled()
    passed = Const.Undo.LIFETIME
    service.dropExpired()
    asOwner()
    refuses(service.undo(expired))

    val oldest = sorted()
    val List(newer, _) = List.fill(2)(recycled()): @unchecked
    withTriageOff(fails(oldest))
    service.changeOf(oldest).kind shouldBe "sort"
    veryLarge()
    refuses(service.undo(oldest))
    service.undo(newer) shouldBe works

    val failed = sorted()
    withTriageOff(fails(failed))
    service.undo(failed) shouldBe Undone("sort", isUndone = true, back = 1, left = 0)

    val overtaken = sorted()
    withTriageOff {
      val (madeMeanwhile, failing, failure) = testApp.txManager.withTransaction {
        // Holds up the Undo, which has taken its change by then
        folders.lockTree()
        val (failing, failure) = onAnotherThread(fails(overtaken))
        Eventually.eventually(Eventually.timeout(Span(30, Seconds)))(refuses(service.changeOf(overtaken)))
        veryLarge()
        (List.fill(2)(recycled()), failing, failure)
      }
      joined(failing)
      failure.get.foreach(throw _)
      refuses(service.changeOf(overtaken))
      madeMeanwhile.map(service.undo) shouldBe List.fill(2)(works)
    }

    val failedForAdmin = sorted()
    List.fill(2)(recycled())
    switchContextUser(admin)
    veryLarge()
    val ofAdmin = List.fill(2)(recycled())
    withTriageOff(fails(failedForAdmin))
    service.changeOf(failedForAdmin).kind shouldBe "sort"
    ofAdmin.map(service.undo) shouldBe List.fill(2)(works)
    asOwner()
    recycled()
    refuses(service.undo(failedForAdmin))

    if (testApp.dataSourceType == Const.DbEngineName.POSTGRES) {
      val pressedTwice = recycled()
      whileHolding(folders.lockTree())(
        () => service.undo(pressedTwice) shouldBe works: Unit,
        ends { switchContextUser(admin); refuses(service.undo(pressedTwice)) })
    }
  }

  test("An Undo writes an entry linked to that of the change, in one transaction with what it puts back") {

    /**
     * Setup:
     *
     * A User moves two assets into a folder three times. An Admin undoes the first move. The assets of the second are moved on
     * before its Undo. The third is remembered under an ID of no entry, so that the Undo fails only as its own entry is written,
     * after the assets are back.
     *
     * Assertions:
     *
     * The first Undo writes one entry, which names that of the move and the Admin. The second puts nothing back and writes none.
     * The third fails, changes no row and writes none, and its change can still be undone.
     */
    val List(trips, further) = List("Trips", "Further").map(folders.add(_)): @unchecked
    val owner = testContext.user
    val admin = storedAccount(testContext.makeAdminUser())
    def moved(): (List[Asset], LibraryChange, Option[String]) = {
      val assets = List.fill(2)(testContext.insertAsset())
      val change = moveTo(trips, assets*)
      (assets, change, RequestContext.libraryHistoryEntryId.value)
    }

    val (_, change, entryId) = moved()
    val undo = undos.remember(change, entryId).get
    val before = entries
    switchContextUser(admin)
    undos.undo(undo).back shouldBe 2
    entries.diff(before).map(entry => (entry.action, entry.undoesId, entry.actor)) shouldBe
      List((HistoryAction.ChangeUndone, entryId, Some(AccountSnapshot.of(admin))))
    switchContextUser(owner)

    val (assets, overtaken, overtakenId) = moved()
    moveTo(further, assets*)
    val beforeNothing = entries
    undos.undo(undos.remember(overtaken, overtakenId).get).isUndone shouldBe false
    entries shouldBe beforeNothing

    val (_, failing, _) = moved()
    val kept = undos.remember(failing, Some(UUID.randomUUID.toString)).get
    val beforeFailure = testContext.rowsOf(RequestContext.getRepository)
    a[NotFoundException] should be thrownBy undos.undo(kept)
    testContext.rowsOf(RequestContext.getRepository) shouldBe beforeFailure
    undos.changeOf(kept) shouldBe failing
  }

  test("An Undo that puts nothing back can be used once the later changes are undone") {

    /**
     * Setup:
     *
     * An asset is moved into a folder and then to the Trash. The Undo of the move is pressed before that of the recycle, and
     * again after it. A Curation outcome is undone in Curation while a press of the same Undo in the history has taken it, which
     * is made up by remembering the outcome again afterwards.
     *
     * Assertions:
     *
     * The first press puts nothing back and leaves the move undoable. The second returns the asset to its first folder, and a
     * third is refused. The outcome's press puts nothing back, and is refused from then on.
     *
     * Edge cases:
     *
     * The press that put nothing back does not renew the hour of the move.
     */
    var passed = Duration.ZERO
    val service = undosAfter(passed)
    val List(home, trips) = List("Home", "Trips").map(folders.add(_)): @unchecked
    def movedThenRecycled(): (Asset, String, String) = {
      val asset = datedAsset(Some(home))
      val move = remembered(moveTo(trips, asset), service).get
      (asset, move, remembered(library.recycleAssets(ids(asset)).change, service).get)
    }
    val nothing = Undone("move", isUndone = false, back = 0, left = 1)

    val (asset, move, recycle) = movedThenRecycled()
    service.undo(move) shouldBe nothing
    service.undo(recycle).back shouldBe 1
    service.undo(move) shouldBe Undone("move", isUndone = true, back = 1, left = 0)
    now(asset).folderId shouldBe home.persistedId
    an[UndoGoneException] should be thrownBy service.undo(move)

    val (_, expiring, _) = movedThenRecycled()
    passed = Const.Undo.LIFETIME.minusMinutes(1)
    service.undo(expiring) shouldBe nothing
    passed = Const.Undo.LIFETIME
    an[UndoGoneException] should be thrownBy service.undo(expiring)

    val frames = List.fill(3)(triagedAsset())
    testContext.setAssetSequence(frames, UUID.randomUUID.toString)
    val outcome = curation.resolve(ids(frames.head), ids(frames.tail*), None)
    val entryId = RequestContext.libraryHistoryEntryId.value
    curation.reopen(outcome.undo)
    undos.remember(outcome.change, entryId): Unit
    undos.undo(entryId.get).isUndone shouldBe false
    an[UndoGoneException] should be thrownBy undos.undo(entryId.get)
  }

  test("Curation can be undone there or from the history, and either way takes the other with it") {

    /**
     * Setup:
     *
     * A Sequence of three frames is curated, with the first kept, and the change is remembered under its entry. It is undone in
     * Curation or by its entry, by an Admin too. Then the Sequence is curated again just so, and the other Undo of the first
     * outcome is pressed. One more outcome is undone in Curation by a sealed Undo that names no entry, as one from before the
     * upgrade.
     *
     * Assertions:
     *
     * The first Undo puts all rows back and writes one entry, for the three frames, which names that of the outcome. The other
     * changes no row and writes no entry: by the entry it is refused, and in Curation it says that no frame came back. The sealed
     * Undo with no entry puts all rows back too, and its entry names none.
     *
     * Edge cases:
     *
     * The second outcome leaves the kept frame out of its Sequence once more, so the frame's row alone would let the other Undo
     * put it back there. A server that has started again since has forgotten what it remembered, but not the entries.
     */
    val owner = testContext.user
    val admin = storedAccount(testContext.makeAdminUser())
    def undoFromHistory(outcome: CurationOutcome, entryId: String): Unit = undos.undo(entryId): Unit
    def undoInCuration(outcome: CurationOutcome, entryId: String): Unit = curation.reopen(outcome.undo): Unit
    def undoAsAdmin(outcome: CurationOutcome, entryId: String): Unit = {
      switchContextUser(admin)
      try undoFromHistory(outcome, entryId)
      finally switchContextUser(owner)
    }
    def isRefused(outcome: CurationOutcome, entryId: String): Unit =
      an[UndoGoneException] should be thrownBy undoFromHistory(outcome, entryId)
    def bringsNothing(outcome: CurationOutcome, entryId: String): Unit =
      curation.reopen(outcome.undo) shouldBe RestoreResult(Set.empty, Set.empty)
    def withoutEntry(outcome: CurationOutcome, entryId: String): Unit =
      curation.reopen(
        testApp.service.undoSigner.seal(
          outcome.change.restoration,
          RequestContext.getRepository.persistedId,
          owner.persistedId,
          Instant.now.plusSeconds(60))): Unit

    for (
      (how, undoFirst, undoOther, isLinked) <-
        List[(String, (CurationOutcome, String) => Unit, Option[(CurationOutcome, String) => Unit], Boolean)](
          ("in Curation, then by the entry", undoInCuration, Some(isRefused), true),
          ("by the entry, then in Curation", undoFromHistory, Some(bringsNothing), true),
          ("by an Admin, then in Curation", undoAsAdmin, Some(bringsNothing), true),
          ("in Curation twice", undoInCuration, Some(bringsNothing), true),
          ("in Curation with no entry", withoutEntry, None, false)
        )
    ) withClue(s"$how: ") {
      val frames = List.fill(3)(triagedAsset())
      testContext.setAssetSequence(frames, UUID.randomUUID.toString)
      def curate(): (CurationOutcome, String) = {
        val outcome = curation.resolve(ids(frames.head), ids(frames.tail*), None)
        (outcome, undos.remember(outcome.change, RequestContext.libraryHistoryEntryId.value).get)
      }
      val before = rows
      val (outcome, entryId) = curate()

      val formerEntries = entries
      undoFirst(outcome, entryId)
      rows shouldBe before
      entries.diff(formerEntries).map(entry => (entry.action, entry.undoesId, entry.assets)) shouldBe
        List((HistoryAction.ChangeUndone, Option.when(isLinked)(entryId), Some(3)))

      undoOther.foreach {
        undo =>
          curate()
          val (after, entriesAfter) = (rows, entries)
          undo(outcome, entryId)
          rows shouldBe after
          entries shouldBe entriesAfter
      }
    }
  }

  test("The newest three changes of an account in a Library are always kept, and older ones while all are small") {

    /**
     * Setup:
     *
     * Another User in the Library, or the same account in another Library, makes four small changes, and then the account makes
     * four. A larger one follows, which puts all of them two over the limit, and then one as large as the limit. This is done for
     * the limit of the assets and for that of the former texts. The changes are made up, so no asset is touched.
     *
     * Mocks:
     *
     * The clock, so that an hour passes at once.
     *
     * Assertions:
     *
     * A fourth small change leaves the first undoable. Two over the limit, the two oldest that are not among the newest three of
     * their account in their Library are gone, and the next one is kept. The last change pushes out every one but the newest
     * three of each.
     *
     * Edge cases:
     *
     * What is kept at the limit exactly stays. One as large as the limit that has expired pushes nothing out.
     */
    var passed = Duration.ZERO
    val (owner, home) = (testContext.user, testContext.repository)
    val (otherUser, otherLibrary) = (testContext.persistUser(), testContext.persistRepository())

    def textsOf(size: Int): LibraryChange = {
      val former = HeldValue(FieldValue.Text("x" * size), presetId = None)
      LibraryChange.EditFields(List(FieldValuesChange("field", before = Set(former), after = Set.empty, assetIds = Set("asset"))))
    }

    for {
      (limit, max, changeOf) <- List[(String, Int, Int => LibraryChange)](
        ("assets", Const.Undo.MAX_ASSETS, recycleOf),
        ("former texts", Const.Undo.MAX_FORMER_CHARACTERS.toInt, textsOf))
      (whose, account, repository) <- List(("another User's", otherUser, home), ("of another Library", owner, otherLibrary))
    } withClue(s"$limit, others $whose: ") {
      val service = undosAfter(passed)
      def asOwner(): Unit = {
        switchContextUser(owner)
        switchContextRepo(home)
      }
      def asOther(): Unit = {
        switchContextUser(account)
        switchContextRepo(repository)
      }
      def remember(size: Int): String = remembered(changeOf(size), service).get
      def kept(undos: List[String]): List[Boolean] = undos.map(undo => Try(service.changeOf(undo)).isSuccess)

      passed = Duration.ZERO
      asOther()
      val others = List.fill(4)(remember(1))
      asOwner()
      val own = List.fill(4)(remember(1))
      kept(own) shouldBe List(true, true, true, true)

      val larger = remember(max - 6)
      kept(own :+ larger) shouldBe List(false, true, true, true, true)
      asOther()
      kept(others) shouldBe List(false, true, true, true)

      asOwner()
      val asLarge = remember(max)
      kept(own ++ List(larger, asLarge)) shouldBe List(false, false, false, true, true, true)
      asOther()
      kept(others) shouldBe List(false, true, true, true)

      remember(max)
      passed = Const.Undo.LIFETIME
      asOwner()
      kept(List.fill(4)(remember(1))) shouldBe List(true, true, true, true)
    }
  }
}
