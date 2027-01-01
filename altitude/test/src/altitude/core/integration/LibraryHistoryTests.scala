package altitude.core.integration

import altitude.test.IntegrationTestUtil.generateRandomImagBytesBgr
import altitude.test.TestContext
import java.nio.file.Files
import java.nio.file.Path
import java.sql.SQLException
import java.time.LocalDateTime
import java.util.UUID
import org.apache.commons.io.FileUtils
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import scala.util.Random

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.RequestContext
import altitude.core.models.AccountSnapshot
import altitude.core.models.Album
import altitude.core.models.Asset
import altitude.core.models.CaptureDateSource
import altitude.core.models.CustomFieldForm
import altitude.core.models.CustomFieldType
import altitude.core.models.EditCrop
import altitude.core.models.EditRecipe
import altitude.core.models.ExternalFolderSpec
import altitude.core.models.Face
import altitude.core.models.Feature
import altitude.core.models.FieldChange
import altitude.core.models.Folder
import altitude.core.models.HistoryAction
import altitude.core.models.HistoryChange
import altitude.core.models.HistoryDetail
import altitude.core.models.HistoryNumbers
import altitude.core.models.HistoryProperty
import altitude.core.models.HistoryValue
import altitude.core.models.HistoryValues
import altitude.core.models.Import
import altitude.core.models.ImportOutcome
import altitude.core.models.ImportSource
import altitude.core.models.LibraryChange
import altitude.core.models.LibraryHistoryEntry
import altitude.core.models.Location
import altitude.core.models.Person
import altitude.core.models.SeenVersion
import altitude.core.models.Settings
import altitude.core.models.User
import altitude.core.models.WatchFolder
import altitude.core.models.WatchFolderSpec
import altitude.core.service.PersonService.FaceTarget
import altitude.core.util.CaptureDate
import altitude.core.util.SearchQuery
import altitude.core.util.SortKey

