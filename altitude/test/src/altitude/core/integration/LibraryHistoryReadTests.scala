package altitude.core.integration

import altitude.test.StatementCall
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Altitude
import altitude.core.NotFoundException
import altitude.core.RequestContext
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.AccountSnapshot
import altitude.core.models.ExternalHistoryEntry
import altitude.core.models.ExternalHistoryFile
import altitude.core.models.ExternalHistoryGroup
import altitude.core.models.ExternalHistoryKind
import altitude.core.models.HistoryAction
import altitude.core.models.HistoryAuthor
import altitude.core.models.HistoryChange
import altitude.core.models.HistoryDetail
import altitude.core.models.HistoryKind
import altitude.core.models.HistoryListed
import altitude.core.models.HistoryPosition
import altitude.core.models.HistoryProperty
import altitude.core.models.HistorySpan
import altitude.core.models.HistoryValues
import altitude.core.models.LibraryHistoryEntry
import altitude.core.models.LibraryHistoryFilter
import altitude.core.models.LibraryHistoryPage
import altitude.core.models.Settings
import altitude.core.util.Util

/** The Library history as it is read, and how long its entries are kept */
@DoNotDiscover class LibraryHistoryReadTests(override val testApp: Altitude) extends IntegrationTestCore {

  /** An entry of the context repository's history, written `days` ago */
  private def aged(days: Int, undoes: Option[LibraryHistoryEntry] = None): LibraryHistoryEntry =
    testApp.txManager.withTransaction(
      testApp.DAO.libraryHistory.add(LibraryHistoryEntry(
        action = if (undoes.isEmpty) HistoryAction.AssetsMoved else HistoryAction.ChangeUndone,
        undoesId = undoes.map(_.persistedId),
        createdAt = Some(Util.utcNow.minusDays(days).toLocalDateTime)
      )))

  private def history = testApp.service.libraryHistory

  private def snapshot(name: String, id: String = BaseDao.genId): AccountSnapshot =
    AccountSnapshot(id, name, username = name.toLowerCase, email = s"$name@example.com")

  private val start: LocalDateTime = LocalDateTime.of(2024, 6, 10, 12, 0)

  /** An entry of the Library's own history, written this many minutes after [[start]] */
  private def own(
      minute: Int,
      action: HistoryAction,
      actor: Option[AccountSnapshot],
      names: List[String] = Nil,
      changes: List[HistoryChange] = Nil): String =
    testApp.txManager.withTransaction(
      testApp.DAO.libraryHistory
        .add(
          LibraryHistoryEntry(
            action = action,
            actor = actor,
            detail = HistoryDetail(names = names, changes = changes),
            createdAt = Some(start.plusMinutes(minute))))
        .persistedId)

  /** An entry of the External folder history, written this many minutes after [[start]] */
  private def external(
      minute: Int,
      kind: ExternalHistoryKind,
      actor: Option[AccountSnapshot],
      name: String,
      files: Int = 0): String =
    testApp.txManager.withTransaction {
      val id = testApp.DAO.externalHistory
        .add(
          ExternalHistoryEntry(
            externalFolderId = BaseDao.genId,
            name = name,
            path = "/volumes/files",
            kind = kind,
            actor = actor,
            createdAt = Some(start.plusMinutes(minute))))
        .persistedId
      testApp.DAO.externalHistory.addFiles((1 to files).map(n => ExternalHistoryFile(entryId = id, relPath = s"$n.jpg")))
      id
    }

  private def idsOf(page: LibraryHistoryPage): List[String] = page.entries.map(_.position.entryId)

  /** Every page from the first, each read from the `next` of the one before */
  private def pagesOf(filter: LibraryHistoryFilter, limit: Int, from: Option[HistoryPosition] = None): List[LibraryHistoryPage] =
    LazyList
      .iterate(Option(history.page(filter, from, limit)))(_.flatMap(_.next).map(next => history.page(filter, Some(next), limit)))
      .takeWhile(_.isDefined)
      .flatten
      .toList

