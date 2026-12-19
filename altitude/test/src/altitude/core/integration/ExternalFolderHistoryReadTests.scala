package altitude.core.integration

import altitude.test.IntegrationTestUtil.withJvmTimeZone
import altitude.test.StatementCall
import java.nio.file.Files
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*
import org.scalatest.tagobjects.Slow

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.IllegalOperationException
import altitude.core.NotFoundException
import altitude.core.RequestContext
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.ExternalDeletion
import altitude.core.models.ExternalFolder
import altitude.core.models.ExternalHistoryCounts
import altitude.core.models.ExternalHistoryEntry
import altitude.core.models.ExternalHistoryFate
import altitude.core.models.ExternalHistoryFile
import altitude.core.models.ExternalHistoryFiles
import altitude.core.models.ExternalHistoryFilter
import altitude.core.models.ExternalHistoryKind
import altitude.core.models.ExternalHistoryPage
import altitude.core.models.ExternalHistoryReason
import altitude.core.models.PurgeNowTarget
import altitude.core.models.RecoveryWindow
import altitude.core.models.WindowOpen
import altitude.core.util.DateRange
import altitude.core.util.Util

/**
 * The External folder history as an Admin reads it, on both engines: the entries of an External folder and of a Library a page at
 * a time, the files of an entry a page at a time with what became of each since, and Purge now of what an entry keeps
 * recoverable. The entries that a test needs in an order of its own, or of External folders that no row names, are written as
 * their writers write them, with a time of their own.
 */