/** The Library history: which changes write an entry, and what it says */
@DoNotDiscover class LibraryHistoryTests(override val testApp: Altitude)
  extends NearDuplicatePhotos
  with CustomFields
  with WholeSearches {

  private def history = testApp.service.libraryHistory
  private def library = testApp.service.library
  private def folders = testApp.service.folder
  private def albums = testApp.service.album
  private def locations = testApp.service.location
  private def triage = testApp.service.triage
  private def curation = testApp.service.curation
  private def purge = testApp.service.purge
  private def stacks = testApp.service.stack
  private def versions = testApp.service.version
  private def people = testApp.service.person
  private def watchFolders = testApp.service.watchFolder
  private def imports = testApp.service.imports
  private def nearDuplicates = testApp.service.nearDuplicate

  /** Where each test has the directories of its Watch folders and External folders */
  private var directories: Path = scala.compiletime.uninitialized

  override def beforeEach(): Unit = {
    super.beforeEach()
    directories = Files.createTempDirectory("altitude-history").toRealPath()
  }

  override def afterEach(): Unit =
    try {
      testApp.txManager.withTransaction(update("DELETE FROM import_watch_folder"))
      forgetExternalFolders()
      FileUtils.deleteDirectory(directories.toFile)
    } finally super.afterEach()

  private def entries = testContext.historyEntries

  /** What `f` returned, or threw, and the entries that it added to the context repository's history */
  private def recordedBy[T](f: => T): (Either[Throwable, T], List[LibraryHistoryEntry]) = {
    val before = entries.map(_.persistedId).toSet
    val result = scala.util.Try(f).toEither
    (result, entries.filterNot(entry => before.contains(entry.persistedId)))
  }

  /** A name that no other row of a test uses */
  private def named(name: String): String = s"$name ${UUID.randomUUID}"

  private def folder(name: String, parent: Option[Folder] = None): Folder = folders.add(named(name), parent.flatMap(_.id))

  private def dated(folder: Folder, date: String): Asset =
    testContext.insertAsset(testContext.makeAsset(folder = Some(folder), originalCreatedAt = Some(LocalDateTime.parse(date))))

  private def location(name: String): Location = locations.addLocation(named(name), 38.7, -9.1)

  /** A whole search that matches these assets alone, in Browse and Triage unless the view says otherwise */
  private def matching(assets: Seq[Asset], view: Map[String, Any] = SearchQuery.repositoryView(withTriaged = true)): SearchQuery =
    new SearchQuery(params = view, exceptIds = testApp.service.search.matchingIds(new SearchQuery(params = view)) -- ids(assets*))

  /** A live asset with the content of this one, which is in the Trash */
  private def insertDuplicateOf(trashed: Asset): Asset =
    testContext.insertAsset(testContext.makeAsset().copy(checksum = trashed.checksum))

  private def countedIn(values: (Option[String], Int)*): HistoryValues = HistoryValues.counted(values.toMap)

  /**
   * One person's action, by the call that a request makes, and what its entry says. `assets` are all that it changed, and none
   * where the action is of no asset. The context account acts, unless it is done `by` another or is that of a scan. An Undo names
   * the entry that it `undoes`, which has the file names.
   */
  private case class Act(
      call: () => Any,
      names: List[String] = Nil,
      assets: Option[Seq[Asset]] = None,
      changes: List[HistoryChange] = Nil,
      numbers: HistoryNumbers = HistoryNumbers(),
      undoes: Option[String] = None,
      by: Option[User] = None,
      isOfScan: Boolean = false)

  /** A kind of action, with what sets up the rows for one */
  private case class Recorded(action: HistoryAction, how: String, act: () => Act)

  private def ofAssets: List[Recorded] = {
    def movedTo(path: String, from: (Option[String], Int)*): List[HistoryChange] =
      List(HistoryChange(HistoryProperty.Folder, from = countedIn(from*), to = HistoryValues.of(path)))
    def trashedFrom(from: (Option[String], Int)*): List[HistoryChange] =
      List(HistoryChange(HistoryProperty.Folder, from = countedIn(from*)))

    /** Two assets in a folder, one in a folder below it and one in Triage without a folder */
    class Places {
      val inbox: Folder = folder("Inbox")
      val old: Folder = folder("Old", Some(inbox))
      val assets: List[Asset] =
        insert(isTriaged = true) :: testContext.insertAssetIn(old) :: List.fill(2)(testContext.insertAssetIn(inbox))
      val from: List[(Option[String], Int)] =
        List(None -> 1, Some(s"${inbox.name} › ${old.name}") -> 1, Some(inbox.name) -> 2)
    }

    /** Three frames of one Sequence, and a fourth that is in the Trash already */
    class Burst {
      val sequenceId: String = UUID.randomUUID.toString
      val frames: List[Asset] = List.fill(3)(insert(isTriaged = true))
      val trashed: Asset = insert(isTriaged = true)
      testContext.setAssetSequence(trashed :: frames, sequenceId)
      library.recycleAssets(ids(trashed))
    }

    /** The assets of [[Places]] in the Trash, whose folders are deleted, with one that has a live duplicate */
    class Trashed {
      val places = new Places
      val duplicate: Asset = testContext.insertAssetIn(places.inbox)
      library.recycleAssets(ids(duplicate :: places.assets*))
      library.deleteFolderById(places.inbox.persistedId)
      insertDuplicateOf(duplicate)
      val all: Set[String] = ids(duplicate :: places.assets*)
      val restored: List[HistoryChange] = List(HistoryChange(HistoryProperty.Folder, to = countedIn(places.from*)))
    }
    def recycled(count: Int): List[Asset] = {
      val assets = List.fill(count)(insert())
      library.recycleAssets(ids(assets*))
      assets
    }
    def curated(kept: Int, trashed: Int) = HistoryNumbers(kept = Some(kept), trashed = Some(trashed))

    List(
      Recorded(
        HistoryAction.AssetsMoved,
        "picked assets, one of them there already",
        () => {
          val (places, trips) = (new Places, folder("Trips"))
          val paris = folder("Paris", Some(trips))
          val path = s"${trips.name} › ${paris.name}"
          val all = testContext.insertAssetIn(paris) :: places.assets
          Act(
            () => library.moveAssetsToFolder(ids(all*), paris.persistedId),
            List(path),
            Some(places.assets),
            movedTo(path, places.from*))
        }
      ),
      Recorded(
        HistoryAction.AssetsMoved,
        "to the top level, out of the Trash",
        () => {
          val places = new Places
          library.recycleAssets(ids(places.assets*))
          Act(
            () => library.moveAssetsToFolder(ids(places.assets*), testContext.repository.rootFolderId),
            List("Top level"),
            Some(places.assets),
            movedTo("Top level", places.from*)
          )
        }
      ),
      Recorded(
        HistoryAction.AssetsMoved,
        "a whole search, to a new folder",
        () => {
          val (places, trips, name) = (new Places, folder("Trips"), named("Rome"))
          val path = s"${trips.name} › $name"
          Act(
            () => library.moveMatchingToNewFolder(matching(places.assets), None, name, trips.persistedId),
            List(path),
            Some(places.assets),
            movedTo(path, places.from*))
        }
      ),
      Recorded(
        HistoryAction.AssetsTrashed,
        "picked assets",
        () => {
          val places = new Places
          Act(() => library.recycleAssets(ids(places.assets*)), assets = Some(places.assets), changes = trashedFrom(places.from*))
        }
      ),
      Recorded(
        HistoryAction.AssetsTrashed,
        "a whole search, whose Stack hides an asset",
        () => {
          val inbox = folder("Inbox")
          val assets = List.fill(3)(testContext.insertAssetIn(inbox))
          stacked(assets*)
          Act(
            () => library.recycleMatching(matching(assets.take(1)), None),
            assets = Some(assets),
            changes = trashedFrom(Some(inbox.name) -> 3))
        }
      ),
      Recorded(
        HistoryAction.AssetsRestored,
        "picked assets, one of them a duplicate and one not in the Trash",
        () => {
          val trashed = new Trashed
          Act(
            () => library.restoreRecycledAssets(trashed.all ++ ids(insert())),
            assets = Some(trashed.places.assets),
            changes = trashed.restored,
            numbers = HistoryNumbers(duplicate = Some(1))
          )
        }
      ),
      Recorded(
        HistoryAction.AssetsRestored,
        "a whole search",
        () => {
          val trashed = new Trashed
          Act(
            () => library.restoreMatching(matching(trashed.places.assets, TRASH), None),
            assets = Some(trashed.places.assets),
            changes = trashed.restored)
        }
      ),
      Recorded(
        HistoryAction.AssetsPurged,
        "picked assets, one of them not in the Trash",
        () => {
          val assets = recycled(2)
          Act(() => purge.purgeSelectedAssets(ids(insert() :: assets*)), assets = Some(assets))
        }
      ),
      Recorded(
        HistoryAction.AssetsPurged,
        "a whole search",
        () => {
          val assets = recycled(3).take(2)
          val search = matching(assets, TRASH)
          val confirmed = purge.countPurge(search).bound
          Act(() => purge.purgeMatching(search, None, confirmed), assets = Some(assets))
        }
      ),
      Recorded(
        HistoryAction.TrashEmptied,
        "after a purge of what was in it",
        () => {
          purge.purgeRecycleBin()
          val assets = recycled(3)
          Act(() => purge.purgeRecycleBin(), assets = Some(assets))
        }
      ),
      Recorded(
        HistoryAction.AssetsSorted,
        "picked assets",
        () => {
          val assets = List.fill(2)(insert(isTriaged = true))
          Act(() => triage.sortAssets(ids(insert() :: assets*)), assets = Some(assets))
        }
      ),
      Recorded(
        HistoryAction.AssetsSorted,
        "a whole search",
        () => {
          val assets = List.fill(2)(insert(isTriaged = true))
          Act(() => triage.sortMatching(matching(assets, SearchQuery.TRIAGE_VIEW), None), assets = Some(assets))
        }
      ),
      Recorded(
        HistoryAction.AssetsCurated,
        "a Sequence, with a frame that was in the Trash already",
        () => {
          val burst = new Burst
          Act(
            () => curation.resolve(ids(burst.frames.head), ids(burst.trashed :: burst.frames.tail*), Some(burst.sequenceId)),
            assets = Some(burst.frames),
            numbers = curated(kept = 1, trashed = 2)
          )
        }
      ),
      Recorded(
        HistoryAction.AssetsCurated,
        "a Sequence, with every frame kept",
        () => {
          val burst = new Burst
          Act(
            () => curation.resolve(ids(burst.frames*), Set.empty, Some(burst.sequenceId)),
            assets = Some(burst.frames),
            numbers = curated(kept = 3, trashed = 0))
        }
      ),
      Recorded(
        HistoryAction.AssetsCurated,
        "with no frame kept",
        () => {
          val burst = new Burst
          Act(
            () => curation.recycle(ids(burst.trashed :: burst.frames*)),
            assets = Some(burst.frames),
            numbers = curated(kept = 0, trashed = 3))
        }
      ),
      Recorded(
        HistoryAction.AssetsStacked,
        "an asset with a Stack, by its primary",
        () => {
          val assets = List.fill(3)(insert())
          stacked(assets.tail*)
          Act(() => stacks.stack(assets.take(2).map(_.persistedId)), assets = Some(assets))
        }
      ),
      Recorded(
        HistoryAction.AssetsUnstacked,
        "two Stacks, one by an asset that it hides, and an asset of none",
        () => {
          val assets = List.fill(5)(insert())
          stacked(assets.take(3)*)
          stacked(assets.drop(3)*)
          Act(() => stacks.unstack(ids(insert(), assets(1), assets(3))), assets = Some(assets))
        }
      ),
      Recorded(
        HistoryAction.PrimaryChosen,
        "a hidden asset",
        () => {
          val assets = List.fill(3)(insert())
          stacked(assets*)
          Act(() => stacks.makePrimary(assets.last.persistedId), assets = Some(assets.takeRight(1)))
        }
      ),
      Recorded(
        HistoryAction.RemovedFromStack,
        "a hidden asset",
        () => {
          val assets = List.fill(3)(insert())
          stacked(assets*)
          Act(() => stacks.remove(assets.last.persistedId), assets = Some(assets.takeRight(1)))
        }
      ),
      Recorded(
        HistoryAction.DuplicatesAccepted,
        "two sets, one with two copies",
        () => {
          val photos @ List(kept, other, copy, second, third) = List.fill(5)(checkedPhoto()): @unchecked
          pair(kept, copy -> 1, second -> 1)
          pair(other, third -> 1)
          Act(
            () => nearDuplicates.accept(List(choice(kept, copy, second), choice(other, third))),
            assets = Some(photos),
            numbers = HistoryNumbers(kept = Some(2), trashed = Some(3), sets = Some(2))
          )
        }
      ),
      Recorded(
        HistoryAction.DuplicatesDismissed,
        "two sets, one of them dismissed already",
        () => {
          val List(one, other, former, formerCopy) = List.fill(4)(checkedPhoto()): @unchecked
          pair(one, other -> 1)
          pair(former, formerCopy -> 1)
          nearDuplicates.dismiss(List(ids(former, formerCopy)))
          Act(
            () => nearDuplicates.dismiss(List(ids(one, other), ids(former, formerCopy))),
            assets = Some(List(one, other)),
            numbers = HistoryNumbers(sets = Some(1)))
        }
      )
    )
  }

  private def ofDetails: List[Recorded] = {
    import FieldChange.Action.{ Add, Clear, Remove }
    def edited(field: String, from: HistoryValues, to: HistoryValues): HistoryChange =
      HistoryChange(HistoryProperty.Field, Some(field), from, to)

    /** Three assets, with a Client each but the last, and with one or two moods. Their fields are listed as they are named here. */
    class Edited {
      val List(client, mood) = List("Client", "Mood").map(named): @unchecked
      private val clientId = fields.add(client, CustomFieldType.Keyword, isMultiple = Some(false)).persistedId
      private val moodId = testContext.addFieldWithPresets(mood, CustomFieldType.Keyword, isMultiple = true, "Calm", "Wild")
      val assets: List[Asset] = List.fill(3)(insert())
      values.add(ids(assets.head), clientId, Seq("ACME"))
      values.add(ids(assets(1)), clientId, Seq("Berg"))
      values.add(ids(assets*), moodId, Seq("Wild"))
      values.add(ids(assets.last), moodId, Seq("Calm"))

      val fieldChanges: Seq[FieldChange] =
        Seq(FieldChange(moodId, Remove, Seq("Wild")), FieldChange(clientId, Add, Seq("Berg")))
      val changes: List[HistoryChange] = List(
        edited(client, countedIn(Some("ACME") -> 1, None -> 1), countedIn(Some("Berg") -> 2)),
        edited(mood, countedIn(Some("Wild") -> 3, Some("Calm") -> 1), countedIn(None -> 2, Some("Calm") -> 1))
      )
    }

    /** Two assets whose notes are too long, with the first's, for a change of them to have an Undo */
    class LongNotes {
      val notes: String = named("Notes")
      val id: String = fields.add(notes, CustomFieldType.Text, isMultiple = Some(false)).persistedId
      val assets: List[Asset] = List.fill(2)(insert())
      values.add(ids(assets*), id, Seq("Short"))
      testApp.txManager.withTransaction(
        update(
          "UPDATE custom_field_value SET value_text = ? WHERE field_id = ? AND asset_id = ?",
          "x" * (Const.Undo.MAX_FORMER_CHARACTERS.toInt + 1),
          id,
          assets.head.persistedId
        ))
    }

    /** An asset with one value in a field that takes one, and one with two values in a field that takes several */
    class Valued {
      val List(client, mood) = List("Client", "Mood").map(named): @unchecked
      val clientId: String = fields.add(client, CustomFieldType.Keyword, isMultiple = Some(false)).persistedId
      val moodId: String = fields.add(mood, CustomFieldType.Keyword, isMultiple = Some(true)).persistedId
      val asset: Asset = insert()
      val id: String = asset.persistedId
      values.add(ids(asset), clientId, Seq("ACME"))
      values.add(ids(asset), moodId, Seq("Calm", "Wild"))
    }
    val calmAndWild = countedIn(Some("Calm") -> 1, Some("Wild") -> 1)

    List(
      Recorded(
        HistoryAction.FieldValueSet,
        "in place of another",
        () => {
          val valued = new Valued
          Act(
            () => values.addToOne(valued.id, valued.clientId, "Berg"),
            List(valued.client),
            Some(Seq(valued.asset)),
            List(edited(valued.client, countedIn(Some("ACME") -> 1), countedIn(Some("Berg") -> 1)))
          )
        }
      ),
      Recorded(
        HistoryAction.FieldValueSet,
        "the first of a yes or no",
        () => {
          val (released, asset) = (named("Released"), insert())
          val fieldId = fields.add(released, CustomFieldType.Boolean).persistedId
          Act(
            () => values.addToOne(asset.persistedId, fieldId, "true"),
            List(released),
            Some(Seq(asset)),
            List(edited(released, countedIn(None -> 1), countedIn(Some("Yes") -> 1)))
          )
        }
      ),
      Recorded(
        HistoryAction.FieldValueRemoved,
        "one of two",
        () => {
          val valued = new Valued
          Act(
            () => values.removeFromOne(valued.id, valued.moodId, "wild"),
            List(valued.mood),
            Some(Seq(valued.asset)),
            List(edited(valued.mood, calmAndWild, countedIn(Some("Calm") -> 1)))
          )
        }
      ),
      Recorded(
        HistoryAction.FieldCleared,
        "of two values",
        () => {
          val valued = new Valued
          Act(
            () => values.clearOne(valued.id, valued.moodId),
            List(valued.mood),
            Some(Seq(valued.asset)),
            List(edited(valued.mood, calmAndWild, countedIn(None -> 1))))
        }
      ),
      Recorded(
        HistoryAction.DatesShifted,
        "picked assets, one of them without a date",
        () => {
          val inbox = folder("Inbox")
          val assets = List("2024-03-01T10:00:00", "2024-02-28T23:30:15").map(dated(inbox, _))
          Act(
            () => library.shiftDates(ids(testContext.insertAssetIn(inbox) :: assets*), minutes = 60),
            assets = Some(assets),
            changes = List(
              HistoryChange(
                HistoryProperty.CreatedDate,
                from = HistoryValues.of("2024-02-28T23:30:15"),
                to = HistoryValues.of("2024-02-29T00:30:15"))),
            numbers = HistoryNumbers(minutes = Some(60))
          )
        }
      ),
      Recorded(
        HistoryAction.DatesSet,
        "picked assets, one of them with that date already",
        () => {
          val inbox = folder("Inbox")
          val date = CaptureDate(LocalDateTime.parse("2024-07-04T08:09"), CaptureDateSource.Manual)
          val assets = List(dated(inbox, "2024-03-01T10:00:00"), testContext.insertAssetIn(inbox))
          val already = testContext.insertAssetIn(inbox)
          library.setDate(ids(already), date)
          Act(
            () => library.setDate(ids(already :: assets*), date),
            assets = Some(assets),
            changes = List(HistoryChange(HistoryProperty.DateTaken, to = HistoryValues.of("2024-07-04T08:09")))
          )
        }
      ),
      Recorded(
        HistoryAction.DatesSet,
        "a whole search, without a time",
        () => {
          val asset = dated(folder("Inbox"), "2024-03-01T10:00:00")
          val date = CaptureDate(LocalDateTime.parse("2024-07-04T00:00"), CaptureDateSource.ManualDateOnly)
          Act(
            () => library.setDateMatching(matching(Seq(asset)), None, date),
            assets = Some(Seq(asset)),
            changes = List(HistoryChange(HistoryProperty.DateTaken, to = HistoryValues.of("2024-07-04")))
          )
        }
      ),
      Recorded(
        HistoryAction.FieldsEdited,
        "picked assets, in two fields",
        () => {
          val edited = new Edited
          Act(
            () => values.change(ids(edited.assets*), edited.fieldChanges),
            List(edited.client, edited.mood),
            Some(edited.assets),
            edited.changes)
        }
      ),
      Recorded(
        HistoryAction.FieldsEdited,
        "a whole search, in two fields",
        () => {
          val edited = new Edited
          Act(
            () => values.changeMatching(matching(edited.assets), None, edited.fieldChanges),
            List(edited.client, edited.mood),
            Some(edited.assets),
            edited.changes)
        }
      ),
      Recorded(
        HistoryAction.FieldsEdited,
        "former texts too long to be kept, replaced",
        () => {
          val long = new LongNotes
          Act(
            () => values.change(ids(long.assets*), Seq(FieldChange(long.id, Add, Seq("New")))),
            List(long.notes),
            Some(long.assets),
            List(edited(long.notes, HistoryValues(), HistoryValues.of("New")))
          )
        }
      ),
      Recorded(
        HistoryAction.FieldsEdited,
        "former texts too long to be kept, cleared",
        () => {
          val long = new LongNotes
          Act(
            () => values.change(ids(long.assets*), Seq(FieldChange(long.id, Clear))),
            List(long.notes),
            Some(long.assets),
            List(edited(long.notes, HistoryValues(), HistoryValues()))
          )
        }
      )
    )
  }

  private def ofVersions: List[Recorded] = {
    def commented(from: Option[String], to: Option[String]): List[HistoryChange] =
      List(HistoryChange(HistoryProperty.Comment, from = HistoryValues.of(from.toSeq*), to = HistoryValues.of(to.toSeq*)))
    def ofVersion(number: Int, restoredFrom: Option[Int] = None) =
      HistoryNumbers(version = Some(number), restoredFrom = restoredFrom)

    /** An image with a second version, which has a comment */
    class Versioned {
      val imported: Asset = testContext.addFile("photo.png", generateRandomImagBytesBgr())
      val latest: Asset = testContext.addVersion(imported, generateRandomImagBytesBgr(), Some("Brighter"))
      val id: String = latest.persistedId
      val seen: SeenVersion = SeenVersion.of(latest)
    }

    def used(control: String, from: Option[String], to: String): HistoryChange =
      HistoryChange(HistoryProperty.EditControl, Some(control), HistoryValues.of(from.toSeq*), HistoryValues.of(to))
    val cropped =
      EditRecipe.Identity.copy(exposure = 0.4, rotate = 90, crop = Some(EditCrop(0.25, 0, 0.5, 1)), cropFitted = false)

    List(
      Recorded(
        HistoryAction.EditSaved,
        "as a version, with the controls used",
        () => {
          val photo = new Versioned
          Act(
            () => testContext.addEdit(photo.latest, cropped),
            assets = Some(Seq(photo.latest)),
            changes = List(
              used("rotate", Some("0"), "90"),
              used("crop", None, """{"x":0.25,"y":0,"w":0.5,"h":1}"""),
              used("exposure", Some("0"), "0.4")),
            numbers = ofVersion(3)
          )
        }
      ),
      Recorded(
        HistoryAction.VersionUploaded,
        "with a comment",
        () => {
          val photo = testContext.addFile("photo.png", generateRandomImagBytesBgr())
          Act(
            () => testContext.addVersion(photo, generateRandomImagBytesBgr(), Some("Brighter")),
            assets = Some(Seq(photo)),
            changes = commented(None, Some("Brighter")),
            numbers = ofVersion(2)
          )
        }
      ),
      Recorded(
        HistoryAction.VersionMadeLatest,
        "again, under a new number",
        () => {
          val photo = new Versioned
          Act(
            () => versions.makeLatest(photo.id, photo.seen, 1),
            assets = Some(Seq(photo.latest)),
            numbers = ofVersion(3, restoredFrom = Some(1)))
        }
      ),
      Recorded(
        HistoryAction.VersionDeleted,
        "with its comment",
        () => {
          val photo = new Versioned
          Act(
            () => versions.deleteLatest(photo.id, photo.seen),
            assets = Some(Seq(photo.latest)),
            changes = commented(Some("Brighter"), None),
            numbers = ofVersion(2))
        }
      ),
      Recorded(
        HistoryAction.VersionCommentChanged,
        "of an older version",
        () => {
          val photo = new Versioned
          Act(
            () => versions.setComment(photo.id, SeenVersion.of(photo.imported), Some("The original")),
            assets = Some(Seq(photo.latest)),
            changes = commented(None, Some("The original")),
            numbers = ofVersion(1)
          )
        }
      )
    )
  }

  private def ofAlbumsAndLocations: List[Recorded] = {
    def setTo(name: String, from: (Option[String], Int)*): List[HistoryChange] =
      List(HistoryChange(HistoryProperty.Location, from = countedIn(from*), to = HistoryValues.of(name)))

    def clearedFrom(from: (String, Int)*): List[HistoryChange] =
      List(HistoryChange(HistoryProperty.Location, from = countedIn(from.map((name, assets) => Some(name) -> assets)*)))

    def inCategory(from: Option[Location], to: Option[Location]): HistoryChange =
      HistoryChange(
        HistoryProperty.Category,
        from = HistoryValues.of(from.map(_.name).toSeq*),
        to = HistoryValues.of(to.map(_.name).toSeq*))

    /** An album or a Location that holds two assets */
    class Holding[T](add: String => T)(fill: (T, Set[String]) => Any) {
      val name: String = named("Best")
      val assets: List[Asset] = List.fill(2)(insert())
      val holder: T = add(name)
      fill(holder, ids(assets*))
    }
    def album() = new Holding(albums.add)((album, assetIds) => albums.addAssets(album.persistedId, assetIds))
    def place() =
      new Holding(locations.addLocation(_, 38.7, -9.1))((place, assetIds) => locations.setLocation(place.persistedId, assetIds))

    List(
      Recorded(
        HistoryAction.AddedToAlbum,
        "picked assets, two of them in it already",
        () => {
          val (best, added) = (album(), insert())
          Act(() => albums.addAssets(best.holder.persistedId, ids(added :: best.assets*)), List(best.name), Some(Seq(added)))
        }
      ),
      Recorded(
        HistoryAction.AddedToAlbum,
        "a whole search, to a new album",
        () => {
          val (assets, name) = (List.fill(2)(insert()), named("New"))
          Act(() => albums.addMatchingToNewAlbum(name, matching(assets), None), List(name), Some(assets))
        }
      ),
      Recorded(
        HistoryAction.RemovedFromAlbum,
        "picked assets, one of them not in it",
        () => {
          val best = album()
          Act(
            () => albums.removeAssets(best.holder.persistedId, ids(insert() :: best.assets*)),
            List(best.name),
            Some(best.assets))
        }
      ),
      Recorded(
        HistoryAction.AlbumDeleted,
        "with its assets",
        () => {
          val best = album()
          Act(() => albums.delete(best.holder.persistedId), List(best.name), Some(best.assets))
        }
      ),
      Recorded(
        HistoryAction.LocationSet,
        "picked assets, two of another Location and one of none",
        () => {
          val (former, porto, asset) = (place(), location("Porto"), insert())
          val assets = asset :: former.assets
          Act(
            () => locations.setLocation(porto.persistedId, ids(assets*)),
            List(porto.name),
            Some(assets),
            setTo(porto.name, Some(former.name) -> 2, None -> 1))
        }
      ),
      Recorded(
        HistoryAction.LocationSet,
        "a whole search, to a new Location",
        () => {
          val (former, name) = (place(), named("New"))
          Act(
            () => locations.setMatchingToNewLocation(name, 38.7, -9.1, None, matching(former.assets), None),
            List(name),
            Some(former.assets),
            setTo(name, Some(former.name) -> 2)
          )
        }
      ),
      Recorded(
        HistoryAction.LocationSet,
        "the primary of a Stack alone",
        () => {
          val (porto, stack) = (location("Porto"), List.fill(2)(insert()))
          stacked(stack*)
          Act(
            () => locations.setLocationAlone(porto.persistedId, ids(stack.head)),
            List(porto.name),
            Some(stack.take(1)),
            setTo(porto.name, None -> 1))
        }
      ),
      Recorded(
        HistoryAction.LocationCleared,
        "picked assets of two Locations and one of none",
        () => {
          val (one, other) = (place(), place())
          locations.removeAssets(other.holder.persistedId, ids(other.assets.head))
          Act(
            () => locations.clearLocation(ids(one.assets ++ other.assets*)),
            Nil,
            Some(one.assets ++ other.assets.drop(1)),
            clearedFrom(one.name -> 2, other.name -> 1)
          )
        }
      ),
      Recorded(
        HistoryAction.LocationCleared,
        "a whole search",
        () => {
          val porto = place()
          Act(() => locations.clearMatching(matching(porto.assets), None), Nil, Some(porto.assets), clearedFrom(porto.name -> 2))
        }
      ),
      Recorded(
        HistoryAction.RemovedFromLocation,
        "the primary of a Stack alone",
        () => {
          val porto = place()
          stacked(porto.assets*)
          Act(
            () => locations.removeAssetsAlone(porto.holder.persistedId, ids(porto.assets.head)),
            List(porto.name),
            Some(porto.assets.take(1)))
        }
      ),
      Recorded(
        HistoryAction.RemovedFromLocation,
        "picked assets",
        () => {
          val porto = place()
          Act(() => locations.removeAssets(porto.holder.persistedId, ids(porto.assets*)), List(porto.name), Some(porto.assets))
        }
      ),
      Recorded(
        HistoryAction.LocationDeleted,
        "with its assets",
        () => {
          val porto = place()
          Act(() => locations.delete(porto.holder.persistedId), List(porto.name), Some(porto.assets))
        }
      ),
      Recorded(
        HistoryAction.CategoryDeleted,
        "with a Location",
        () => {
          val portugal = locations.addCategory(named("Portugal"))
          locations.addLocation(named("Porto"), 38.7, -9.1, portugal.id)
          Act(() => locations.delete(portugal.persistedId), List(portugal.name))
        }
      ),
      Recorded(
        HistoryAction.AlbumAdded,
        "alone",
        () => {
          val name = named("New")
          Act(() => albums.add(name), List(name))
        }
      ),
      Recorded(
        HistoryAction.AlbumAdded,
        "for a whole search that matches nothing any more",
        () => {
          val name = named("New")
          Act(() => albums.addMatchingToNewAlbum(name, matching(Nil), None), List(name))
        }
      ),
      Recorded(
        HistoryAction.AlbumRenamed,
        "to another case",
        () => {
          val best = album()
          Act(() => albums.rename(best.holder.persistedId, best.name.toUpperCase), List(best.name, best.name.toUpperCase))
        }
      ),
      Recorded(
        HistoryAction.LocationAdded,
        "to a Category",
        () => {
          val (portugal, name) = (locations.addCategory(named("Portugal")), named("Porto"))
          Act(() => locations.addOrAdoptLocation(name, 38.7, -9.1, portugal.id), List(name))
        }
      ),
      Recorded(
        HistoryAction.LocationAdded,
        "for a whole search that matches nothing any more",
        () => {
          val name = named("New")
          Act(() => locations.setMatchingToNewLocation(name, 38.7, -9.1, None, matching(Nil), None), List(name))
        }
      ),
      Recorded(
        HistoryAction.LocationRenamed,
        "with its assets",
        () => {
          val (porto, name) = (place(), named("Oporto"))
          Act(() => locations.rename(porto.holder.persistedId, name), List(porto.name, name))
        }
      ),
      Recorded(
        HistoryAction.LocationMoved,
        "to another Category",
        () => {
          val List(iberia, portugal) = List("Iberia", "Portugal").map(name => locations.addCategory(named(name))): @unchecked
          val porto = locations.addLocation(named("Porto"), 38.7, -9.1, iberia.id)
          Act(
            () => locations.moveToCategory(porto.persistedId, portugal.id),
            List(porto.name),
            changes = List(inCategory(from = Some(iberia), to = Some(portugal))))
        }
      ),
      Recorded(
        HistoryAction.LocationMoved,
        "out of its Category",
        () => {
          val iberia = locations.addCategory(named("Iberia"))
          val porto = locations.addLocation(named("Porto"), 38.7, -9.1, iberia.id)
          Act(
            () => locations.moveToCategory(porto.persistedId, None),
            List(porto.name),
            changes = List(inCategory(from = Some(iberia), to = None)))
        }
      ),
      Recorded(
        HistoryAction.CategoryAdded,
        "alone",
        () => {
          val name = named("Portugal")
          Act(() => locations.addOrAdoptCategory(name), List(name))
        }
      ),
      Recorded(
        HistoryAction.CategoryRenamed,
        "to another name",
        () => {
          val (portugal, name) = (locations.addCategory(named("Portugal")), named("Iberia"))
          Act(() => locations.rename(portugal.persistedId, name), List(portugal.name, name))
        }
      )
    )
  }

  private def ofFolders: List[Recorded] = List(
    Recorded(
      HistoryAction.FolderAdded,
      "two at once, one in the place of a Triaged folder",
      () => {
        val (trips, rome) = (folder("Trips"), named("Rome"))
        val paris = folders.add(named("Paris"), trips.id, fromTriage = true)
        Act(() => folders.addAll(List(paris.name, rome), trips.id), List(paris.name, rome).map(name => s"${trips.name} › $name"))
      }
    ),
    Recorded(
      HistoryAction.FolderAdded,
      "for a whole search that matches nothing any more",
      () => {
        val (trips, name) = (folder("Trips"), named("Rome"))
        Act(() => library.moveMatchingToNewFolder(matching(Nil), None, name, trips.persistedId), List(s"${trips.name} › $name"))
      }
    ),
    Recorded(
      HistoryAction.FolderRenamed,
      "below another",
      () => {
        val (trips, name) = (folder("Trips"), named("Rome"))
        val paris = folder("Paris", Some(trips))
        Act(() => folders.rename(paris.persistedId, name), List(s"${trips.name} › ${paris.name}", s"${trips.name} › $name"))
      }
    ),
    Recorded(
      HistoryAction.FolderMoved,
      "with the asset in it",
      () => {
        val (inbox, trips) = (folder("Inbox"), folder("Trips"))
        val paris = folder("Paris", Some(inbox))
        testContext.insertAssetIn(paris)
        val List(from, to) = List(inbox, trips).map(parent => s"${parent.name} › ${paris.name}"): @unchecked
        Act(
          () => folders.move(paris.persistedId, trips.persistedId),
          List(from, trips.name),
          changes = List(HistoryChange(HistoryProperty.Folder, from = HistoryValues.of(from), to = HistoryValues.of(to)))
        )
      }
    ),
    Recorded(
      HistoryAction.FolderDeleted,
      "with the assets in it and below it",
      () => {
        val trips = folder("Trips")
        val paris = folder("Paris", Some(trips))
        val louvre = folder("Louvre", Some(paris))
        val assets = testContext.insertAssetIn(louvre) :: List.fill(2)(testContext.insertAssetIn(paris))
        val path = s"${trips.name} › ${paris.name}"
        Act(
          () => library.deleteFolderById(paris.persistedId),
          List(path),
          Some(assets),
          List(HistoryChange(HistoryProperty.Folder, from = countedIn(Some(path) -> 2, Some(s"$path › ${louvre.name}") -> 1)))
        )
      }
    )
  )

  private def addPerson(name: Option[String] = None): Person = people.addPerson(Person(name = name.map(named)))

  /** A Face of the Person on the asset. A Person's first is their cover. */
  private def face(person: Person, asset: Asset): Face =
    testContext.addTestFace(people.getById(person.persistedId), asset, Array.fill(512)(Random.nextFloat()))

  private def changed(property: HistoryProperty, from: String, to: String): HistoryChange =
    HistoryChange(property, from = HistoryValues.of(from), to = HistoryValues.of(to))

  private def ofPeople: List[Recorded] = {

    /** A Person with a Face on each of two assets, one of them with two, and on one in the Trash */
    class Pictured(name: Option[String] = None) {
      val person: Person = addPerson(name)
      val shown: String = person.name.get
      val assets: List[Asset] = List.fill(2)(insert())
      val faces: List[Face] = (assets.head :: assets).map(face(person, _))
      private val trashed = insert()
      face(person, trashed)
      library.recycleAssets(ids(trashed))
    }
    class Pair {
      val List(anna, ben) = List("Anna", "Ben").map(name => addPerson(Some(name))): @unchecked
      val names: List[String] = List(anna, ben).flatMap(_.name)
    }

    List(
      Recorded(
        HistoryAction.FaceMoved,
        "to a Person",
        () => {
          val (unknown, anna) = (new Pictured, addPerson(Some("Anna")))
          Act(
            () => people.moveFace(unknown.faces.last.persistedId, FaceTarget.ExistingPerson(anna.persistedId)),
            List(unknown.shown, anna.name.get),
            Some(unknown.assets.takeRight(1)),
            List(changed(HistoryProperty.Person, unknown.shown, anna.name.get))
          )
        }
      ),
      Recorded(
        HistoryAction.FaceMoved,
        "to a new name, from a Person who had no other",
        () => {
          val (unknown, asset, name) = (addPerson(), insert(), named("Anna"))
          val only = face(unknown, asset)
          Act(
            () => people.moveFace(only.persistedId, FaceTarget.Named(name)),
            List(unknown.name.get, name),
            Some(Seq(asset)),
            List(changed(HistoryProperty.Person, unknown.name.get, name))
          )
        }
      ),
      Recorded(
        HistoryAction.PersonNamed,
        "on the People list, by who read a former name",
        () => {
          val (anna, name) = (addPerson(Some("Anna")), named("Hanna"))
          val between = people.updateName(anna, named("Anne")).name.get
          Act(() => people.updateName(anna, name), List(between, name))
        }
      ),
      Recorded(
        HistoryAction.PersonNamed,
        "by a Face",
        () => {
          val (unknown, name) = (new Pictured, named("Anna"))
          Act(
            () => people.nameFacePerson(unknown.faces.head.persistedId, unknown.person.persistedId, name),
            List(unknown.shown, name))
        }
      ),
      Recorded(
        HistoryAction.PeopleMerged,
        "with the name of the destination",
        () => {
          val (unknown, anna) = (new Pictured, new Pictured(Some("Anna")))
          Act(
            () => people.merge(dest = anna.person, source = unknown.person),
            List(unknown.shown, anna.shown),
            Some(unknown.assets),
            List(changed(HistoryProperty.Person, unknown.shown, anna.shown))
          )
        }
      ),
      Recorded(
        HistoryAction.PeopleMerged,
        "with the name of the source",
        () => {
          val (anna, ben) = (new Pictured(Some("Anna")), new Pictured(Some("Ben")))
          Act(
            () => people.merge(dest = ben.person, source = anna.person, takeSourceName = true),
            List(anna.shown, ben.shown),
            Some(anna.assets),
            List(changed(HistoryProperty.Person, anna.shown, ben.shown), changed(HistoryProperty.Name, ben.shown, anna.shown))
          )
        }
      ),
      Recorded(
        HistoryAction.PeopleMerged,
        "by a Face",
        () => {
          val (unknown, anna) = (new Pictured, new Pictured(Some("Anna")))
          Act(
            () => people.mergeFacePerson(unknown.faces.head.persistedId, unknown.person.persistedId, anna.person.persistedId),
            List(unknown.shown, anna.shown),
            Some(unknown.assets),
            List(changed(HistoryProperty.Person, unknown.shown, anna.shown))
          )
        }
      ),
      Recorded(
        HistoryAction.PersonHidden,
        "alone",
        () => {
          val unknown = addPerson()
          Act(() => people.setVisibility(unknown, isHidden = true), List(unknown.name.get))
        }
      ),
      Recorded(
        HistoryAction.PersonShown,
        "by who read them before they were hidden",
        () => {
          val anna = addPerson(Some("Anna"))
          people.setVisibility(anna, isHidden = true)
          Act(() => people.setVisibility(anna, isHidden = false), List(anna.name.get))
        }
      ),
      Recorded(
        HistoryAction.CoverChosen,
        "another Face",
        () => {
          val anna = new Pictured(Some("Anna"))
          Act(
            () => people.setFaceAsCover(anna.person.persistedId, anna.faces.last.persistedId),
            List(anna.shown),
            Some(anna.assets.takeRight(1)))
        }
      ),
      Recorded(
        HistoryAction.MarkedAsBadMatch,
        "alone",
        () => {
          val unknown = addPerson()
          Act(() => people.markAsBadMatch(unknown), List(unknown.name.get))
        }
      ),
      Recorded(
        HistoryAction.PeopleKeptApart,
        "two people",
        () => {
          val pair = new Pair
          Act(() => people.markAsDistinct(pair.anna.persistedId, pair.ben.persistedId), pair.names)
        }
      ),
      Recorded(
        HistoryAction.PeopleNoLongerKeptApart,
        "two people, named in the other order",
        () => {
          val pair = new Pair
          people.markAsDistinct(pair.anna.persistedId, pair.ben.persistedId)
          Act(() => people.unmarkAsDistinct(pair.ben.persistedId, pair.anna.persistedId), pair.names.reverse)
        }
      )
    )
  }

  private def libraryName: String = testApp.service.repository.getById(testContext.repository.persistedId).name

  /** An Admin of whom the test context knows nothing, so that its one account still owns the assets */
  private def addAdmin(): User =
    testApp.service.user.add(testContext.makeAdminUser(), password = TestContext.USER_PASSWORD)

  private def as[T](account: User)(work: => T): T = RequestContext.account.withValue(Some(account))(work)

  private def directory(): String = Files.createTempDirectory(directories, "watched").toString

  /** A Watch folder on a new directory, added by the Admin */
  private def watch(by: User, destination: Option[Folder] = None, deletesImported: Boolean = false): WatchFolder =
    as(by)(watchFolders.add(WatchFolderSpec(named("Phone"), directory(), destination.flatMap(_.id), deletesImported)))

  private def ofSetup: List[Recorded] = {
    import HistoryProperty.{ Color, DeletesImported, FieldType, HasPresets, IsMultiple, Name, Path, Presets }
    def set(property: HistoryProperty, from: String*)(to: String*): HistoryChange =
      HistoryChange(property, from = HistoryValues.of(from*), to = HistoryValues.of(to*))
    def mood(presets: String*): (String, String) = {
      val name = named("Mood")
      (name, testContext.addFieldWithPresets(name, CustomFieldType.Keyword, isMultiple = true, presets*))
    }

    val List(similarity, triageSwitch) = List(Settings.SEQUENCE_DINOV2_MIN_SIMILARITY, Feature.Triage.setting)
    def overridden(text: String) = HistoryValue(Some(text))
    def followed(text: String) = HistoryValue(Some(text), isDefault = true)
    def setting(name: String, from: HistoryValue, to: HistoryValue): HistoryChange =
      HistoryChange(HistoryProperty.Setting, Some(name), HistoryValues(List(from)), HistoryValues(List(to)))

    val admin = addAdmin()

    List(
      Recorded(
        HistoryAction.CustomFieldAdded,
        "with Presets",
        () => {
          val name = named("Mood")
          val rows = List("Wild", "Calm").map(CustomFieldForm.Row(_))
          val form = CustomFieldForm(name, color = Some("red"), isMultiple = true, hasPresets = true, presets = rows)
          Act(
            () => fields.addForm(CustomFieldType.Keyword, form),
            List(name),
            changes = List(
              set(FieldType)("keyword"),
              set(Color)("red"),
              set(IsMultiple)("true"),
              set(HasPresets)("true"),
              set(Presets)("Wild", "Calm"))
          )
        }
      ),
      Recorded(
        HistoryAction.CustomFieldEdited,
        "all that its form can change but the use of Presets",
        () => {
          val ((name, id), newName) = (mood("Calm", "Wild"), named("Feeling"))
          Act(
            () =>
              testContext.saveField(id)(
                form => renaming("Calm", "Quiet")(form).copy(name = newName, color = Some("blue"), isMultiple = false)),
            List(name, newName),
            changes = List(
              set(Name, name)(newName),
              set(Color)("blue"),
              set(IsMultiple, "true")("false"),
              set(Presets, "Calm", "Wild")("Quiet", "Wild"))
          )
        }
      ),
      Recorded(
        HistoryAction.CustomFieldEdited,
        "the last of more Presets than an entry holds",
        () => {
          val presets = (10 to 30).map(n => s"Preset $n").toList
          val (name, id) = mood(presets*)
          Act(
            () => testContext.saveField(id)(renaming("Preset 30", "Last")),
            List(name),
            changes = List(set(Presets, "Preset 30" :: presets.init*)("Last" :: presets.init*)))
        }
      ),
      Recorded(
        HistoryAction.CustomFieldEdited,
        "to use no Presets",
        () => {
          val (name, id) = mood("Calm", "Wild")
          Act(
            () => testContext.saveField(id)(_.copy(hasPresets = false, confirmedUnused = 2)),
            List(name),
            changes = List(set(HasPresets, "true")("false"), set(Presets, "Calm", "Wild")())
          )
        }
      ),
      Recorded(
        HistoryAction.CustomFieldDeleted,
        "with values, one of them of an asset in the Trash",
        () => {
          val (name, id) = mood("Calm")
          val assets = List.fill(2)(insert())
          insert()
          values.add(ids(assets*), id, Seq("Calm"))
          library.recycleAssets(ids(assets.head))
          Act(
            () => fields.delete(id, confirmed = 2),
            List(name),
            Some(assets),
            List(set(FieldType, "keyword")(), set(IsMultiple, "true")(), set(HasPresets, "true")(), set(Presets, "Calm")())
          )
        }
      ),
      Recorded(
        HistoryAction.WatchFolderAdded,
        "with a destination",
        () => {
          val (inbox, name, path) = (folder("Inbox"), named("Phone"), directory())
          val below = folder("Below", Some(inbox))
          Act(
            () => watchFolders.add(WatchFolderSpec(s" $name ", path, below.id)),
            List(name),
            changes =
              List(set(HistoryProperty.Folder)(s"${inbox.name} › ${below.name}"), set(Path)(path), set(DeletesImported)("false")),
            by = Some(admin)
          )
        }
      ),
      Recorded(
        HistoryAction.WatchFolderEdited,
        "all that its form can change",
        () => {
          val (inbox, trips, name, path) = (folder("Inbox"), folder("Trips"), named("Camera"), directory())
          val watched = watch(admin, Some(inbox))
          Act(
            () => watchFolders.update(watched.persistedId, WatchFolderSpec(name, path, trips.id, deletesImported = true)),
            List(watched.name, name),
            changes = List(
              set(Name, watched.name)(name),
              set(HistoryProperty.Folder, inbox.name)(trips.name),
              set(Path, watched.path)(path),
              set(DeletesImported, "false")("true")),
            by = Some(admin)
          )
        }
      ),
      Recorded(
        HistoryAction.WatchFolderEdited,
        "to have no destination",
        () => {
          val inbox = folder("Inbox")
          val watched = watch(admin, Some(inbox))
          Act(
            () => watchFolders.update(watched.persistedId, WatchFolderSpec(watched.name, watched.path)),
            List(watched.name),
            changes = List(set(HistoryProperty.Folder, inbox.name)()),
            by = Some(admin)
          )
        }
      ),
      Recorded(
        HistoryAction.WatchFolderPaused,
        "one that is watched",
        () => {
          val watched = watch(admin)
          Act(() => watchFolders.pause(watched.persistedId), List(watched.name), by = Some(admin))
        }
      ),
      Recorded(
        HistoryAction.WatchFolderResumed,
        "one that is paused",
        () => {
          val watched = watch(admin)
          watchFolders.pause(watched.persistedId)
          Act(() => watchFolders.resume(watched.persistedId), List(watched.name), by = Some(admin))
        }
      ),
      Recorded(
        HistoryAction.WatchFolderRemoved,
        "with a destination",
        () => {
          val inbox = folder("Inbox")
          val watched = watch(admin, Some(inbox), deletesImported = true)
          Act(
            () => watchFolders.remove(watched.persistedId),
            List(watched.name),
            changes = List(set(HistoryProperty.Folder, inbox.name)(), set(Path, watched.path)(), set(DeletesImported, "true")()),
            by = Some(admin)
          )
        }
      ),
      Recorded(
        HistoryAction.SettingsChanged,
        "a Feature that sorts Triage, an Override of an Override, and a Setting sent as it is",
        () => {
          insert(isTriaged = true)
          testApp.settings.saveOverrides(Map(similarity -> Some("0.72")))
          Act(
            () => {
              testApp.settings.saveOverrides(
                Map(similarity -> Some("0.75"), triageSwitch -> Some("false"), Settings.FACE_DETECTION_MIN_FACE_SIZE -> None))
              triage.triagedCount() shouldBe 0
            },
            changes = List(
              setting(triageSwitch, followed("true"), overridden("false")),
              setting(similarity, overridden("0.72"), overridden("0.75")))
          )
        }
      ),
      Recorded(
        HistoryAction.SettingsChanged,
        "back to the Defaults, one of them by its value",
        () => {
          testApp.settings.saveOverrides(Map(similarity -> Some("0.72"), triageSwitch -> Some("false")))
          Act(
            () => testApp.settings.saveOverrides(Map(similarity -> Some("0.800"), triageSwitch -> None)),
            changes = List(
              setting(triageSwitch, overridden("false"), followed("true")),
              setting(similarity, overridden("0.72"), followed("0.80")))
          )
        }
      ),
      Recorded(
        HistoryAction.SettingsChanged,
        "back to a Default that has the same value",
        () => {
          testApp.settings.saveOverrides(Map(similarity -> Some("0.72")))
          Act(
            () => withSetting(similarity, "0.72")(testApp.settings.saveOverrides(Map(similarity -> None))),
            changes = List(setting(similarity, overridden("0.72"), followed("0.72")))
          )
        }
      ),
      Recorded(
        HistoryAction.LibraryRenamed,
        "to a name with spaces around it",
        () => {
          val (former, name) = (libraryName, named("Client Smith"))
          Act(() => testApp.service.repository.rename(s" $name ", admin.persistedId), List(former, name), by = Some(admin))
        }
      )
    )
  }

  /** An Import with a file for each asset, imported, and one that is pending */
  private class Importing(opened: Import, assets: Seq[Asset]) {
    val id: String = opened.persistedId
    for (asset <- assets) imports.settle(added(asset.fileName), ImportOutcome.Imported, assetId = asset.id)
    val pending: String = added("last.jpg")

    def added(fileName: String): String = imports.addFile(id, s"Wedding/$fileName", sizeBytes = 10).persistedId
  }

  private def ofImports: List[Recorded] = {
    val admin = addAdmin()
    def into(destination: Folder) = List(HistoryChange(HistoryProperty.Folder, to = HistoryValues.of(destination.name)))
    def two(): List[Asset] = List.fill(2)(insert())

    List(
      Recorded(
        HistoryAction.Uploaded,
        "of a named folder into another, as its last file fails",
        () => {
          val (inbox, name, assets) = (folder("Inbox"), named("Wedding"), two())
          val upload = new Importing(imports.open(ImportSource.Upload, Some(name), inbox.id), assets)
          imports.settle(upload.added("copy.jpg"), ImportOutcome.Duplicate)
          imports.settle(upload.added("notes.txt"), ImportOutcome.Unsupported)
          imports.close(upload.id)
          Act(
            () => imports.settle(upload.pending, ImportOutcome.Failed),
            List(name),
            Some(assets),
            into(inbox),
            HistoryNumbers(duplicate = Some(1), unsupported = Some(1), failed = Some(1))
          )
        }
      ),
      Recorded(
        HistoryAction.Uploaded,
        "without a destination, as it is marked complete",
        () => {
          val assets = two()
          val upload = new Importing(imports.open(ImportSource.Upload), assets)
          imports.settle(upload.pending, ImportOutcome.Duplicate)
          Act(() => imports.close(upload.id), assets = Some(assets), numbers = HistoryNumbers(duplicate = Some(1)))
        }
      ),
      Recorded(
        HistoryAction.Uploaded,
        "as a restart ends it",
        () => {
          val assets = two()
          new Importing(imports.open(ImportSource.Upload), assets)
          Act(() => imports.failInterrupted(), assets = Some(assets), numbers = HistoryNumbers(failed = Some(1)))
        }
      ),
      Recorded(
        HistoryAction.WatchFolderImported,
        "into a folder",
        () => {
          val (inbox, assets) = (folder("Inbox"), two())
          val watched = watch(admin, Some(inbox))
          val scan =
            new Importing(as(admin)(imports.open(ImportSource.WatchFolder, Some(watched.name), inbox.id, watched.id)), assets)
          imports.close(scan.id)
          Act(
            () => imports.settle(scan.pending, ImportOutcome.Failed),
            List(watched.name),
            Some(assets),
            into(inbox),
            HistoryNumbers(failed = Some(1)),
            isOfScan = true)
        }
      ),
      Recorded(
        HistoryAction.ExternalFolderImported,
        "as it is marked complete",
        () => {
          val (name, assets) = (named("Archive"), two())
          val archive = as(admin)(testApp.service.externalFolder.add(ExternalFolderSpec(name, directory())))
          val scan = new Importing(as(admin)(imports.openExternal(archive.persistedId)), assets)
          imports.settle(scan.pending, ImportOutcome.Unsupported)
          Act(
            () => imports.close(scan.id),
            List(name),
            Some(assets),
            numbers = HistoryNumbers(unsupported = Some(1)),
            isOfScan = true)
        }
      )
    )
  }

  private def ofUndos: List[Recorded] = {
    def undoing(change: => LibraryChange): (() => Any, Option[String]) = {
      val (made, written) = recordedBy(change)
      val undo = testApp.service.undo.remember(made.toTry.get, written.head.id)
      (() => testApp.service.undo.undo(undo.get), undo)
    }

    List(
      Recorded(
        HistoryAction.ChangeUndone,
        "of a move, with an asset that was trashed since",
        () => {
          val trips = folder("Trips")
          val assets = List.fill(3)(testContext.insertAssetIn(folder("Inbox")))
          val (undo, entryId) = undoing(library.moveAssetsToFolder(ids(assets*), trips.persistedId).change)
          library.recycleAssets(ids(assets.head))
          Act(undo, List(trips.name), Some(assets.tail), numbers = HistoryNumbers(left = Some(1)), undoes = entryId)
        }
      ),
      Recorded(
        HistoryAction.ChangeUndone,
        "of a folder's move",
        () => {
          val (inbox, trips) = (folder("Inbox"), folder("Trips"))
          val paris = folder("Paris", Some(inbox))
          val (undo, entryId) = undoing(folders.move(paris.persistedId, trips.persistedId))
          Act(undo, List(s"${inbox.name} › ${paris.name}", trips.name), undoes = entryId)
        }
      ),
      Recorded(
        HistoryAction.ChangeUndone,
        "of a new folder for a whole search that matched nothing any more",
        () => {
          val (rootId, name) = (testContext.repository.rootFolderId, named("Rome"))
          val (undo, entryId) = undoing(library.moveMatchingToNewFolder(matching(Nil), None, name, rootId)._2.change)
          Act(undo, List(name), undoes = entryId)
        }
      )
    )
  }

  test("Each kind of action writes one entry, which says who did what to how many assets") {

    /**
     * Setup:
     *
     * A row for each kind of action, by the service call that a person's request makes. Where picked assets and a whole search
     * are recorded apart, or an action has a step that is an action as well, there is a row for each.
     *
     * Assertions:
     *
     * Each writes one entry of its kind, with the account, the names in its sentence, the number of the assets that it changed
     * with their file names, and the former and new values. Folders are named by their whole paths. Former values say how many
     * assets had them, with no name for those that had none. A restore says so of the folders that the assets are back in, and
     * counts the duplicates that stay in the Trash. An Edit's entry has each control that changed. That of a version has its
     * number, and for one made latest again also the number that it had.
     *
     * Edge cases:
     *
     * An action that adds a folder, an album or a Location for assets is recorded as the add alone if it finds no asset. An asset
     * that was already as asked is not counted, but one that a Stack hides is, and so is a frame that Curate keeps. A folder's
     * delete is one entry, though it also trashes the assets. An Undo's entry names the one it took back and has its names, and
     * counts what came back and what it left. Former texts that are too long to be kept for an Undo leave an entry without them.
     * A Person without a name goes by the one that the app shows. A Face's move names both people, also if it adds the one or
     * deletes the other, and a merge counts the assets outside the Trash of the Person who is gone. The former name and state of
     * a Person are the stored ones, not those that the caller read. An edit of a Custom field or a Watch folder has only what it
     * changed, and of more Presets than an entry holds, the changed ones come first. One that is added or deleted has all that it
     * is set to. A deleted Custom field counts its assets in the Trash as well. A save of Features or Overrides has the Library's
     * former and new value of each Setting that it changed, and tells an Override from the Default, also where both have one
     * value. Turning Triage off sorts what is in it without an entry of its own. An Import is recorded as it closes, in each of
     * the three ways, with the files that it did not import counted by outcome; a scan's names no person, but the folder.
     *
     * Two actions are in tests of their own: the removal of a Face's match, as the name of the new Person is known only after it,
     * and the takeover of a Library's files, which needs an Object store. The revert of an Edit is only in entries from before
     * schema version 8.
     */
    val actions =
      ofAssets ++ ofDetails ++ ofVersions ++ ofAlbumsAndLocations ++ ofFolders ++ ofPeople ++ ofSetup ++ ofImports ++ ofUndos
    HistoryAction.values.toSet -- actions.map(_.action) shouldBe
      Set(HistoryAction.FaceMatchRemoved, HistoryAction.FilesTakenOver, HistoryAction.EditReverted)

    for (Recorded(action, how, act) <- actions)
      withClue(s"$action, $how: ") {
        val Act(call, names, assets, changes, numbers, undoes, by, isOfScan) = act()
        val (result, written) = recordedBy(by.fold(call())(as(_)(call())))

        result.left.foreach(throw _)
        val files = if (undoes.isDefined) Nil else assets.toList.flatten.map(_.fileName).sortBy(SortKey.of)
        written.map(_.copy(id = None, createdAt = None)) shouldBe List(
          LibraryHistoryEntry(
            action = action,
            actor = Option.unless(isOfScan)(AccountSnapshot.of(by.getOrElse(testContext.user))),
            assets = assets.map(_.size),
            detail = HistoryDetail(names, changes, numbers, files),
            undoesId = undoes
          ))
      }
  }

  test("The removal of a Face's match names the former Person and the new one that has the Face") {

    /**
     * Setup:
     *
     * A named Person with one Face, whose match is removed.
     *
     * Assertions:
     *
     * One entry is written, of the removal, with the Face's file. It names the former Person, who is deleted, and the new unnamed
     * Person as the app shows them.
     */
    val (anna, asset) = (addPerson(Some("Anna")), insert())
    val only = face(anna, asset)

    val (moved, written) = recordedBy(people.moveFace(only.persistedId, FaceTarget.Unknown))

    val target = moved.toTry.get.target.name.get
    val change = changed(HistoryProperty.Person, anna.name.get, target)
    written.map(entry => (entry.action, entry.assets, entry.detail)) shouldBe List(
      (HistoryAction.FaceMatchRemoved, Some(1), HistoryDetail(List(anna.name.get), List(change), files = List(asset.fileName))))
  }

  test("An Import's entry names who started it, also once their account is deleted, and none is written if it imported nothing") {

    /**
     * Setup:
     *
     * Three uploads of a User, each with an asset of theirs, which the context account closes: one before an Admin deletes the
     * User, one after it by its last file, and one after it by a restart. Then uploads that imported nothing, with a duplicate
     * and a failed file, closed in each of the three ways.
     *
     * Assertions:
     *
     * Each of the three has one entry, with the User's name, username and email address. The others have none.
     *
     * Edge cases:
     *
     * No entry of an Import leaves its ID to the request that closed it, whose own change may be undone by that ID.
     */
    val (admin, uploader) = (testContext.persistAdmin(), testContext.persistUser())
    switchContextUser(testContext.users.head)
    val snapshot = AccountSnapshot.of(uploader)
    def upload(): Importing =
      new Importing(
        as(uploader)(imports.open(ImportSource.Upload)),
        Seq(testContext.insertAsset(testContext.makeAsset(user = Some(uploader)))))

    RequestContext.libraryHistoryEntryId.withValue(None) {
      val List(before, after, interrupted) = List.fill(3)(upload()): @unchecked
      val (_, written) = recordedBy {
        imports.close(before.id)
        imports.settle(before.pending, ImportOutcome.Imported)
        testApp.service.user.delete(admin.persistedId, uploader.persistedId)
        imports.settle(after.pending, ImportOutcome.Failed)
        imports.close(after.id)
        imports.getById(interrupted.id).accountId shouldBe None
        imports.failInterrupted()
      }

      written.map(entry => (entry.action, entry.actor, entry.assets)) should contain theSameElementsAs List(
        (HistoryAction.Uploaded, Some(snapshot), Some(2)),
        (HistoryAction.Uploaded, Some(snapshot), Some(1)),
        (HistoryAction.Uploaded, Some(snapshot), Some(1)))

      val (closed, nothing) = recordedBy {
        val List(byFile, byMark, byRestart) = List.fill(3)(new Importing(imports.open(ImportSource.Upload), Nil)): @unchecked
        imports.close(byFile.id)
        imports.settle(byFile.pending, ImportOutcome.Duplicate)
        imports.settle(byMark.pending, ImportOutcome.Failed)
        imports.close(byMark.id)
        imports.failInterrupted()
        List(byFile, byMark, byRestart).map(one => imports.getById(one.id).isInProgress)
      }

      closed shouldBe Right(List(false, false, false))
      nothing shouldBe empty
      RequestContext.libraryHistoryEntryId.value shouldBe None
    }
  }

  test("An Import that two transactions could close has one entry, with all that it imported") {

    /**
     * Setup:
     *
     * Imports with one file imported, each closed by two transactions, the first held open until the second waits on it: the last
     * two files settle, the last file settles as the Import is marked complete, in either order, and it is marked complete twice.
     *
     * Assertions:
     *
     * Each is closed, with one entry that counts every imported file.
     *
     * Edge cases:
     *
     * A file that is settled again, an Import marked complete again and a restart add no entry afterwards.
     */
    def settled(file: String): Unit = imports.settle(file, ImportOutcome.Imported)
    val races = List[(String, Importing => (() => Unit, () => Unit), Int)](
      (
        "the last two files",
        importing => {
          val other = importing.added("other.jpg")
          imports.close(importing.id)
          (() => settled(importing.pending), () => settled(other))
        },
        3),
      ("a file, then the mark", one => (() => settled(one.pending), () => imports.close(one.id)), 2),
      ("the mark, then a file", one => (() => imports.close(one.id), () => settled(one.pending)), 2),
      (
        "the mark twice",
        importing => {
          settled(importing.pending)
          (() => imports.close(importing.id), () => imports.close(importing.id))
        },
        2)
    )

    for ((name, race, imported) <- races) withClue(s"$name: ") {
      val importing = new Importing(imports.open(ImportSource.Upload), Seq(insert()))
      val (first, second) = race(importing)

      val (result, written) = recordedBy {
        contend(first(), second())
        settled(importing.pending)
        imports.close(importing.id)
        imports.failInterrupted()
      }

      result.left.foreach(throw _)
      imports.getById(importing.id).isInProgress shouldBe false
      written.map(entry => (entry.action, entry.assets)) shouldBe List((HistoryAction.Uploaded, Some(imported)))
    }
  }

  test("An action that finds nothing to change, or that no person asked for, writes no entry") {

    /**
     * Setup:
     *
     * An asset and a folder below another, which each action is asked to make as they are already, or for which it finds nothing
     * that it may take. An Edit is saved again as it is, and then with a setting of the Crop tool that changes no pixel. A
     * version is given the comment that it has. The Trash is emptied a second time. A folder is added as an Import adds one to
     * sort into, and a Person with a Face as the recognition adds them. A Person who was merged away is named, hidden and
     * discarded. A Watch folder is paused as its owner is deactivated. A Setting with an Override is saved as it is, spelled
     * differently, and one without is saved as the Default. The Library gets the name that it has, and its files, which are on
     * This server, are taken over.
     *
     * Assertions:
     *
     * Every call succeeds and writes no entry.
     */
    val inbox = folder("Inbox")
    val below = folder("Below", Some(inbox))
    val deleted = folder("Deleted")
    library.deleteFolderById(deleted.persistedId)
    val asset = testContext.insertAssetIn(inbox)
    val picked = ids(asset)
    val (album, other) = (albums.add(named("Best")), albums.add(named("Other")))
    albums.addAssets(album.persistedId, picked)
    val (porto, rome) = (location("Porto"), location("Rome"))
    locations.setLocation(porto.persistedId, picked)
    val client = fields.add(named("Client"), CustomFieldType.Keyword, isMultiple = Some(false)).persistedId
    values.add(picked, client, Seq("ACME"))
    val trashed = testContext.insertAssetIn(inbox)
    library.recycleAssets(ids(trashed))
    insertDuplicateOf(trashed)
    val stack = List.fill(2)(testContext.insertAssetIn(inbox))
    stacked(stack*)
    val commented = testContext.addVersion(testContext.persistAsset(), generateRandomImagBytesBgr(), Some("Brighter"))
    val List(anna, ben, hidden, discarded, merged) =
      List("Anna", "Ben", "Hidden", "Discarded", "Merged").map(name => addPerson(Some(name))): @unchecked
    val cover = face(anna, asset)
    people.setVisibility(hidden, isHidden = true)
    people.markAsBadMatch(discarded)
    people.merge(dest = anna, source = merged)
    people.markAsDistinct(anna.persistedId, ben.persistedId)

    val (admin, owner) = (addAdmin(), addAdmin())
    val (watched, paused) = (watch(admin, Some(inbox)), watch(admin))
    watchFolders.pause(paused.persistedId)
    val ofOwner = watch(owner)
    val asWatched = WatchFolderSpec(watched.name, watched.path, watched.destFolderId)
    val (overridden, followed) = (Settings.SEQUENCE_DINOV2_MIN_SIMILARITY, Feature.Albums.setting)
    testApp.settings.saveOverrides(Map(overridden -> Some("0.72")))

    val calls = List[(String, () => Any)](
      ("move", () => library.moveAssetsToFolder(picked, inbox.persistedId)),
      ("move of an empty search", () => library.moveMatching(matching(Nil), None, below.persistedId)),
      ("recycle", () => library.recycleAssets(ids(trashed))),
      ("restore of an asset that is live", () => library.restoreRecycledAssets(picked)),
      ("restore of a duplicate", () => library.restoreRecycledAssets(ids(trashed))),
      ("restore of an empty search", () => library.restoreMatching(matching(Nil, TRASH), None)),
      ("purge of an asset that is live", () => purge.purgeSelectedAssets(picked)),
      (
        "purge of an empty search",
        () => purge.purgeMatching(matching(Nil, TRASH), None, purge.countPurge(matching(Nil, TRASH)).bound)),
      ("stack", () => stacks.stack(stack.map(_.persistedId))),
      ("choice of a primary", () => stacks.makePrimary(stack.head.persistedId)),
      ("unstack", () => stacks.unstack(picked)),
      ("Curation that keeps a frame of no Sequence", () => curation.resolve(picked, ids(trashed), None)),
      ("Curation that keeps none", () => curation.recycle(ids(trashed))),
      ("dismissal of photos that do not match", () => nearDuplicates.dismiss(List(picked ++ ids(stack*)))),
      ("sort", () => triage.sortAssets(picked)),
      ("sort of an empty search", () => triage.sortMatching(matching(Nil, SearchQuery.TRIAGE_VIEW), None)),
      ("date shift", () => library.shiftDates(picked, minutes = 60)),
      (
        "set of a date in the Trash",
        () => library.setDate(ids(trashed), CaptureDate(LocalDateTime.parse("2024-07-04T08:09"), CaptureDateSource.Manual))),
      ("change of a field", () => values.change(picked, Seq(FieldChange(client, FieldChange.Action.Add, Seq("ACME"))))),
      ("set of a value", () => values.addToOne(asset.persistedId, client, "acme")),
      ("removal of a value", () => values.removeFromOne(asset.persistedId, client, "Berg")),
      ("clear of a field", () => values.clearOne(stack.head.persistedId, client)),
      (
        "Edit of a setting of the Crop tool alone",
        () => testContext.addEdit(commented, EditRecipe.Identity.copy(keepInside = false))),
      (
        "comment of a version as it is",
        () => versions.setComment(commented.persistedId, SeenVersion.of(commented), Some("Brighter"))),
      ("add to an album", () => albums.addAssets(album.persistedId, picked)),
      ("removal from an album", () => albums.removeAssets(other.persistedId, picked)),
      ("set of a Location", () => locations.setLocation(porto.persistedId, picked)),
      ("clear of the Location of an asset in none", () => locations.clearLocation(ids(stack.head))),
      ("removal from a Location", () => locations.removeAssets(rome.persistedId, picked)),
      ("rename of an album", () => albums.rename(album.persistedId, album.name)),
      ("rename of a Location", () => locations.rename(rome.persistedId, rome.name)),
      ("move of a Location to no Category", () => locations.moveToCategory(rome.persistedId, None)),
      ("rename of a folder", () => folders.rename(below.persistedId, below.name)),
      ("folder of an Import", () => folders.ensurePath(inbox.persistedId, Seq(named("Imported")))),
      ("move of a folder", () => folders.move(below.persistedId, inbox.persistedId)),
      ("delete of a folder", () => library.deleteFolderById(deleted.persistedId)),
      ("Face that the recognition adds", () => face(addPerson(), asset)),
      ("same name of a Person", () => people.updateName(anna, anna.name.get)),
      ("name of a Person who was merged away", () => people.updateName(merged, named("Late"))),
      ("hide of a Hidden person", () => people.setVisibility(hidden, isHidden = true)),
      ("show of a Person who is not hidden", () => people.setVisibility(anna, isHidden = false)),
      ("hide of a Person who was merged away", () => people.setVisibility(merged, isHidden = true)),
      ("choice of the same cover", () => people.setFaceAsCover(anna.persistedId, cover.persistedId)),
      ("discard of a bad match", () => people.markAsBadMatch(discarded)),
      ("discard of a Person who was merged away", () => people.markAsBadMatch(merged)),
      ("people kept apart again", () => people.markAsDistinct(ben.persistedId, anna.persistedId)),
      ("people who were not kept apart", () => people.unmarkAsDistinct(anna.persistedId, hidden.persistedId)),
      ("save of a Custom field as it is", () => testContext.saveField(client)(identity)),
      ("save of a Watch folder as it is", () => as(admin)(watchFolders.update(watched.persistedId, asWatched))),
      ("pause of a paused Watch folder", () => watchFolders.pause(paused.persistedId)),
      ("resume of a Watch folder that is not paused", () => as(admin)(watchFolders.resume(watched.persistedId))),
      (
        "pause for an owner who was deactivated",
        () => {
          testApp.service.user.deactivate(admin.persistedId, owner.persistedId)
          watchFolders.getById(ofOwner.persistedId).isPaused shouldBe true
        }),
      ("save of an Override as it is", () => testApp.settings.saveOverrides(Map(overridden -> Some("0.720")))),
      ("save of a Default's value", () => testApp.settings.saveOverrides(Map(followed -> Some("true")))),
      ("return to a Default that is followed", () => testApp.settings.saveOverrides(Map(followed -> None))),
      ("rename of the Library", () => testApp.service.repository.rename(libraryName, admin.persistedId)),
      ("take over of files that are on This server", () => testApp.service.fileStores.takeOver(testContext.repository))
    )

    for ((name, call) <- calls) withClue(s"$name: ") {
      val (result, written) = recordedBy(call())

      result.left.foreach(throw _)
      written shouldBe empty
    }

    purge.purgeRecycleBin()
    recordedBy(purge.purgeRecycleBin()) shouldBe (Right(()), Nil)
  }

  test("An action that fails, changes nothing or is a step of another writes no entry of its own") {

    /**
     * Setup:
     *
     * Actions that each add an album as a recorded step. One then fails, one fails as its entry is described, one says that it
     * changed nothing, one is described as a whole, and one goes on after a step that failed.
     *
     * Assertions:
     *
     * An action that failed throws, and leaves neither its album nor an entry. The one that changed nothing has no entry, nor one
     * of its step. The last two have one entry each, of the whole action.
     *
     * Edge cases:
     *
     * After each of them, the next action is recorded: it is not taken for a step of the one before.
     */
    def failure = new IllegalStateException("The action fails")
    def whole = Some(LibraryHistoryEntry(action = HistoryAction.AssetsMoved))

    val actions = List[(String, () => Any, Boolean, List[HistoryAction])](
      ("fails", () => history.recording[Album](_ => whole) { albums.add("fails"); throw failure }, false, Nil),
      ("fails as described", () => history.recording[Album](_ => throw failure)(albums.add("fails as described")), false, Nil),
      ("changes nothing", () => history.recording[Album](_ => None)(albums.add("changes nothing")), true, Nil),
      ("has a step", () => history.recording[Album](_ => whole)(albums.add("has a step")), true, List(HistoryAction.AssetsMoved)),
      (
        "goes on after a failed step",
        () =>
          history.recording[Album](_ => whole) {
            intercept[IllegalStateException](history.recording[Unit](_ => whole)(throw failure))
            albums.add("goes on after a failed step")
          },
        true,
        List(HistoryAction.AssetsMoved))
    )

    for ((name, action, succeeds, expected) <- actions) withClue(s"$name: ") {
      val (result, written) = recordedBy(action())

      result.isRight shouldBe succeeds
      result.left.foreach(_.getMessage shouldBe failure.getMessage)
      albums.getAll.exists(_.name == name) shouldBe succeeds
      written.map(_.action) shouldBe expected

      val (_, next) = recordedBy(albums.add(s"after $name"))
      next.map(_.detail.names) shouldBe List(List(s"after $name"))
    }
  }

  test("An entry belongs to the transaction around its action, and its ID is left only after the commit") {

    /**
     * Setup:
     *
     * An action in a transaction that is already open, once in one that commits and once in one that fails after it.
     *
     * Assertions:
     *
     * The request has no ID of an entry while the transaction is open. After the commit it has that of the stored entry. The
     * transaction that failed leaves no entry, and no ID of one.
     */
    RequestContext.libraryHistoryEntryId.withValue(None) {
      val (failed, none) = recordedBy(testApp.txManager.withTransaction {
        albums.add("rolled back")
        throw new IllegalStateException("The transaction fails")
      })

      failed.isLeft shouldBe true
      none shouldBe empty
      RequestContext.libraryHistoryEntryId.value shouldBe None

      val (idWhileOpen, written) = recordedBy(testApp.txManager.withTransaction {
        albums.add("committed")
        RequestContext.libraryHistoryEntryId.value
      })

      idWhileOpen shouldBe Right(None)
      written should have size 1
      RequestContext.libraryHistoryEntryId.value shouldBe written.head.id
    }
  }

  test("An entry keeps who acted, the names to search by, and 20 file names with the full number of assets") {

    /**
     * Setup:
     *
     * A move of 25 assets out of two folders into a third, described with the names of all its files.
     *
     * Assertions:
     *
     * The entry names the account, keeps the first 20 file names and the number 25, and reads back with the folders as they were
     * described. Its searched names are those of the three folders, folded, and of no file.
     */
    val files = (1 to 25).map(n => f"photo-$n%02d.jpg").toList
    val change = HistoryChange(HistoryProperty.Folder, from = HistoryValues.counted(Map(Some("Inbox") -> 15, Some("Été") -> 10)))
    val detail = HistoryDetail(names = List("Paris"), changes = List(change), files = files)

    val (_, written) = recordedBy {
      history.recording[Int](
        assets => Some(LibraryHistoryEntry(action = HistoryAction.AssetsMoved, assets = Some(assets), detail = detail)))(25)
    }

    written should have size 1
    val entry = written.head
    entry.action shouldBe HistoryAction.AssetsMoved
    entry.actor shouldBe Some(AccountSnapshot.of(testContext.user))
    entry.assets shouldBe Some(25)
    entry.detail shouldBe detail.copy(files = files.take(20))
    entry.createdAt should not be empty

    val stored =
      testApp.txManager.asReadOnly(query("SELECT actor_id, names FROM library_history WHERE id = ?", entry.persistedId)).head
    stored("actor_id") shouldBe testContext.user.persistedId
    stored("names") shouldBe "paris\ninbox\nété"
  }

  test("An entry cannot be updated") {

    /**
     * Setup:
     *
     * An entry of the Library history.
     *
     * Assertions:
     *
     * A hand-written update of it is refused on both engines, even one that changes nothing, and the entry is as it was.
     */
    val (_, written) = recordedBy(albums.add("kept"))
    written should have size 1
    val id = written.head.persistedId

    val updates = List(
      ("UPDATE library_history SET names = ? WHERE id = ?", List("changed", id)),
      ("UPDATE library_history SET names = names WHERE id = ?", List(id)))

    for ((sql, values) <- updates) withClue(s"$sql: ") {
      val refused = intercept[SQLException](testApp.txManager.withTransaction(update(sql, values*)))
      refused.getMessage should include("library_history is append-only")
    }

    entries.find(_.id == written.head.id) shouldBe Some(written.head)
  }
}