  private def isKept(entry: LibraryHistoryEntry): Boolean =
    testApp.txManager.asReadOnly(query("SELECT id FROM library_history WHERE id = ?", entry.persistedId)).nonEmpty

  test("The daily job deletes the entries older than the Setting in every Library, and none at 0") {

    /**
     * Setup:
     *
     * Entries 29 and 31 days old in each of two Libraries. The daily job runs with the Setting at 0, and then at 30 days.
     *
     * Assertions:
     *
     * At 0 every entry stays. At 30 days those 31 days old go, in both Libraries, and those 29 days old stay.
     *
     * Edge cases:
     *
     * An Undo's entry 29 days old goes with the entry 31 days old that it took back.
     */
    val ours = List(aged(31), aged(29))
    val undone = aged(31)
    val undo = aged(29, undoes = Some(undone))
    switchContextRepo(testContext.persistRepository())
    val theirs = List(aged(31), aged(29))
    val entries = ours ++ theirs ++ List(undone, undo)

    withSetting(Settings.LIBRARY_HISTORY_DAYS, "0")(testApp.runDailyTasks())
    entries.map(isKept) shouldBe entries.map(_ => true)

    withSetting(Settings.LIBRARY_HISTORY_DAYS, "30")(testApp.runDailyTasks())
    entries.map(isKept) shouldBe List(false, true, false, true, false, false)
  }

