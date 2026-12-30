package altitude.core.integration

import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Altitude
import altitude.core.models.HistoryAction
import altitude.core.models.LibraryHistoryEntry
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
}
