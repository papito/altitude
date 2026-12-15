package altitude.core.unit

import altitude.test.Markup.plain
import org.scalatest.DoNotDiscover
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers.*

import altitude.core.RequestContext
import altitude.core.models.AssetWork
import altitude.core.models.ExternalFileCounts
import altitude.core.models.ExternalFileState
import altitude.core.models.ExternalFolder
import altitude.core.models.ExternalFolderOverview
import altitude.core.models.ExternalFolderStatus
import altitude.core.models.HoldInDetail
import altitude.core.models.HoldReason
import altitude.core.models.RemovalHold
import altitude.core.models.Repository
import altitude.core.models.WatchProblem

/** The dialog of an External folder as `htmx/external_folder_dialog` renders it, for what no scan of a test brings about */
@DoNotDiscover class ExternalFolderDialogTests extends AnyFunSuite {

  private val library = Repository(id = Some("library"), name = "Library", rootFolderId = "root", fileStoreType = "FS")

  /** What the dialog says of an External folder, on a Removal hold if there are `reasons` for one */
  private def dialog(
      reasons: List[HoldReason] = Nil,
      gone: Int = 0,
      changed: Int = 0,
      problem: Option[WatchProblem] = None,
      files: ExternalFileCounts = ExternalFileCounts(Map.empty)): String = RequestContext.repository.withValue(Some(library)) {
    val none = AssetWork(0, 0, 0, 0, 0)
    val hold = RemovalHold(assets = gone, otherFiles = 0, changed, copies = 0, firstGone = Nil, firstChanged = Nil, bound = "")
    plain(
      htmx.html
        .external_folder_dialog(
          ExternalFolderOverview(
            ExternalFolder(id = Some("archive"), folderId = "top", path = "/srv/photos", accountId = "admin"),
            name = "Archive",
            status = if (reasons.isEmpty) ExternalFolderStatus.Available else ExternalFolderStatus.OnHold,
            owner = "Ada",
            files = files,
            unreadable = Nil,
            hold = Option.when(reasons.nonEmpty)(HoldInDetail(hold, reasons, limit = 50, goneWork = none, changedWork = none)),
            watchProblem = problem
          ),
          scanInterval = 10
        )
        .body)
  }

  test("Each reason of a Removal hold has words that fit one file and several, gone or with another picture") {

    /**
     * Setup:
     *
     * The dialog of an External folder that is on hold for one reason at a time, over one file and over several.
     *
     * Assertions:
     *
     * A drive that may be away, and one that is mounted over the files, are named by their directory. Where the files may be more
     * yet, it says of how many others the scans do not know. Where no rule holds any more it says that the scans would not ask.
     *
     * Edge cases:
     *
     * Where the reason is not known it claims none: the files wait for the decision.
     */
    val (one, several) = ((1, 0), (0, 4))
    val words = List[(HoldReason, (Int, Int), String)](
      (HoldReason.VolumeAway("Card"), one, "What was in Card was on another drive, which was mounted there and may be away."),
      (
        HoldReason.VolumeOver("Card"),
        several,
        "Another drive is mounted at Card now. What was there before may still be there, hidden below it."),
      (
        HoldReason.MayBeMany(1),
        one,
        "1 more file has changed or is gone, and the scans do not know yet what became of it. With it that may be so much at " +
          "once that they ask before they remove any."),
      (
        HoldReason.MayBeMany(1200),
        several,
        "1,200 more files have changed or are gone, and the scans do not know yet what became of them. With them that may be so " +
          "much at once that they ask before they replace any."),
      (HoldReason.Undecided, one, "The scans would not ask about this one file any more, but what is on hold waits for you."),
      (HoldReason.Undecided, several, "The scans would not ask about so few files any more, but what is on hold waits for you."),
      (HoldReason.Unknown, one, "It waits for your decision."),
      (HoldReason.Unknown, several, "They wait for your decision.")
    )
    for ((reason, (gone, changed), text) <- words) withClue(s"$reason: ") {
      dialog(List(reason), gone, changed) should include(text)
    }
    for (count <- List(one, several))
      (dialog(List(HoldReason.Unknown), count._1, count._2) should not).include("The scans")
  }

  test("Where changes are not noticed as they happen the dialog says where, and why") {

    /**
     * Setup:
     *
     * The dialog of an External folder whose directory is watched, and of one that is not, or not all of it, for each reason.
     *
     * Assertions:
     *
     * Of the first nothing is said. Of each other one that the scan every 10 minutes alone notices what changes, in some of its
     * directories where the rest is watched, and why.
     */
    (dialog() should not).include("Noticed")
    val words = Map(
      WatchProblem.AtLimit ->
        "Noticed by the scan every 10 min only, as the system lets the server watch no more directories.",
      WatchProblem.Slow ->
        "Noticed by the scan every 10 min only for now, as it takes long to have all the directories watched.",
      WatchProblem.Other -> "Noticed by the scan every 10 min only, as the directory cannot be watched.",
      WatchProblem.PartlyAtLimit ->
        ("Noticed by the scan every 10 min only in some of its directories, as the system lets the server watch no more of " +
          "them."),
      WatchProblem.Partly ->
        "Noticed by the scan every 10 min only in some of its directories, as those cannot be watched."
    )
    words.keySet shouldBe WatchProblem.values.toSet
    for ((problem, text) <- words) withClue(s"$problem: ")(dialog(problem = Some(problem)) should include(text))
  }

  test("Of the files that are gone the dialog promises nothing that the next scans may not do") {

    /**
     * Setup:
     *
     * The dialog of an External folder that remembers 1 file that is gone, then 3, on no Removal hold, and of one that has 3 on
     * hold.
     *
     * Assertions:
     *
     * Off a hold it counts them as gone and says that the next scans decide what becomes of them, in words that fit one file and
     * several. On a hold it says that they are on hold.
     *
     * Edge cases:
     *
     * Off a hold it says neither that an asset is removed nor that the files go on hold: some of them may be no asset's, and the
     * next scans may hold them all.
     */
    def counted(gone: Int) = ExternalFileCounts(Map(ExternalFileState.Indexed -> 5, ExternalFileState.Gone -> gone))

    dialog(files = counted(1)) should include("1 gone: the next scans decide what becomes of it")
    dialog(files = counted(3)) should include("3 gone: the next scans decide what becomes of them")
    for (gone <- List(1, 3)) withClue(s"$gone gone: ") {
      val words = dialog(files = counted(gone))
      (words should not).include("removed")
      (words should not).include("on hold")
    }
    dialog(List(HoldReason.Unknown), gone = 3, files = counted(3)) should include("3 gone, on hold")
  }
}