  test("Filters by person, kind, time and name work alone and together, over both histories of this Library alone") {

    /**
     * Setup:
     *
     * Ten entries a minute apart. In the Library's own history: Anna moves assets out of "Inbox", Tomas trashes some, Anna names
     * a Person "50%_off", a Watch folder's Import adds assets, and an upload's Import closes whose account is gone, so it names
     * nobody. In the External folder history: a scan removes three assets of "NAS Straße", the daily job ends a Recovery window
     * there, Tomas pauses "Archive", and Anna deletes it. Last, Anna undoes a change. No account of Tomas exists, and each of the
     * two has two names over time. Another Library has an entry of Anna's in each history.
     *
     * Assertions:
     *
     * Each filter of the table reads the entries that it keeps, newest first. The people are both, each by the latest name. The
     * removal by the scan comes with its three files.
     *
     * Edge cases:
     *
     * The upload without an account is in the whole list, and is neither a scan nor the daily job. A time range keeps an entry at
     * its first instant and leaves out one at its last. A name is found by a part of it, in any case and with "ss" for "ß", also
     * where it is only a former value, and "%" and "_" stand for themselves. A filter that can keep entries of one history alone
     * does not read the other.
     */
    switchContextRepo(testContext.persistRepository())
    external(3, ExternalHistoryKind.Paused, Some(snapshot("Anna")), "Archive")
    own(3, HistoryAction.AssetsMoved, Some(snapshot("Anna")), List("Archive"))
    switchContextRepo(testContext.persistRepository())

    val (anna, tomas) = (snapshot("Anna"), snapshot("Tom"))
    val outOfInbox = List(HistoryChange(HistoryProperty.Folder, from = HistoryValues.of("Inbox"), to = HistoryValues.of("Trips")))
    val moved = own(0, HistoryAction.AssetsMoved, Some(anna), List("Trips"), outOfInbox)
    val trashed = own(1, HistoryAction.AssetsTrashed, Some(tomas))
    val named = own(2, HistoryAction.PersonNamed, Some(anna), List("50%_off"))
    val watched = own(3, HistoryAction.WatchFolderImported, None, List("Camera strasse"))
    val uploaded = own(4, HistoryAction.Uploaded, None)
    val removed = external(5, ExternalHistoryKind.Removed, None, "NAS Straße", files = 3)
    val windowEnded = external(6, ExternalHistoryKind.WindowEnded, None, "NAS Straße")
    val paused = external(7, ExternalHistoryKind.Paused, Some(tomas.copy(name = "Tomas")), "Archive")
    val deleted = external(8, ExternalHistoryKind.Deleted, Some(anna), "Archive")
    val undone = own(9, HistoryAction.ChangeUndone, Some(anna.copy(name = "Annabel")), List("Trips"))

    val byAnna: HistoryAuthor = HistoryAuthor.Account(anna.id)
    val byTomas: HistoryAuthor = HistoryAuthor.Account(tomas.id)
    val pauses: HistoryKind = HistoryKind.External(ExternalHistoryGroup.Pauses)
    val removals: HistoryKind = HistoryKind.External(ExternalHistoryGroup.Removals)
    def at(minute: Int): OffsetDateTime = start.plusMinutes(minute).atOffset(ZoneOffset.UTC)
    val all = LibraryHistoryFilter()
    val filters = List(
      all -> List(undone, deleted, paused, windowEnded, removed, uploaded, watched, named, trashed, moved),
      all.copy(authors = Set(byAnna)) -> List(undone, deleted, named, moved),
      all.copy(authors = Set(byTomas)) -> List(paused, trashed),
      all.copy(authors = Set(HistoryAuthor.Scan)) -> List(removed, watched),
      all.copy(authors = Set(HistoryAuthor.DailyJob)) -> List(windowEnded),
      all.copy(authors = Set(byTomas, HistoryAuthor.Scan, HistoryAuthor.DailyJob)) ->
        List(paused, windowEnded, removed, watched, trashed),
      all.copy(kinds = Set(HistoryKind.Moved, HistoryKind.Trashed)) -> List(trashed, moved),
      all.copy(kinds = Set(pauses)) -> List(paused),
      all.copy(kinds = Set(HistoryKind.Imports, removals)) -> List(removed, uploaded, watched),
      all.copy(span = HistorySpan(Some(at(2)), Some(at(6)))) -> List(removed, uploaded, watched, named),
      all.copy(name = Some("STRASSE")) -> List(windowEnded, removed, watched),
      all.copy(name = Some("inbo")) -> List(moved),
      all.copy(name = Some("%")) -> List(named),
      all.copy(name = Some("%_")) -> List(named),
      all.copy(name = Some("a_c")) -> Nil,
      all.copy(authors = Set(byAnna), kinds = Set(HistoryKind.Moved, HistoryKind.Trashed, pauses)) -> List(moved),
      all.copy(authors = Set(HistoryAuthor.Scan), kinds = Set(HistoryKind.Imports, pauses)) -> List(watched),
      all.copy(authors = Set(HistoryAuthor.DailyJob), kinds = Set(HistoryKind.Purged, removals)) -> Nil,
      LibraryHistoryFilter(
        Set(byAnna, byTomas),
        Set(pauses, HistoryKind.Moved, HistoryKind.Undos),
        HistorySpan(Some(at(1)), Some(at(9))),
        Some("arch")) -> List(paused)
    )
    for ((filter, kept) <- filters) withClue(s"$filter: ")(idsOf(history.page(filter)) shouldBe kept)

    def tablesRead(filter: LibraryHistoryFilter): Set[String] =
      testApp.txManager.asReadOnly {
        val sql = StatementCall.during(history.page(filter)).map(_.sql)
        Set("library_history", "external_history").filter(table => sql.exists(_.contains(s"FROM $table\n")))
      }
    tablesRead(all) shouldBe Set("library_history", "external_history")
    tablesRead(all.copy(kinds = Set(HistoryKind.Moved))) shouldBe Set("library_history")
    tablesRead(all.copy(kinds = Set(pauses))) shouldBe Set("external_history")
    tablesRead(all.copy(authors = Set(HistoryAuthor.DailyJob))) shouldBe Set("external_history")

    val entries = history.page(all).entries
    entries.map(_.author) shouldBe List(
      Some(byAnna),
      Some(byAnna),
      Some(byTomas),
      Some(HistoryAuthor.DailyJob),
      Some(HistoryAuthor.Scan),
      None,
      Some(HistoryAuthor.Scan),
      Some(byAnna),
      Some(byTomas),
      Some(byAnna)
    )
    entries.collect { case HistoryListed.OfExternalFolder(entry, files) => entry.persistedId -> files.total } shouldBe
      List(deleted -> 0, paused -> 0, windowEnded -> 0, removed -> 3)
    history.people.map(account => (account.id, account.name)) shouldBe List(anna.id -> "Annabel", tomas.id -> "Tomas")
  }