@DoNotDiscover class ExternalFolderHistoryReadTests(override val testApp: Altitude)
  extends IntegrationTestCore
  with ExternalDirectories
  with SearchPlans {

  private def history = testApp.DAO.externalHistory

  private val Kind = ExternalHistoryKind
  private val Fate = ExternalHistoryFate

  /** An entry of the kind with an ID of its own, so that its files can name it before it is written, of the External folder */
  private def entryOf(externalFolderId: String, kind: ExternalHistoryKind, at: LocalDateTime): ExternalHistoryEntry =
    ExternalHistoryEntry(
      id = Some(BaseDao.genId),
      externalFolderId = externalFolderId,
      name = "Archive",
      path = "/volumes/archive",
      kind = kind,
      createdAt = Some(at))

  /** A file of the entry, as its writer lists it */
  private def fileOf(
      entry: ExternalHistoryEntry,
      relPath: String,
      assetId: Option[String] = None,
      reason: Option[ExternalHistoryReason] = None): ExternalHistoryFile =
    ExternalHistoryFile(
      id = Some(BaseDao.genId),
      entryId = entry.persistedId,
      relPath = relPath,
      assetId = assetId,
      reason = reason)

  /** The entry as stored, written with its files in one transaction */
  private def writtenEntry(entry: ExternalHistoryEntry, files: Seq[ExternalHistoryFile] = Nil): ExternalHistoryEntry =
    testApp.txManager.withTransaction {
      val stored = history.add(entry)
      history.addFiles(files)
      stored
    }

  /** The text, 36 characters long as an ID is, that a statement seeds for the number: the prefix, then the number with zeros */
  private def seededId(prefix: String, n: Int): String = prefix + s"%0${36 - prefix.length}d".format(n)

  /** The SQL expression of the text that [[seededId]] gives for the number that `n` is in a seeding statement */
  private def seeded(prefix: String, n: String): String =
    if (isPostgres) s"'$prefix' || lpad(($n)::text, ${36 - prefix.length}, '0')"
    else s"'$prefix' || printf('%0${36 - prefix.length}d', $n)"

  /** So many minutes ago */
  private def minutesAgo(minutes: Int): LocalDateTime = Util.utcNow.minusMinutes(minutes).toLocalDateTime

  /** The entries of the External folder as its history reads them, oldest first */
  private def entriesOf(archive: ExternalFolder): List[ExternalHistoryEntry] =
    externalFolders.history(ExternalHistoryFilter.all(Some(archive.persistedId)), before = None).entries.map(_.entry).reverse

  /** The time of day on the day in the server's time zone, as an entry stores it: in UTC */
  private def atServer(day: LocalDate, time: LocalTime): LocalDateTime =
    day.atTime(time).atZone(ZoneId.systemDefault).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime

  /** Whether the entry comes before the other in the history, newest first: by its time, then by its ID, as the indexes have it */
  private def isNewer(entry: ExternalHistoryEntry, other: ExternalHistoryEntry): Boolean = {
    val (at, otherAt) = (entry.createdAt.get, other.createdAt.get)
    at.isAfter(otherAt) || at.isEqual(otherAt) && entry.persistedId > other.persistedId
  }

  /** Every page of the entries that the filter keeps, from the cursor on, each read from the `next` of the one before, to the last */
  private def pagesFrom(
      filter: ExternalHistoryFilter,
      before: Option[ExternalHistoryPage.Before],
      limit: Int): List[ExternalHistoryPage] =
    Iterator
      .unfold(Option(before)) {
        _.map {
          from =>
            val page = externalFolders.history(filter, from, limit)
            (page, page.next.map(Some(_)))
        }
      }
      .toList

  /** The cursor of the page that begins after the entry */
  private def cursorAfter(entry: ExternalHistoryEntry): ExternalHistoryPage.Before =
    ExternalHistoryPage.Before(entry.createdAt.get, entry.persistedId)

  /** The IDs of the entries of the pages, in their order */
  private def idsIn(pages: List[ExternalHistoryPage]): List[String] = pages.flatMap(_.entries.map(_.entry.persistedId))

  // Four days in a row, of which the middle two are the range that the filters of the days read
  private val (dayBefore, firstDay, lastDay, dayAfter) =
    (LocalDate.of(2024, 6, 9), LocalDate.of(2024, 6, 10), LocalDate.of(2024, 6, 11), LocalDate.of(2024, 6, 12))
  private val range = DateRange(Some(firstDay), Some(lastDay))
  private val lastMicro = LocalTime.MAX.withNano(999999000)

  /**
   * Entries of the External folders on the four days in the server's time zone, newest first, each with its day there: at the
   * first instant and at the last microsecond of the range's days and of those around it, and two pairs of one instant each,
   * which only their IDs order
   */
  private def entriesOnDays(first: ExternalFolder, second: ExternalFolder): List[(ExternalHistoryEntry, LocalDate)] = {
    val written = List(
      (first, Kind.Paused, dayBefore, LocalTime.NOON),
      (second, Kind.Resumed, dayBefore, lastMicro),
      (first, Kind.Removed, firstDay, LocalTime.MIDNIGHT),
      (second, Kind.Paused, firstDay, LocalTime.MIDNIGHT),
      (first, Kind.Resumed, firstDay, LocalTime.of(9, 30)),
      (first, Kind.Paused, firstDay, LocalTime.of(18, 0)),
      (second, Kind.Removed, lastDay, LocalTime.of(7, 0)),
      (first, Kind.Resumed, lastDay, LocalTime.NOON),
      (first, Kind.Paused, lastDay, LocalTime.NOON),
      (second, Kind.Resumed, lastDay, lastMicro),
      (first, Kind.Removed, dayAfter, LocalTime.MIDNIGHT),
      (first, Kind.Resumed, dayAfter, LocalTime.of(15, 0)),
      (second, Kind.Paused, dayAfter, LocalTime.of(20, 0))
    ).map((of, kind, day, time) => writtenEntry(entryOf(of.persistedId, kind, atServer(day, time))) -> day)
    written.sortWith((one, other) => isNewer(one._1, other._1))
  }

  /** The entries, newest first, that the filter keeps of those with their days */
  private def keptBy(
      filter: ExternalHistoryFilter,
      entries: List[(ExternalHistoryEntry, LocalDate)]): List[ExternalHistoryEntry] =
    entries.collect {
      case (entry, day)
          if filter.externalFolderId.forall(_ == entry.externalFolderId) && filter.kinds.contains(entry.kind) &&
            filter.days.forall(days => days.from.forall(!day.isBefore(_)) && days.to.forall(!day.isAfter(_))) =>
        entry
    }

  /** The last entry of the kind of the External folder, as its history reads it */
  private def lastOf(archive: ExternalFolder, kind: ExternalHistoryKind): ExternalHistoryEntry =
    entriesOf(archive).filter(_.kind == kind).last

  /** What became of each file of the entry, by its path, as the first page of its files has it */
  private def fatesIn(entry: ExternalHistoryEntry): List[(String, ExternalHistoryFate)] = {
    val page = externalFolders.entryFiles(entry.persistedId)
    page.next shouldBe None
    page.files.map(shown => shown.file.relPath -> shown.fate)
  }

  /** Every page of the entry's files, read each from the last file of the one before, to the last page */
  private def allPagesOf(entryId: String): List[ExternalHistoryFiles] =
    Iterator
      .unfold(Option(Option.empty[ExternalHistoryFiles.After])) {
        _.map {
          after =>
            val page = externalFolders.entryFiles(entryId, after)
            (page, page.next.map(Some(_)))
        }
      }
      .toList

  /** When the asset was removed, from which its Recovery window is counted */
  private def removedAt(assetId: String): LocalDateTime =
    testApp.txManager.asReadOnly(testApp.DAO.asset.getRecycledAt(Set(assetId)))(assetId)

  /** When the Recovery window of the Recoverable asset ends, as the Setting is now */
  private def windowEndOf(assetId: String): LocalDateTime = RecoveryWindow.of(testApp.settings.current).endOf(removedAt(assetId))

  /** Has so many days pass for the one Recoverable asset alone: it was removed so much earlier */
  private def removedDaysAgo(assetId: String, days: Int): Unit =
    testApp.txManager.withTransaction {
      update(s"UPDATE asset SET ${shifted("recycled_at", -days * Day)} WHERE id = ?", assetId)
    }

  test("The history of an External folder, and the Library's with its deleted ones, is read newest first, as many as asked for") {

    /**
     * Setup:
     *
     * Three External folders of the suite's Library with no files. 30 entries are written a minute apart, every sixth of the
     * second External folder and the others of the first, and then an Admin's removal of the first, a minute ago, whose reason is
     * of a code that the code does not know and which lists two files that it removed, one that it kept, and one with a reason
     * that the code does not know. Then the third is deleted. Another Library has an External folder with an entry.
     *
     * Assertions:
     *
     * The first's history reads the newest 20 of its 26 entries, newest first, and that earlier ones follow; 40 of them reads all
     * 26, and that none follows. The Library's reads its newest 20 of the 32 newest first, the deletion first, with when the
     * deleted External folder can be restored until and that it was not purged now, then the removal, then the others of both.
     * The removal counts its files by their reasons as stored: two with none, one kept as unread, and one of the reason the code
     * does not know; and its reason reads as stored. No other entry counts a file.
     *
     * Edge cases:
     *
     * The other Library's entry is in neither, and the other Library's External folder has no history in this one. Its files, and
     * Purge now of it, are refused as an entry that the Library does not have, and so is Purge now of an entry of this Library as
     * one of an External folder that it is not of.
     */
    val other = addLibrary()
    val (theirs, theirEntry) = asAdmin(other) {
      val theirs = external(directory(), "Theirs")
      (theirs, writtenEntry(entryOf(theirs.persistedId, Kind.Paused, minutesAgo(1))))
    }
    switchContextRepo(testContext.repository)
    val (first, second, gone) = (external(directory(), "First"), external(directory(), "Second"), external(directory(), "Gone"))

    val older = (1 to 30).toList.map {
      n =>
        val of = if (n % 6 == 0) second else first
        writtenEntry(entryOf(of.persistedId, if (n % 2 == 0) Kind.Paused else Kind.Resumed, minutesAgo(60 - n)))
    }
    val ofRemoval = entryOf(first.persistedId, Kind.RemovedGone, minutesAgo(1))
      .copy(reason = Some(ExternalHistoryReason("RenamedSince", ujson.Obj("old_field" -> 3))))
    val unread = ExternalHistoryReason("Unread", ujson.Obj("rel_path" -> "b.png"))
    val vanished = ExternalHistoryReason("Vanished", ujson.Obj("since" -> "yesterday"))
    val removal = writtenEntry(
      ofRemoval,
      Seq(
        fileOf(ofRemoval, "a.png", Some(BaseDao.genId)),
        fileOf(ofRemoval, "c.png", Some(BaseDao.genId)),
        fileOf(ofRemoval, "d.png", Some(BaseDao.genId), Some(unread)),
        fileOf(ofRemoval, "e.png", None, Some(vanished))
      )
    )
    externalFolders.remove(gone.persistedId) shouldBe 0
    val deletedAt = testApp.txManager.asReadOnly(testApp.DAO.externalFolder.findRemoved(gone.persistedId)).get.removedAt.get

    val ofFirst = removal.persistedId :: older.filterNot(_.externalFolderId == second.persistedId).reverse.map(_.persistedId)
    val ofItsOwn = ExternalHistoryFilter.all(Some(first.persistedId))
    val firstPage = externalFolders.history(ofItsOwn, before = None, limit = 20)
    (firstPage.entries.map(_.entry.persistedId), firstPage.next.isDefined) shouldBe (ofFirst.take(20), true)
    val whole = externalFolders.history(ofItsOwn, before = None, limit = 40)
    (whole.entries.map(_.entry.persistedId), whole.next.isDefined) shouldBe (ofFirst, false)

    val ofLibrary = ExternalHistoryFilter.all(None)
    val library = externalFolders.history(ofLibrary, before = None, limit = 20)
    library.next.isDefined shouldBe true
    val List(deletion, removed) = library.entries.take(2): @unchecked
    (deletion.entry.kind, deletion.entry.externalFolderId, deletion.entry.assets) shouldBe (
      Kind.Deleted,
      gone.persistedId,
      Some(0))
    deletion.deletion shouldBe Some(
      ExternalDeletion(RecoveryWindow.of(testApp.settings.current).endOf(deletedAt), isPurged = false))
    library.entries.drop(2).map(_.entry.persistedId) shouldBe older.reverse.take(18).map(_.persistedId)

    removed.entry shouldBe removal
    removed.files shouldBe ExternalHistoryCounts(Map(None -> 2, Some("Unread") -> 1, Some("Vanished") -> 1))
    (removed.files.total, removed.deletion) shouldBe (4, None)
    library.entries.filterNot(_ == removed).map(_.files.total).toSet shouldBe Set(0)

    externalFolders.history(ofLibrary, before = None).entries.map(_.entry.externalFolderId) should not contain theirs.persistedId
    externalFolders.history(ExternalHistoryFilter.all(Some(theirs.persistedId)), before = None).entries shouldBe empty
    intercept[NotFoundException](externalFolders.entryFiles(theirEntry.persistedId))
    intercept[NotFoundException](externalFolders.toPurgeNow(PurgeNowTarget.Entry(theirs.persistedId, theirEntry.persistedId)))
    intercept[NotFoundException](externalFolders.toPurgeNow(PurgeNowTarget.Entry(second.persistedId, removal.persistedId)))
  }

  test("The history is read a page at a time from a cursor, by External folder, kinds and days, each entry once and in order") {

    /**
     * Setup:
     *
     * The server's time zone is New York's. The External folders "First" and "Second" have 13 entries of three kinds over four
     * days there: on the day before a two-day range, at noon and at its last microsecond; on the range's first day, two at its
     * first instant and two later; on its last day, two at noon, one in the morning and one at its last microsecond; and on the
     * day after it, one at its first instant and two later.
     *
     * Assertions:
     *
     * Read three at a time, each page from the cursor of the one before, every filter of the table reads the entries that it
     * keeps, newest first and those of one instant by their IDs, each once and none missed, to its last page, which alone says
     * that none follows: all 13; First's 8; the 8 of the range; its 6 pauses and resumes, in two full pages; First's one removal
     * in it; Second's 3 from its last day on; the 3 pauses until its first day; and none of Second's deletions, in one empty
     * page. Every page but the last has three entries, and its next page begins after the last of them.
     *
     * Edge cases:
     *
     * By the server's time zone, the range keeps the entries at its first day's first instant and at its last day's last
     * microsecond, which are the last and the first that it reads, and neither the one a microsecond before it nor the one at the
     * first instant of the day after. A cursor later than the range's last day, and one at the first instant of the day after it
     * with an ID after every other, read the range from its last day, as its first page does.
     */
    withJvmTimeZone("America/New_York") {
      val (first, second) = (external(directory(), "First"), external(directory(), "Second"))
      val entries = entriesOnDays(first, second)
      val every = ExternalHistoryKind.values.toSet
      val inRange = ExternalHistoryFilter(None, every, Some(range))
      val filters = List(
        ExternalHistoryFilter(None, every, None) -> 13,
        ExternalHistoryFilter(Some(first.persistedId), every, None) -> 8,
        inRange -> 8,
        ExternalHistoryFilter(None, Set(Kind.Paused, Kind.Resumed), Some(range)) -> 6,
        ExternalHistoryFilter(Some(first.persistedId), Set(Kind.Removed), Some(range)) -> 1,
        ExternalHistoryFilter(Some(second.persistedId), every, Some(DateRange(Some(lastDay), None))) -> 3,
        ExternalHistoryFilter(None, Set(Kind.Paused), Some(DateRange(None, Some(firstDay)))) -> 3,
        ExternalHistoryFilter(Some(second.persistedId), Set(Kind.Deleted), None) -> 0
      )
      for ((filter, kept) <- filters) withClue(s"$filter: ") {
        val pages = pagesFrom(filter, before = None, limit = 3)
        idsIn(pages) shouldBe keptBy(filter, entries).map(_.persistedId)
        idsIn(pages) should have size kept
        for (page <- pages.init) (page.entries.size, page.next) shouldBe (3, Some(cursorAfter(page.entries.last.entry)))
        pages.last.next shouldBe None
      }

      val ofRange = pagesFrom(inRange, before = None, limit = 3).flatMap(_.entries.map(_.entry.createdAt.get))
      (ofRange.head, ofRange.last) shouldBe (atServer(lastDay, lastMicro), atServer(firstDay, LocalTime.MIDNIGHT))
      val firstPage = externalFolders.history(inRange, before = None, limit = 3)
      val lastId = "ffffffff-ffff-ffff-ffff-ffffffffffff"
      for (at <- List(atServer(dayAfter, LocalTime.of(16, 0)), atServer(dayAfter, LocalTime.MIDNIGHT)))
        withClue(s"From $at: ") {
          externalFolders.history(inRange, Some(ExternalHistoryPage.Before(at, lastId)), limit = 3) shouldBe firstPage
        }
    }
  }

  test("The history read through an entry has each entry that the filter keeps down to it, and says whether earlier ones follow") {

    /**
     * Setup:
     *
     * The server's time zone is New York's, and the External folders "First" and "Second" have the 13 entries over four days
     * there of the test before.
     *
     * Assertions:
     *
     * Read through an entry, each filter of the table answers every entry that it keeps from the newest down to that entry,
     * newest first, and none older; its next page begins after them, and the pages from it read the rest of what it keeps, each
     * once. Every entry through a resume of the range's first day: 9, and 4 more follow. First's through its oldest: all 8 of
     * them, and none follows. The pauses through that resume, which they leave out: the 3 pauses newer than it, and 2 follow.
     *
     * Edge cases:
     *
     * Through an entry older than the range's first day, the range's read stops at that day: all 8 of the range, and none
     * follows. Through one later than its last day, it answers none, and the 8 of the range follow. An entry ID that the Library
     * does not have is a `NotFoundException`.
     */
    withJvmTimeZone("America/New_York") {
      val (first, second) = (external(directory(), "First"), external(directory(), "Second"))
      val entries = entriesOnDays(first, second)
      def at(day: LocalDate, time: LocalTime): ExternalHistoryEntry =
        entries.collectFirst { case (entry, _) if entry.createdAt.get == atServer(day, time) => entry }.get
      val every = ExternalHistoryKind.values.toSet
      val inRange = ExternalHistoryFilter(None, every, Some(range))
      val resume = at(firstDay, LocalTime.of(9, 30))
      val throughs = List(
        (ExternalHistoryFilter(None, every, None), resume, 9, 4),
        (ExternalHistoryFilter(Some(first.persistedId), every, None), at(dayBefore, LocalTime.NOON), 8, 0),
        (ExternalHistoryFilter(None, Set(Kind.Paused), None), resume, 3, 2),
        (inRange, at(dayBefore, LocalTime.NOON), 8, 0),
        (inRange, at(dayAfter, LocalTime.of(15, 0)), 0, 8)
      )
      for ((filter, entry, answered, following) <- throughs)
        withClue(s"$filter through the ${entry.kind} of ${entry.createdAt.get}: ") {
          val (through, earlier) = keptBy(filter, entries).span(!isNewer(entry, _))
          val page = externalFolders.historyThrough(filter, entry.persistedId)
          page.entries.map(_.entry.persistedId) shouldBe through.map(_.persistedId)
          page.next.isDefined shouldBe earlier.nonEmpty
          idsIn(page.next.toList.flatMap(next => pagesFrom(filter, Some(next), limit = 3))) shouldBe earlier.map(_.persistedId)
          (through.size, earlier.size) shouldBe (answered, following)
        }

      intercept[NotFoundException](externalFolders.historyThrough(ExternalHistoryFilter.all(None), BaseDao.genId))
    }
  }

  test("The files of an entry say what became of each since, and Purge now of the entry takes those that are recoverable") {

    /**
     * Setup:
     *
     * An External folder with fourteen images, whose first five files are deleted and removed by two scans: an entry of the
     * removal. The first file comes back, and the next scans bring its asset back, and then it is deleted again and removed
     * again. The second's asset is purged now. The third's was removed 31 days ago, as far as the asset tells, and the daily job
     * ends its window. Then the fourth's was too, and the External folder is paused. The fifth's stays as it was. Then Purge now
     * of the entry of the removal is confirmed and asked for, and asked for again.
     *
     * Assertions:
     *
     * The removal's files say: the first came back, by the scan's entry of the returns; the second was purged now, and the third
     * at the end of its window, by those entries; the fourth stays a Recoverable asset past the end of its window as its External
     * folder is paused; and the fifth can come back until its window ends. The file of the returns says that its asset was
     * removed again, by the second removal, whose file says that it can come back until its own window ends. Purge now of the
     * removal's entry counts and purges the fourth's and the fifth's assets alone, and is an entry that names the removal's; the
     * removal's files then say so of both. Asked again, it is refused, as none of them is recoverable any more.
     *
     * Edge cases:
     *
     * The first's asset is a Recoverable asset again, though not by the removal's entry, which Purge now of it leaves alone.
     */
    val dir = directory()
    val archive = withImages(dir, numbered(1 to 14))
    val id = archive.persistedId
    val ids = numbered(1 to 5).map(path => path -> assetAt(archive, path).persistedId).toMap
    val bytes = Files.readAllBytes(dir.resolve("1.png"))
    for (path <- numbered(1 to 5)) Files.delete(dir.resolve(path))
    scanTwice(archive)
    val removal = lastOf(archive, Kind.Removed)

    written(dir, "1.png", bytes)
    scanTwice(archive)
    val returns = lastOf(archive, Kind.Returned)
    Files.delete(dir.resolve("1.png"))
    scanTwice(archive)
    val removedAgain = lastOf(archive, Kind.Removed)
    removedAgain should not be removal
    confirmedPurge(PurgeNowTarget.Assets(id, Set(ids("2.png")))) shouldBe Set(ids("2.png"))
    val purgedNow = lastOf(archive, Kind.PurgedNow)
    removedDaysAgo(ids("3.png"), 31)
    externalFolders.endRecoveryWindows()
    val ended = lastOf(archive, Kind.WindowEnded)
    removedDaysAgo(ids("4.png"), 31)
    externalFolders.pause(id)

    fatesIn(removal) shouldBe List(
      "1.png" -> Fate.CameBack(returns),
      "2.png" -> Fate.PurgedNow(purgedNow),
      "3.png" -> Fate.WindowEnded(ended),
      "4.png" -> Fate.HeldOpen(windowEndOf(ids("4.png")), Some(WindowOpen.Paused)),
      "5.png" -> Fate.Recoverable(windowEndOf(ids("5.png")))
    )
    fatesIn(returns) shouldBe List("1.png" -> Fate.Removed(removedAgain))
    fatesIn(removedAgain) shouldBe List("1.png" -> Fate.Recoverable(windowEndOf(ids("1.png"))))

    val ofRemoval = PurgeNowTarget.Entry(id, removal.persistedId)
    val keptByRemoval = Set(ids("4.png"), ids("5.png"))
    externalFolders.toPurgeNow(ofRemoval).work.assets shouldBe 2
    confirmedPurge(ofRemoval) shouldBe keptByRemoval
    val purgedByEntry = lastOf(archive, Kind.PurgedNow)
    purgedByEntry.reason shouldBe Some(ExternalHistoryReason("Entry", ujson.Obj("entry_id" -> removal.persistedId)))
    fatesIn(removal).drop(3) shouldBe List("4.png" -> Fate.PurgedNow(purgedByEntry), "5.png" -> Fate.PurgedNow(purgedByEntry))
    recoverable should contain(ids("1.png"))
    intercept[IllegalOperationException](confirmedPurge(ofRemoval)).getMessage shouldBe Const.Msg.Err.RECOVERABLE_GONE
    afterThePurgeQueue()
  }

  test("The files of an entry are read a page at a time by their paths in byte order, to the last, each once") {

    /**
     * Setup:
     *
     * An External folder with an image. An entry of it lists 101 files: 97 that name no asset, among them two at one path, as two
     * Recoverable assets may be one file; one whose name sorts first in byte order and last in a Locale's; one of the asset of
     * the image; and one of an asset that is gone.
     *
     * Assertions:
     *
     * The files are read in three pages of 50, 50 and 1, each from the last file of the one before, by their paths in byte order,
     * and by their IDs at one path. Every file is read once, and only the last page says that none follows. Each says what became
     * of it: no asset, the asset in the Library, or purged.
     */
    val dir = directory()
    val archive = withImages(dir, numbered(1 to 1))
    val live = assetAt(archive, "1.png").persistedId
    val goneAsset = BaseDao.genId
    val entry = entryOf(archive.persistedId, Kind.ChangesAccepted, minutesAgo(1))
    val twins = List("twin.png", "twin.png").map(fileOf(entry, _))
    val numbered99 = (1 to 95).map(n => fileOf(entry, f"dir/$n%03d.png"))
    val files = twins ++ numbered99 ++ Seq(
      fileOf(entry, "Zebra.png"),
      fileOf(entry, "apple.png"),
      fileOf(entry, "live.png", Some(live)),
      fileOf(entry, "gone.png", Some(goneAsset)))
    files should have size 101
    writtenEntry(entry, files)

    val pages = allPagesOf(entry.persistedId)
    pages.map(_.files.size) shouldBe List(50, 50, 1)
    pages.map(_.next.isDefined) shouldBe List(true, true, false)
    val read = pages.flatMap(_.files)
    read.map(_.file.persistedId) shouldBe files.sortBy(file => (file.relPath, file.persistedId)).map(_.persistedId)
    read.map(_.file.relPath).take(2) shouldBe List("Zebra.png", "apple.png")
    val fates = read.map(shown => shown.file.relPath -> shown.fate).toMap
    (fates("live.png"), fates("gone.png"), fates("twin.png"), fates("dir/001.png")) shouldBe
      (Fate.InLibrary, Fate.Purged, Fate.NoAsset, Fate.NoAsset)
  }

  test(
    "A deletion's entry lists what the deleted External folder remembers while its window runs, and stands for it in Purge now") {

    /**
     * Setup:
     *
     * An External folder with three images, which an Admin deletes; then the second's asset is purged now. Then the External
     * folder is restored, and deleted again. 31 days pass. Purge now of the first deletion's entry is asked for; then that of the
     * second's is confirmed and asked for, while the database refuses to delete the first asset's row, which the purge queue
     * does, and then once it no longer refuses.
     *
     * Assertions:
     *
     * While its window runs, the deletion's entry offers its External folder to be restored until the window's end, and lists the
     * three files that it remembers, each of whose assets can come back until then; once the purge queue has taken the second's
     * asset, it lists the other two. Once the External folder is restored, the entry offers nothing and lists no file. The second
     * deletion's entry offers it and lists the two, as long as its window runs; once it has ended, it lists none, and offers it
     * until a time that has passed. Purge now of the first deletion's entry is refused, as a Restore undid that deletion. Purge
     * now of the second's stands for the deleted External folder: it purges both of its assets, after which the entry says that
     * it was purged now, as long as the External folder's row is there, and offers nothing once it is gone.
     */
    val dir = directory()
    val archive = withImages(dir, numbered(1 to 3))
    val id = archive.persistedId
    val ids = numbered(1 to 3).map(path => assetAt(archive, path).persistedId)
    externalFolders.remove(id) shouldBe 3
    val firstDeletion = lastOf(archive, Kind.Deleted)
    def deletionNow(entry: ExternalHistoryEntry): Option[ExternalDeletion] =
      externalFolders.history(ExternalHistoryFilter.all(Some(id)), before = None).entries.find(_.entry == entry).get.deletion
    def until = windowEndOf(ids.head)

    deletionNow(firstDeletion) shouldBe Some(ExternalDeletion(until, isPurged = false))
    fatesIn(firstDeletion) shouldBe numbered(1 to 3).map(_ -> Fate.Recoverable(until)).toList
    confirmedPurge(PurgeNowTarget.Assets(id, Set(ids(1)))) shouldBe Set(ids(1))
    afterThePurgeQueue()
    fatesIn(firstDeletion).map(_._1) shouldBe List("1.png", "3.png")

    externalFolders.restore(id)
    settle(archive)
    (deletionNow(firstDeletion), fatesIn(firstDeletion)) shouldBe (None, Nil)
    externalFolders.remove(id) shouldBe 2
    val secondDeletion = lastOf(archive, Kind.Deleted)
    (deletionNow(firstDeletion), fatesIn(firstDeletion)) shouldBe (None, Nil)
    deletionNow(secondDeletion) shouldBe Some(ExternalDeletion(until = windowEndOf(ids.head), isPurged = false))
    fatesIn(secondDeletion).map(_._1) shouldBe List("1.png", "3.png")

    letDaysPass(31)
    val ended = deletionNow(secondDeletion).get
    ended.isOpen(Util.utcNow.toLocalDateTime) shouldBe false
    fatesIn(secondDeletion) shouldBe Nil

    val ofFirst = PurgeNowTarget.Entry(id, firstDeletion.persistedId)
    intercept[IllegalOperationException](externalFolders.toPurgeNow(ofFirst)).getMessage shouldBe
      Const.Msg.Err.EXTERNAL_FOLDER_RESTORED
    val ofDeletion = PurgeNowTarget.Entry(id, secondDeletion.persistedId)
    externalFolders.toPurgeNow(ofDeletion).work.assets shouldBe 2
    // The External folder's row goes once the purge queue has taken its assets
    val allowDeleting = refuse("DELETE", "asset", ids.head)
    try {
      confirmedPurge(ofDeletion) shouldBe Set(ids.head, ids(2))
      afterThePurgeQueue()
      deletionNow(secondDeletion).map(_.isPurged) shouldBe Some(true)
    } finally allowDeleting()
    lastOf(archive, Kind.PurgedNow).reason shouldBe Some(ExternalHistoryReason("Deleted"))
    testApp.service.library.requeuePurgePending()
    eventually(deletionNow(secondDeletion) shouldBe None)
  }

  test("Each entry says whether its External folder is deleted now, from its deletion on, after its row is gone too") {

    /**
     * Setup:
     *
     * An External folder with one image, paused by an Admin, and another with an entry of its own. An Admin deletes the first,
     * restores it, deletes it again and purges it now, and the purge queue takes its row.
     *
     * Assertions:
     *
     * Every entry of the first says that it is deleted, in the Library's history and in its own, while its deletion stands and
     * once its row is gone; none does while it is restored. The other's entry never says so.
     */
    val archive = withImages(directory(), numbered(1 to 1))
    val id = archive.persistedId
    externalFolders.pause(id)
    val other = external(directory(), name = "Other")
    writtenEntry(entryOf(other.persistedId, Kind.Paused, minutesAgo(0)))
    def deletedNow(filter: ExternalHistoryFilter): Map[String, Set[Boolean]] =
      externalFolders
        .history(filter, before = None)
        .entries
        .groupMap(_.entry.externalFolderId)(_.isFolderDeleted)
        .map((folderId, deleted) => folderId -> deleted.toSet)
    def inLibrary = deletedNow(ExternalHistoryFilter.all(None))

    inLibrary shouldBe Map(id -> Set(false), other.persistedId -> Set(false))
    externalFolders.remove(id) shouldBe 1
    inLibrary shouldBe Map(id -> Set(true), other.persistedId -> Set(false))
    deletedNow(ExternalHistoryFilter.all(Some(id))) shouldBe Map(id -> Set(true))

    externalFolders.restore(id)
    settle(archive)
    inLibrary shouldBe Map(id -> Set(false), other.persistedId -> Set(false))

    externalFolders.remove(id) shouldBe 1
    confirmedPurge(PurgeNowTarget.Deleted(id)).size shouldBe 1
    eventually(testApp.txManager.asReadOnly(testApp.DAO.externalFolder.findRemoved(id)) shouldBe None)
    inLibrary shouldBe Map(id -> Set(true), other.persistedId -> Set(false))
  }

  test("The history's reads use their indexes, and read no more of the entries or files than they show") {

    /**
     * Setup:
     *
     * 5,000 entries a minute apart of 50 External folders, of four kinds in turn, the oldest of which lists 10,000 files each of
     * an asset of its own; and an External folder that remembers the files of 10,000 assets, as a deleted one does. Analyzed,
     * then rolled back once the plans are read.
     *
     * Assertions:
     *
     * Each statement of the reads reads an index: a page of the entries of two kinds within a range of days, from a cursor, of an
     * External folder by `external_history_02` and of the Library by `external_history_01`, and the Library's entries of that
     * filter through one of them, none of the three sorting what it reads, each page seeking its cursor and the read through the
     * entry ending at that entry in the index, though the range's days bound both ends too; the counts of a page's entries'
     * files, and a page of the files of the entry from the middle on, by `external_history_file_01`, the page with no sort; the
     * files that name the assets of a page by `external_history_file_02`; and a page of what the External folder remembers, from
     * the middle on, by `external_file_01`, with no sort.
     */
    val repositoryId = RequestContext.getRepository.persistedId
    val dao = history.asInstanceOf[altitude.core.dao.jdbc.ExternalHistoryDao]
    val fileDao = testApp.DAO.externalFile.asInstanceOf[altitude.core.dao.jdbc.ExternalFileDao]
    val deleted = external(directory())
    val template = testContext.insertAsset(testContext.makeAsset(user = Some(admin)))
    val createdAt = if (isPostgres) "now() - g.n * interval '1 minute'" else "datetime('now', '-' || g.n || ' minutes')"
    val now = if (isPostgres) "now()" else "datetime('now')"
    val kind = "CASE g.n % 4 WHEN 0 THEN 'removed' WHEN 1 THEN 'paused' WHEN 2 THEN 'resumed' ELSE 'path_edited' END"
    val oldest = seededId("entry-", 5000)
    // Two of the four kinds, on the days of every entry, by the server's time zone as the read cuts them
    val today = LocalDate.now()
    val days = Some(DateRange(Some(today.minusDays(7)), Some(today)))
    def filtered(externalFolderId: Option[String]) = ExternalHistoryFilter(externalFolderId, Set(Kind.Removed, Kind.Paused), days)
    val cursor = Some(ExternalHistoryPage.Before(minutesAgo(100), seededId("entry-", 100)))
    val assetIds = (1 to 50).map(seededId("asset-", _)).toSet

    val plans = atScale {
      update(
        s"""WITH RECURSIVE g (n) AS (SELECT 1 UNION ALL SELECT n + 1 FROM g WHERE n < 5000)
           |INSERT INTO external_history (id, repository_id, external_folder_id, name, path, kind, created_at)
           |SELECT ${seeded("entry-", "g.n")}, ?, ${seeded("folder-", "g.n % 50")}, 'Archive', '/archive', $kind, $createdAt
           |  FROM g""".stripMargin,
        repositoryId
      )
      update(
        s"""WITH RECURSIVE g (n) AS (SELECT 1 UNION ALL SELECT n + 1 FROM g WHERE n < 10000)
           |INSERT INTO external_history_file (id, repository_id, entry_id, rel_path, asset_id, created_at)
           |SELECT ${seeded("file-", "g.n")}, ?, ?, ${seeded("dir/", "g.n")}, ${seeded("asset-", "g.n")}, $now
           |  FROM g""".stripMargin,
        repositoryId,
        oldest
      )
      // Copies of the template, each the original of a file that the External folder remembers
      seedCopies(template.persistedId, copies = 10000, folders = 1)
      update(
        s"""INSERT INTO external_file (id, repository_id, external_folder_id, rel_path, size_bytes, modified_at, found_at, state,
           |                           asset_id)
           |SELECT 'f' || substr(id, 2), repository_id, ?, 'dir/' || id || '.png', 1, 1, $now, 'indexed', id
           |  FROM asset
           | WHERE repository_id = ? AND id NOT LIKE '%-%'""".stripMargin,
        deleted.persistedId,
        repositoryId
      )
    } {
      if (isPostgres) update("SET LOCAL enable_bitmapscan = off")
      val pageOfFolder = dao.entriesStatement(filtered(Some(seededId("folder-", 7))), cursor, through = None, limit = Some(21))
      val page = dao.entriesStatement(filtered(None), cursor, through = None, limit = Some(21))
      val through =
        dao.entriesStatement(filtered(None), before = None, Some(history.getById(seededId("entry-", 300))), limit = None)
      val firstPage = (1 to 20).map(seededId("entry-", _)).toSet
      val middle = Some((seededId("dir/", 5000), seededId("file-", 5000)))
      List(
        pageOfFolder,
        page,
        through,
        dao.countsStatement(firstPage),
        dao.filesStatement(oldest, middle, 51),
        dao.namingStatement(assetIds, besides = oldest),
        fileDao.originalsStatement(deleted.persistedId, Some(s"dir/${"%036d".format(5000)}.png"), 51)
      ).map((sql, values) => lookupPlanOf(sql, values))
    }

    val sortOfAll = if (isPostgres) """(?m)^\s*(->\s+)?Sort\s+\(""".r else "USE TEMP B-TREE FOR ORDER BY".r
    val List(ofFolder, ofLibrary, throughEntry, counts, files, naming, remembered) = plans: @unchecked
    for (
      (plan, index) <- List(
        ofFolder -> "external_history_02",
        ofLibrary -> "external_history_01",
        throughEntry -> "external_history_01",
        counts -> "external_history_file_01",
        files -> "external_history_file_01",
        naming -> "external_history_file_02",
        remembered -> "external_file_01"
      )
    )
      withClue(plan)(plan should include(index))
    for (plan <- List(ofFolder, ofLibrary, throughEntry, files, remembered))
      withClue(plan)(sortOfAll.findFirstIn(plan) shouldBe None)
    // A page begins at its cursor in the index, and the read through an entry ends at that entry, though a day bounds each end too
    val (fromCursor, downToEntry) =
      if (isPostgres) ("ROW(created_at, id) < ROW(", "ROW(created_at, id) >= ROW(")
      else ("(created_at,id)<(?,?)", "(created_at,id)>(?,?)")
    for (plan <- List(ofFolder, ofLibrary)) withClue(plan)(plan should include(fromCursor))
    withClue(throughEntry)(throughEntry should include(downToEntry))
  }

  test("An entry of 100,000 files is read a page at a time to its last page, each page in as many statements", Slow) {

    /**
     * Setup:
     *
     * An entry of an External folder that lists 100,000 files, each of an asset that is gone, written in one statement, analyzed,
     * then rolled back once its files are read.
     *
     * Assertions:
     *
     * Its files are read a page of 50 at a time, each from the last file of the one before, to the last page, which says that
     * none follows: every file once, by its path in byte order, and each purged. The last page is read in as many statements as
     * the first.
     */
    val dir = directory()
    val archive = external(dir)
    val entry = entryOf(archive.persistedId, Kind.Removed, minutesAgo(1))
    val count = 100000
    val now = if (isPostgres) "now()" else "datetime('now')"

    val (pages, statements) = atScale {
      history.add(entry): Unit
      update(
        s"""WITH RECURSIVE g (n) AS (SELECT 1 UNION ALL SELECT n + 1 FROM g WHERE n < $count)
           |INSERT INTO external_history_file (id, repository_id, entry_id, rel_path, asset_id, created_at)
           |SELECT ${seeded("file-", "g.n")}, ?, ?, ${seeded("dir/", "g.n")}, ${seeded("asset-", "g.n")}, $now
           |  FROM g""".stripMargin,
        RequestContext.getRepository.persistedId,
        entry.persistedId
      )
    } {
      def statementsOf(after: Option[ExternalHistoryFiles.After]): Int =
        StatementCall.during(externalFolders.entryFiles(entry.persistedId, after)).count(_.isRun)
      val pages = allPagesOf(entry.persistedId)
      val last = pages.init.last.next
      (pages, (statementsOf(None), statementsOf(last)))
    }

    pages should have size count / Const.ExternalHistory.FILES_PAGE
    (pages.init.forall(_.next.isDefined), pages.last.next) shouldBe (true, None)
    val read = pages.flatMap(_.files)
    read.map(_.file.relPath) shouldBe (1 to count).map(seededId("dir/", _))
    read.map(_.fate).distinct shouldBe List(Fate.Purged)
    statements._2 shouldBe statements._1
  }
}
