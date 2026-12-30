package altitude.core.integration

import org.scalatest.matchers.should.Matchers.*

import altitude.core.RequestContext
import altitude.core.models.Asset
import altitude.core.models.HistoryAction
import altitude.core.models.LibraryChange
import altitude.core.models.LibraryHistoryEntry
import altitude.core.service.UndoService

/** What the suites about Stacks share: how a test reads one, and the proof, after each test, that every Stack holds */
trait Stacks extends IntegrationTestCore {

  protected def ids(assets: Asset*): Set[String] = assets.map(_.persistedId).toSet

  /** Stacks the assets, the first of them the primary */
  protected def stacked(assets: Asset*): Unit = testApp.service.stack.stack(assets.map(_.persistedId).toList): Unit

  /** The asset as it is stored now, in the Trash or not, a Recoverable one too */
  protected def now(asset: Asset): Asset =
    testApp.txManager.asReadOnly(testApp.DAO.asset.getIncludingRecoverable(asset.persistedId))

  /** The primary that the asset names now */
  protected def primaryOf(asset: Asset): Option[String] = now(asset).stackPrimaryId

  /** The Stack that the asset is in, the primary first; none for an asset in none */
  protected def stackWith(asset: Asset): List[String] = testApp.service.stack.stackOf(now(asset)).fold(Nil)(_.assetIds)

  /** The ID of the Undo of a change, which is remembered under an entry of its own that says nothing of the change */
  protected def remembered(change: LibraryChange, undos: UndoService = testApp.service.undo): Option[String] = {
    val entry = LibraryHistoryEntry(action = HistoryAction.AssetsMoved)
    undos.remember(change, testApp.txManager.withTransaction(testApp.DAO.libraryHistory.add(entry)).id)
  }

  /**
   * Every live asset that names a primary is beside it: the primary is live, in the same folder and the same Triage state, and
   * names none. Were one not so, a page would leave the asset out and show nothing in its place. No constraint of the database
   * says it.
   */
  protected def requireStacksHold(): Unit = {
    val lost = testApp.txManager.asReadOnly {
      query(
        """SELECT hidden.id
          |  FROM asset hidden
          |       LEFT JOIN asset shown ON shown.id = hidden.stack_primary_id AND shown.repository_id = hidden.repository_id
          |                            AND shown.is_recycled = FALSE AND shown.stack_primary_id IS NULL
          |                            AND COALESCE(shown.folder_id, '') = COALESCE(hidden.folder_id, '')
          |                            AND shown.is_triaged = hidden.is_triaged
          | WHERE hidden.repository_id = ? AND hidden.stack_primary_id IS NOT NULL AND hidden.is_recycled = FALSE
          |   AND shown.id IS NULL""".stripMargin,
        RequestContext.getRepository.persistedId
      )
    }
    withClue("Assets hidden with no primary beside them: ")(lost shouldBe empty)
  }

  override def afterEach(): Unit =
    try if (RequestContext.repository.value.isDefined) requireStacksHold()
    finally super.afterEach()
}