  test("The entries of Edits that were saved and reverted before assets had versions are still read") {

    /**
     * Setup:
     *
     * A Library's history as an earlier schema version left it: an Edit was saved and then reverted, each with the control that
     * changed and no number of a version.
     *
     * Assertions:
     *
     * The filter of edits reads both, with their changes. In the database each has the code that was stored then.
     */
    switchContextRepo(testContext.persistRepository())
    def exposure(from: String, to: String): List[HistoryChange] =
      List(HistoryChange(HistoryProperty.EditControl, Some("exposure"), HistoryValues.of(from), HistoryValues.of(to)))
    val anna = Some(snapshot("Anna"))
    val saved = own(0, HistoryAction.EditSaved, anna, changes = exposure("0", "0.4"))
    val reverted = own(1, HistoryAction.EditReverted, anna, changes = exposure("0.4", "0"))

    val page = history.page(LibraryHistoryFilter(kinds = Set(HistoryKind.Edits)))
    page.entries.collect {
      case listed: HistoryListed.OfLibrary => listed.entry.persistedId -> listed.entry.detail.changes
    } shouldBe
      List(reverted -> exposure("0.4", "0"), saved -> exposure("0", "0.4"))
    testApp.txManager.asReadOnly {
      query(
        "SELECT action FROM library_history WHERE repository_id = ? ORDER BY created_at",
        RequestContext.getRepository.persistedId)
        .map(_("action"))
    } shouldBe List("edit_saved", "edit_reverted")
  }

  test("Paging goes through both histories in order, with no entry missing or repeated, even for entries of the same moment") {

    /**
     * Setup:
     *
     * Four moments a minute apart, each with three entries of each history: two kinds of the Library's own, one by a scan, and
     * two of the External folders', by the same person or a scan. Another Library has an entry.
     *
     * Assertions:
     *
     * Read at every page size from 1 to 5, each filter of the table reads every entry that it keeps once, the newest first and
     * those of one moment by their IDs, and only the last page says that none follows. Read down to any entry of either history,
     * it reads those from the newest to that one, and the pages after it read the rest.
     *
     * Edge cases:
     *
     * An entry that the filter leaves out still marks how far down to read. One that this Library does not have, but another
     * does, is a `NotFoundException`.
     */
    val theirs = own(0, HistoryAction.AssetsMoved, Some(snapshot("Anna")))
    switchContextRepo(testContext.persistRepository())
    val anna = snapshot("Anna")
    val byAnna: HistoryAuthor = HistoryAuthor.Account(anna.id)
    val written = (0 to 3).toList.flatMap {
      minute =>
        List(
          own(minute, HistoryAction.AssetsMoved, Some(anna)),
          own(minute, HistoryAction.AssetsTrashed, Some(anna)),
          own(minute, HistoryAction.WatchFolderImported, None),
          external(minute, ExternalHistoryKind.Paused, Some(anna), "Archive"),
          external(minute, ExternalHistoryKind.Removed, None, "Archive"),
          external(minute, ExternalHistoryKind.Removed, None, "Archive")
        ).map(minute -> _)
    }
    val newestFirst = written.sortBy(identity).reverse.map(_._2)
    val pauses: HistoryKind = HistoryKind.External(ExternalHistoryGroup.Pauses)
    val filters = List(
      LibraryHistoryFilter() -> Set(0, 1, 2, 3, 4, 5),
      LibraryHistoryFilter(authors = Set(byAnna)) -> Set(0, 1, 3),
      LibraryHistoryFilter(authors = Set(byAnna, HistoryAuthor.Scan)) -> Set(0, 1, 2, 3, 4, 5),
      LibraryHistoryFilter(kinds = Set(HistoryKind.Moved, HistoryKind.Trashed, pauses)) -> Set(0, 1, 3)
    )
    for ((filter, places) <- filters) withClue(s"$filter: ") {
      val kept = written.zipWithIndex.collect { case ((_, id), n) if places(n % 6) => id }.toSet
      val expected = newestFirst.filter(kept)

      for (limit <- 1 to 5) withClue(s"$limit at a time: ") {
        val pages = pagesOf(filter, limit)
        pages.flatMap(idsOf) shouldBe expected
        for (page <- pages.init) page.entries should have size limit
      }

      for (id <- newestFirst) withClue(s"Down to $id: ") {
        val (down, rest) = newestFirst.splitAt(newestFirst.indexOf(id) + 1)
        val page = history.pageThrough(filter, id)
        idsOf(page) shouldBe down.filter(kept)
        page.next.toList.flatMap(next => pagesOf(filter, 5, Some(next)).flatMap(idsOf)) shouldBe rest.filter(kept)
        page.next.isDefined shouldBe rest.exists(kept)
      }
    }
    intercept[NotFoundException](history.pageThrough(LibraryHistoryFilter(), theirs))
  }

