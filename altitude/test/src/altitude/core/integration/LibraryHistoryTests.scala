package altitude.core.integration

import java.sql.SQLException
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Altitude
import altitude.core.RequestContext
import altitude.core.models.AccountSnapshot
import altitude.core.models.Album
import altitude.core.models.HistoryAction
import altitude.core.models.HistoryChange
import altitude.core.models.HistoryDetail
import altitude.core.models.HistoryProperty
import altitude.core.models.HistoryValues
import altitude.core.models.LibraryHistoryEntry
import altitude.core.util.Query

/** The Library history: which changes write an entry, and what it says */
@DoNotDiscover class LibraryHistoryTests(override val testApp: Altitude) extends IntegrationTestCore {

  private def history = testApp.service.libraryHistory

  /** The entries of the context repository, in no order */
  private def entries: List[LibraryHistoryEntry] =
    testApp.txManager.asReadOnly(testApp.DAO.libraryHistory.query(new Query()).records)

  /** What `f` returned, or threw, and the entries that it added to the context repository's history */
  private def recordedBy[T](f: => T): (Either[Throwable, T], List[LibraryHistoryEntry]) = {
    val before = entries.map(_.persistedId).toSet
    val result = scala.util.Try(f).toEither
    (result, entries.filterNot(entry => before.contains(entry.persistedId)))
  }

  /** Adds an album with the name, as a recorded action */
  private def addAlbum(name: String): Album =
    history.recording[Album] {
      album => Some(LibraryHistoryEntry(action = HistoryAction.AlbumAdded, detail = HistoryDetail(names = List(album.name))))
    }(testApp.service.album.add(name))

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
      ("fails", () => history.recording[Album](_ => whole) { addAlbum("fails"); throw failure }, false, Nil),
      ("fails as described", () => history.recording[Album](_ => throw failure)(addAlbum("fails as described")), false, Nil),
      ("changes nothing", () => history.recording[Album](_ => None)(addAlbum("changes nothing")), true, Nil),
      ("has a step", () => history.recording[Album](_ => whole)(addAlbum("has a step")), true, List(HistoryAction.AssetsMoved)),
      (
        "goes on after a failed step",
        () =>
          history.recording[Album](_ => whole) {
            intercept[IllegalStateException](history.recording[Unit](_ => whole)(throw failure))
            addAlbum("goes on after a failed step")
          },
        true,
        List(HistoryAction.AssetsMoved))
    )

    for ((name, action, succeeds, expected) <- actions) withClue(s"$name: ") {
      val (result, written) = recordedBy(action())

      result.isRight shouldBe succeeds
      result.left.foreach(_.getMessage shouldBe failure.getMessage)
      testApp.service.album.getAll.exists(_.name == name) shouldBe succeeds
      written.map(_.action) shouldBe expected

      val (_, next) = recordedBy(addAlbum(s"after $name"))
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
        addAlbum("rolled back")
        throw new IllegalStateException("The transaction fails")
      })

      failed.isLeft shouldBe true
      none shouldBe empty
      RequestContext.libraryHistoryEntryId.value shouldBe None

      val (idWhileOpen, written) = recordedBy(testApp.txManager.withTransaction {
        addAlbum("committed")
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
    val (_, written) = recordedBy(addAlbum("kept"))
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