  test("An Undo is read with the entry it took back and that entry with its Undo, in as many statements for several as for one") {

    /**
     * Setup:
     *
     * Three moves, then an Undo of each.
     *
     * Assertions:
     *
     * A page with one Undo has the move it took back, though that is on a later page, and a page with all three has each. So has
     * the page read down to the oldest Undo. A page of the moves alone has the Undo of each. Three take as many statements as
     * one, on either page.
     *
     * Edge cases:
     *
     * A page with no Undo has no entry that one took back, and a page of the Undos alone has no Undo of theirs.
     */
    val moves =
      (0 to 2).toList.map(minute => own(minute, HistoryAction.AssetsMoved, Some(snapshot("Anna")), List(s"Trip $minute")))
    val undos = moves.zipWithIndex.map {
      (move, n) =>
        testApp.txManager.withTransaction(
          testApp.DAO.libraryHistory
            .add(
              LibraryHistoryEntry(
                action = HistoryAction.ChangeUndone,
                undoesId = Some(move),
                createdAt = Some(start.plusMinutes(10 + n))))
            .persistedId)
    }

    def undoneIn(page: LibraryHistoryPage) = page.undone.map((id, entry) => id -> entry.detail.names)
    val named = moves.zipWithIndex.map((move, n) => move -> List(s"Trip $n")).toMap
    undoneIn(history.page(LibraryHistoryFilter(), limit = 1)) shouldBe named.filter(_._1 == moves.last)
    undoneIn(history.page(LibraryHistoryFilter(), limit = 3)) shouldBe named
    undoneIn(history.pageThrough(LibraryHistoryFilter(), undos.head)) shouldBe named

    val ofMoves = LibraryHistoryFilter(kinds = Set(HistoryKind.Moved))
    val ofUndos = LibraryHistoryFilter(kinds = Set(HistoryKind.Undos))
    undoneIn(history.page(ofMoves)) shouldBe empty
    history.page(ofMoves).undos.map((id, undo) => id -> undo.persistedId) shouldBe moves.zip(undos).toMap
    history.page(ofUndos).undos shouldBe empty

    testApp.txManager.asReadOnly {
      for (filter <- List(LibraryHistoryFilter(), ofMoves)) {
        val counts = for (limit <- List(1, 3)) yield StatementCall.during(history.page(filter, limit = limit)).count(_.isRun)
        counts.distinct should have size 1
      }
    }
  }
}
