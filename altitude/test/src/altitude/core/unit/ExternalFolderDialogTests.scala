package altitude.core.unit

import altitude.test.Markup.plain
import java.time.LocalDateTime
import org.scalatest.DoNotDiscover
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers.*

import altitude.core.RequestContext
import altitude.core.models.AccountSnapshot
import altitude.core.models.AssetWork
import altitude.core.models.ExternalDeletion
import altitude.core.models.ExternalFileCounts
import altitude.core.models.ExternalFileState
import altitude.core.models.ExternalFolder
import altitude.core.models.ExternalFolderOverview
import altitude.core.models.ExternalFolderStatus
import altitude.core.models.ExternalHistoryCause
import altitude.core.models.ExternalHistoryCounts
import altitude.core.models.ExternalHistoryEntry
import altitude.core.models.ExternalHistoryFate
import altitude.core.models.ExternalHistoryFile
import altitude.core.models.ExternalHistoryFiles
import altitude.core.models.ExternalHistoryFileShown
import altitude.core.models.ExternalHistoryFilter
import altitude.core.models.ExternalHistoryKind
import altitude.core.models.ExternalHistoryPage
import altitude.core.models.ExternalHistoryReason
import altitude.core.models.ExternalHistoryShown
import altitude.core.models.ExternalRestore
import altitude.core.models.HoldInDetail
import altitude.core.models.HoldReason
import altitude.core.models.RecoveryWindow
import altitude.core.models.RemovalHold
import altitude.core.models.Repository
import altitude.core.models.WatchProblem
import altitude.core.models.WindowOpen
import altitude.core.routes.web.partial.ExternalFolderController.HistoryFolder
import altitude.core.routes.web.partial.ExternalFolderController.HistoryState
import altitude.core.routes.web.partial.ExternalFolderController.Restored
import altitude.core.service.scan.ExternalReturns
import altitude.core.service.scan.Losses
import altitude.core.util.Util

/**
 * The dialog of an External folder as `htmx/external_folder_dialog` renders it, and the External folder history as
 * `htmx/external_history` and `htmx/external_history_files` do, for what no scan of a test brings about
 */
@DoNotDiscover class ExternalFolderDialogTests extends AnyFunSuite {

  private val library = Repository(id = Some("library"), name = "Library", rootFolderId = "root", fileStoreType = "FS")

  /** What the dialog says of an External folder, on a Removal hold if there are `reasons` for one */
  private def dialog(
      reasons: List[HoldReason] = Nil,
      gone: Int = 0,
      changed: Int = 0,
      problem: Option[WatchProblem] = None,
      files: ExternalFileCounts = ExternalFileCounts(Map.empty),
      window: RecoveryWindow = RecoveryWindow(30)): String = RequestContext.repository.withValue(Some(library)) {
    val none = AssetWork(0, 0, 0, 0, 0)
    val hold = RemovalHold(assets = gone, otherFiles = 0, changed, copies = 0, firstGone = Nil, firstChanged = Nil, bound = "")
    plain(
      htmx.html
        .external_folder_dialog(
          ExternalFolderOverview(
            ExternalFolder(id = Some("archive"), folderId = "top", path = "/srv/photos", accountId = "admin"),
            name = "Archive",
            status = if (reasons.isEmpty) ExternalFolderStatus.Available else ExternalFolderStatus.OnHold,
            files = files,
            unreadable = Nil,
            hold = Option.when(reasons.nonEmpty)(HoldInDetail(hold, reasons, limit = 50, changedWork = none)),
            window = window,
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
     * yet, it says of how many others the status is unknown. Where no rule holds any more it says that the files no longer meet
     * the threshold for confirmation.
     *
     * Edge cases:
     *
     * Where the reason is not known it claims none: the files wait for the decision.
     */
    val (one, several) = ((1, 0), (0, 4))
    val words = List[(HoldReason, (Int, Int), String)](
      (HoldReason.VolumeAway("Card"), one, "The files in Card were on a different drive that may be disconnected."),
      (HoldReason.VolumeOver("Card"), several, "Another drive is now mounted at Card."),
      (
        HoldReason.MayBeMany(1),
        one,
        "1 additional file has changed or is missing. Its status is still unknown. Including this file may bring the total to " +
          "the limit that requires your confirmation."),
      (
        HoldReason.MayBeMany(1200),
        several,
        "1,200 additional files have changed or are missing. Their status is still unknown. Including these files may bring " +
          "the total to the limit that requires your confirmation."),
      (
        HoldReason.Undecided,
        one,
        "This file no longer meets the threshold for confirmation, but it remains on hold until you decide."),
      (
        HoldReason.Undecided,
        several,
        "These files no longer meet the threshold for confirmation, but they remain on hold until you decide."),
      (HoldReason.Unknown, one, "Your confirmation is required."),
      (HoldReason.Unknown, several, "Your confirmation is required.")
    )
    for ((reason, (gone, changed), text) <- words) withClue(s"$reason: ") {
      dialog(List(reason), gone, changed) should include(text)
    }
    for (count <- List(one, several))
      (dialog(List(HoldReason.Unknown), count._1, count._2) should not).include("threshold")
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
    (dialog() should not).include("for changes every")
    val words = Map(
      WatchProblem.AtLimit ->
        "The system’s directory monitoring limit has been reached. Altitude will check for changes every 10 min.",
      WatchProblem.Slow ->
        "Altitude is still setting up directory monitoring. Until then, it will check for changes every 10 min.",
      WatchProblem.Other -> "This directory cannot be monitored continuously. Altitude will check for changes every 10 min.",
      WatchProblem.PartlyAtLimit ->
        ("The system’s directory monitoring limit has been reached. Altitude will check the remaining directories for " +
          "changes every 10 min."),
      WatchProblem.Partly ->
        "Some directories cannot be monitored continuously. Altitude will check them for changes every 10 min."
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
     * Off a hold it counts them as missing but recoverable for as many days as the Recovery window has, in the same words for
     * one file and several. On a hold it says that they are on hold.
     *
     * Edge cases:
     *
     * Off a hold it says neither that an asset is removed nor that the files go on hold: some of them may be no asset's, and the
     * next scans may hold them all.
     */
    def counted(gone: Int) = ExternalFileCounts(Map(ExternalFileState.Indexed -> 5, ExternalFileState.Gone -> gone))

    dialog(files = counted(1)) should include("1 missing, recoverable for another 30 days")
    dialog(files = counted(3), window = RecoveryWindow(45)) should include("3 missing, recoverable for another 45 days")
    for (gone <- List(1, 3)) withClue(s"$gone gone: ") {
      val words = dialog(files = counted(gone))
      (words should not).include("removed")
      (words should not).include("on hold")
    }
    dialog(List(HoldReason.Unknown), gone = 3, files = counted(3)) should include("3 missing, on hold")
  }

  // -- Its history ---------------------------------------------------------------------------------------------------------------

  private val Kind = ExternalHistoryKind
  private val Fate = ExternalHistoryFate
  private val ada = AccountSnapshot("ada", "Ada", "ada", "ada@example.com")
  private val bob = AccountSnapshot("bob", "Bob", "bob", "bob@example.com")
  private val day = LocalDateTime.of(2026, 12, 1, 10, 0)

  private def why(cause: Product): Option[ExternalHistoryReason] = Some(ExternalHistoryReason.of(cause))

  private def entryOf(
      kind: ExternalHistoryKind,
      actor: Option[AccountSnapshot] = None,
      reason: Option[ExternalHistoryReason] = None,
      assets: Option[Int] = None): ExternalHistoryEntry =
    ExternalHistoryEntry(
      Some(s"entry-${kind.dbValue}"),
      "archive",
      "Archive",
      "/srv/photos",
      kind,
      actor,
      reason,
      assets,
      Some(day))

  /** The External folder "Archive" as it opens its History dialog */
  private val archiveFolder = HistoryFolder("archive", "top", "Archive")

  /** The markup of the history of the one entry, which lists files of these reasons */
  private def historyOf(entry: ExternalHistoryEntry, files: Map[Option[String], Int] = Map.empty): String =
    RequestContext.repository.withValue(Some(library)) {
      val shown = ExternalHistoryShown(entry, ExternalHistoryCounts(files), deletion = None)
      htmx.html.external_history(ExternalHistoryPage(List(shown), next = None), HistoryState.of(Some(archiveFolder))).body
    }

  /** What a reader sees, where a path or a name in bold may come before a colon */
  private def read(html: String): String = plain(html).replace(" :", ":")

  test("Each kind of entry of the history says what changed, who did it and why, and a reason it has no words for as stored") {

    /**
     * Setup:
     *
     * The history of an External folder with one entry at a time: of each kind, by an Admin or by no one, with reasons of the
     * codes that its writers store, and files of the reasons that they list; then with reasons that the code does not know.
     *
     * Assertions:
     *
     * Each kind says what changed in words, with how many files or assets, in words that fit one and several. An Admin's entry
     * names the Admin, the daily purge's says so, and any other is a scan's. Each reason is a sentence, a change of several
     * reasons one for each, and a reason that names a directory, a path or an account names it.
     *
     * Edge cases:
     *
     * A Removal hold of no reason that the code could tell says none. A code that the page has no words for, and a known code
     * whose parameters are not there, as after a case was renamed, are shown as stored, with their parameters, and the rest of
     * the entry as for any other.
     */
    val cases = List[(ExternalHistoryEntry, Map[Option[String], Int], List[String])](
      (
        entryOf(Kind.Removed),
        Map(Some("Missed") -> 3),
        List("Removed 3 assets because their original files were missing.", "by a scan")),
      (entryOf(Kind.Removed), Map(None -> 1), List("Removed 1 asset because its original file was missing.")),
      (
        entryOf(Kind.RemovedGone, Some(ada), why(ExternalHistoryCause.HoldDecided(endedHold = true, provedPath = true))),
        Map(None -> 4, Some("Unread") -> 1),
        List(
          "Removed 4 assets that were on hold. 1 file stayed on hold.",
          "by Ada",
          "This ended the Removal hold and confirmed the new path.")),
      (
        entryOf(Kind.HoldBegun, reason = ExternalHistoryReason.ofAll(List(HoldReason.AtLimit(2), HoldReason.VolumeAway("Card")))),
        Map.empty,
        List(
          "Removal hold started.",
          "The number of missing files reached or exceeded the removal limit, including 2 files removed in the previous 24 " +
            "hours. The files in Card were stored on another drive that may have been disconnected."
        )),
      (entryOf(Kind.HoldEnded), Map.empty, List("The Removal hold ended because all missing files were found.")),
      (
        entryOf(Kind.ChangesAccepted, Some(ada), why(ExternalHistoryCause.HoldDecided(endedHold = true, provedPath = false))),
        Map(None -> 2),
        List("Accepted changes to 2 files.", "This ended the Removal hold.")),
      (
        entryOf(Kind.PathEdited, Some(ada), why(ExternalHistoryCause.MovedFrom("/srv/old"))),
        Map.empty,
        List("Path changed to /srv/photos.", "Previously at /srv/old.")),
      (entryOf(Kind.PathProven), Map.empty, List("A scan confirmed that the new path contains all original files.")),
      (
        entryOf(Kind.Paused, Some(ada), why(ExternalHistoryCause.OwnerDeactivated(bob))),
        Map.empty,
        List("Paused.", "by Ada", "The owner’s account (Bob) was deactivated.")),
      (
        entryOf(Kind.Paused, reason = why(ExternalHistoryCause.OwnerDemoted(bob))),
        Map.empty,
        List("Its owner, Bob, was no longer an Admin.")),
      (entryOf(Kind.Resumed, Some(ada)), Map.empty, List("Resumed.", "by Ada")),
      (
        entryOf(Kind.Unavailable, reason = why(ExternalHistoryCause.Problem("the path does not exist"))),
        Map.empty,
        List("Unavailable.", "The path does not exist.")),
      (entryOf(Kind.Available), Map.empty, List("Available again.")),
      (
        entryOf(Kind.Deleted, Some(ada), assets = Some(12)),
        Map.empty,
        List("Deleted the folder and removed 12 assets from the Library.")),
      (entryOf(Kind.Deleted, Some(ada), assets = Some(0)), Map.empty, List("Deleted the folder. It had no assets.")),
      (
        entryOf(Kind.Restored, Some(ada), assets = Some(10)),
        Map(Some("ContentTaken") -> 2),
        List(
          "Restored the folder and 10 assets. 2 additional assets remained recoverable because other assets had identical " +
            "content.")),
      (
        entryOf(Kind.Restored, Some(ada), assets = Some(0)),
        Map(Some("ContentTaken") -> 1),
        List(
          "Restored the folder with no assets. 1 additional asset remained recoverable because another asset had identical " +
            "content.")),
      (
        entryOf(Kind.PurgedNow, Some(ada), Some(ExternalHistoryReason("Entry", ujson.Obj("entry_id" -> "removal")))),
        Map(None -> 3),
        List("Manually purged 3 assets.", "Remaining recoverable assets from an earlier entry.")),
      (
        entryOf(Kind.PurgedNow, Some(ada), Some(ExternalHistoryReason("Deleted"))),
        Map(None -> 1),
        List("Manually purged 1 asset.", "The deleted External folder was purged with them, so it can no longer be restored.")),
      (
        entryOf(Kind.Returned),
        Map(Some("ByContent") -> 2, Some("ByPicture") -> 1, Some("ContentTaken") -> 1),
        List(
          "Found 3 missing files and recovered their assets. 1 additional file was found, but its asset could not be " +
            "recovered.")),
      (entryOf(Kind.Returned), Map(Some("ByContent") -> 1), List("Found 1 missing file and recovered its asset.")),
      (entryOf(Kind.Returned), Map(Some("Several") -> 2), List("Found 2 missing files. No assets were recovered.")),
      (entryOf(Kind.WindowEnded), Map(None -> 1), List("Purged 1 asset at the end of its Recovery window.", "by the daily purge"))
    )
    cases.map(_._1.kind).toSet shouldBe ExternalHistoryKind.values.toSet
    for ((entry, files, words) <- cases; text <- words)
      withClue(s"${entry.kind}: ")(read(historyOf(entry, files)) should include(text))

    val holds = List[(HoldReason, String)](
      (HoldReason.AtLimit(0), "The number of missing files reached or exceeded the removal limit."),
      (
        HoldReason.MostFiles(3),
        "More than half of the files went missing, including 3 files removed in the previous 24 hours."),
      (
        HoldReason.MostOriginals(1),
        "More than half of the original asset files went missing, including 1 asset removed in the previous 24 hours."),
      (HoldReason.PathUnproven, "The new directory was missing previously indexed files. The path may have been incorrect."),
      (HoldReason.VolumeOver("Card"), "Another drive was mounted at Card, possibly hiding the original files."),
      (HoldReason.InDoubt, "These files may still have been there, under other names or in folders that could not be read."),
      (
        HoldReason.MayBeMany(1),
        "1 additional file had changed or was missing. Its status was unknown, and including it could have triggered the " +
          "confirmation requirement."),
      (
        HoldReason.MayBeMany(1200),
        "1,200 additional files had changed or were missing. Their status was unknown, and including them could have " +
          "triggered the confirmation requirement."),
      (
        HoldReason.Undecided,
        "Confirmation was no longer required under the rules, but the changes remained on hold until an Admin decided.")
    )
    for ((reason, text) <- holds) withClue(s"$reason: ") {
      read(historyOf(entryOf(Kind.HoldBegun, reason = why(reason)))) should include(text)
    }
    (historyOf(entryOf(Kind.HoldBegun, reason = why(HoldReason.Unknown))) should not).include("""class="why"""")

    val renamed = entryOf(Kind.RemovedGone, Some(ada), Some(ExternalHistoryReason("RenamedSince", ujson.Obj("old_field" -> 3))))
    for (text <- List("Removed 1 asset that was on hold.", "by Ada", "RenamedSince (old_field: 3)"))
      read(historyOf(renamed, Map(None -> 1))) should include(text)
    val unread = ExternalHistoryReason("Vanished", ujson.Obj("since" -> "yesterday"))
    val stripped = ExternalHistoryReason(
      "VolumeAway",
      ujson.Obj(ExternalHistoryReason.ALSO -> ujson.Arr(ujson.Obj("code" -> unread.code, "params" -> unread.params))))
    read(historyOf(entryOf(Kind.HoldBegun, reason = Some(stripped)))) should include("VolumeAway Vanished (since: yesterday)")
  }

  /** The markup of a page of the entry's files, each by its path with its asset, its reason and what became of it */
  private def filesOf(
      entry: ExternalHistoryEntry,
      files: List[(String, Option[ExternalHistoryReason], ExternalHistoryFate)],
      isFirst: Boolean = true,
      hasNext: Boolean = false): String = RequestContext.repository.withValue(Some(library)) {
    val shown = files.map {
      (path, reason, fate) =>
        val assetId = Option.when(fate != Fate.NoAsset)(s"asset-$path")
        ExternalHistoryFileShown(
          ExternalHistoryFile(Some(s"file-$path"), entry.persistedId, path, assetId, reason, Some(day)),
          fate)
    }
    val next = Option.when(hasNext)(ExternalHistoryFiles.After("z.png", "file-z.png"))
    htmx.html.external_history_files(ExternalHistoryFiles(entry, shown, next), isFirst).body
  }

  /** What the page says of the file at the path, as it is read */
  private def fileIn(markup: String, path: String): String =
    read(markup.split("<li").find(_.contains(s"""<span class="path">$path</span>""")).getOrElse(fail(s"No $path in $markup")))

  test("Each file of an entry says what became of it since and why, and a Recoverable asset's offers Purge now") {

    /**
     * Setup:
     *
     * A page of the files of a scan's removal, each of which became something else since: no asset's, in the Library, come back,
     * removed again, purged now or at the end of its window, purged, recoverable, or past the end of its window for each thing
     * that can still bring it back. Then the files of a scan's returns, of an Admin's removal and of a Restore, each of a reason
     * that their writers store.
     *
     * Assertions:
     *
     * Each says what became of it in words. A Recoverable asset says until when it can come back, and one past its window when
     * the window ended and what can still bring it back; both have a Purge now of their own asset, and the first page has one of
     * all that the entry keeps. Each reason is a sentence, and one that names the asset that has a content links to it.
     *
     * Edge cases:
     *
     * A later page has no Purge now of the whole entry, nor does a first page of an entry of a kind that keeps nothing
     * recoverable, while the first page of a removal whose files are not all read has one though none of its own is recoverable.
     */
    val removal = entryOf(Kind.Removed)
    val later = entryOf(Kind.Returned)
    val ended = day.minusDays(1)
    val held = WindowOpen.values.toList.map(Some(_)) :+ None
    val fates = List[(String, ExternalHistoryFate, String)](
      ("a.png", Fate.NoAsset, "No asset"),
      ("b.png", Fate.InLibrary, "In the Library"),
      ("c.png", Fate.CameBack(later), "Recovered"),
      ("d.png", Fate.Removed(later), "Removed again"),
      ("e.png", Fate.PurgedNow(later), "Manually purged"),
      ("f.png", Fate.WindowEnded(later), "Automatically purged"),
      ("g.png", Fate.Purged, "Purged"),
      ("h.png", Fate.Recoverable(day.plusDays(30)), "Recoverable until")
    ) ++ held.zipWithIndex.map((heldBy, n) => (s"held$n.png", Fate.HeldOpen(ended, heldBy), "Still recoverable"))
    val markup = filesOf(removal, fates.map((path, fate, _) => (path, why(ExternalHistoryCause.Missed(day)), fate)))
    for ((path, _, words) <- fates) withClue(s"$path: ")(fileIn(markup, path) should include(words))
    fileIn(markup, "a.png") should include("Scans could no longer find this file from")
    val heldWords = Map[Option[WindowOpen], String](
      Some(WindowOpen.Paused) -> "Scanning is paused. Altitude will check again when scanning resumes.",
      Some(WindowOpen.Unavailable) -> "The directory is inaccessible. Its drive may be disconnected.",
      Some(WindowOpen.OnHold) -> "The External folder is on a Removal hold awaiting your decision.",
      Some(WindowOpen.PathUnproven) -> "Altitude has not yet verified the new path.",
      Some(WindowOpen.NotWalkedSince) -> "The next scan will check whether the asset can still be recovered.",
      Some(WindowOpen.VolumeAway) -> "The drive containing the original file is disconnected.",
      Some(WindowOpen.InClosedDirectory) -> "Altitude cannot read a directory that may contain the original file.",
      Some(WindowOpen.ToBeReadAgain) -> "Altitude will retry reading a possible matching file.",
      Some(WindowOpen.Unread) -> "Altitude has not yet read a new file that may match this asset.",
      None -> "The asset will be permanently deleted during the next daily purge."
    )
    heldWords.keySet shouldBe held.toSet
    for ((heldBy, n) <- held.zipWithIndex) withClue(s"$heldBy: ") {
      fileIn(markup, s"held$n.png") should include(s"The Recovery window ended on")
      fileIn(markup, s"held$n.png") should include(heldWords(heldBy))
    }
    for ((path, fate, _) <- fates) withClue(s"$path: ") {
      val purgeNow = s"""&quot;assetId&quot;:&quot;asset-$path&quot;"""
      if (fate.isRecoverable) markup should include(purgeNow) else (markup should not).include(purgeNow)
    }
    markup should include("""class="purge-all"""")
    (filesOf(removal, fates.map((path, fate, _) => (path, None, fate)), isFirst = false) should not).include("purge-all")
    filesOf(removal, List(("a.png", None, Fate.Purged)), hasNext = true) should include("purge-all")
    (filesOf(entryOf(Kind.PurgedNow), List(("a.png", None, Fate.Purged)), hasNext = true) should not).include("purge-all")

    val Why = ExternalReturns.Why
    val reasons = List[(ExternalHistoryEntry, Option[ExternalHistoryReason], String)](
      (later, Some(ExternalHistoryReason("ByContent")), "Altitude recovered the asset by matching the file’s content."),
      (later, Some(ExternalHistoryReason("ByPicture")), "Altitude recovered the asset by matching the file’s name and image."),
      (
        later,
        why(Why.Several(List("x", "y"))),
        "This file matches 2 Recoverable assets by content or by filename and image. Altitude could not determine which asset " +
          "to recover."),
      (
        later,
        why(Why.ContentTaken("asset", "holder", isNewContent = false)),
        "Another asset (opens in a new tab) already had the original file’s content, so Altitude could not recover this asset."),
      (
        later,
        why(Why.ContentTaken("asset", "holder", isNewContent = true)),
        "Another asset (opens in a new tab) already matched the file’s current content, so Altitude could not recover this " +
          "asset."),
      (
        later,
        why(Why.ImportedMeanwhile("asset", Some("holder"))),
        "The file’s content had already been imported as another asset (opens in a new tab)."),
      (later, why(Why.ImportedMeanwhile("asset", None)), "The file’s content had already been imported."),
      (
        later,
        why(Why.NoLongerRecoverable("asset")),
        "The asset had already been recovered from another file or permanently deleted."),
      (
        entryOf(Kind.Restored),
        why(Why.ContentTaken("asset", "holder", isNewContent = false)),
        "The asset remains recoverable because another asset (opens in a new tab) has identical content."),
      (
        entryOf(Kind.RemovedGone),
        why(Losses.Kept.Untold),
        "The file stayed on hold because Altitude could not verify it. The file or a parent directory may have been unreadable " +
          "or a symbolic link, or the file may have been empty."),
      (
        entryOf(Kind.RemovedGone),
        why(Losses.Kept.Found("x/b.png")),
        "The file stayed on hold because Altitude found matching content at x/b.png but could not associate it with this asset."),
      (
        entryOf(Kind.RemovedGone),
        why(Losses.Kept.Unread("b.png")),
        "The file stayed on hold because Altitude had not yet read a possible match at b.png."),
      (
        entryOf(Kind.RemovedGone),
        why(Losses.Kept.Closed("x")),
        "The file stayed on hold because it may have moved to an unreadable directory at x.")
    )
    for ((entry, reason, words) <- reasons) withClue(s"${entry.kind} ${reason.map(_.code)}: ") {
      fileIn(filesOf(entry, List(("a.png", reason, Fate.InLibrary))), "a.png") should include(words)
    }
    filesOf(later, List(("a.png", why(Why.ContentTaken("asset", "holder", isNewContent = false)), Fate.InLibrary))) should
      include("""href="/r/library/asset/holder"""")
  }

  test("The Library's history names each entry's External folder, and offers a deleted one back while it can be restored") {

    /**
     * Setup:
     *
     * The entry of the deletion of the External folder "Archive" at /srv/photos, by an Admin, with its two assets: in the
     * Library's history, whose Recovery window runs, has ended, or was purged now; and in the External folder's own history. Then
     * the History dialog as a Restore answers it: of an External folder that brought no asset back and is paused, and of one that
     * brought one back and left two Recoverable assets whose contents other assets have.
     *
     * Assertions:
     *
     * The Library's entry names the External folder, its path, that it is deleted, when and by whom, then what changed, and the
     * entry of a live External folder does not say it is deleted. While its window runs the deletion's entry says until when,
     * offers its Restore and its Purge now, which ask for the confirmations of the deleted External folder, and lists its files.
     * Once its window has ended it says so, and offers nothing. Purged now, it says neither. Each Restore's outcome counts the
     * assets that came back, says whether a scan follows, and lists the files of those that stay, in the order of their paths,
     * and the snackbar says the same counts.
     *
     * Edge cases:
     *
     * The External folder's own history says until when and offers the same Restore and Purge now, without naming the External
     * folder or saying it is deleted: they go by where the deletion stands, not by the scope. A Restore that brought no asset
     * back gives no count in its outcome, while its snackbar says "no assets", as its entry does.
     */
    val now = Util.utcNow.toLocalDateTime
    def deletion(until: LocalDateTime, isPurged: Boolean = false, of: Option[String] = None): String =
      RequestContext.repository.withValue(Some(library)) {
        val entry = entryOf(Kind.Deleted, Some(ada), assets = Some(2))
        val deletion = Some(ExternalDeletion(until, isPurged))
        val shown = ExternalHistoryShown(entry, ExternalHistoryCounts(Map.empty), deletion, isFolderDeleted = true)
        htmx.html
          .external_history(
            ExternalHistoryPage(List(shown), next = None),
            HistoryState(Some(archiveFolder), ExternalHistoryFilter.all(of)))
          .body
      }
    def confirmations(html: String) = """data-app-confirm-url="([^"]+)"""".r.findAllMatchIn(html).map(_.group(1)).toList

    val open = deletion(now.plusDays(10))
    val deletedTag = """<span class="tag">Deleted</span>"""
    open should include(deletedTag)
    read(open) should include("Archive /srv/photos Deleted")
    read(open) should include("by Ada Deleted the folder and removed 2 assets from the Library.")
    val live = RequestContext.repository.withValue(Some(library)) {
      val shown = ExternalHistoryShown(entryOf(Kind.Paused, Some(ada)), ExternalHistoryCounts(Map.empty), deletion = None)
      htmx.html.external_history(ExternalHistoryPage(List(shown), next = None), HistoryState.of(None)).body
    }
    read(live) should include("Archive /srv/photos")
    (live should not).include(deletedTag)
    read(open) should include("It can be restored until")
    confirmations(open) shouldBe
      List("/htmx/external-folders/r/library/dialogs/restore", "/htmx/external-folders/r/library/dialogs/purge-now")
    read(open) should include("Its files")

    val ofFolder = deletion(now.plusDays(10), of = Some("archive"))
    read(ofFolder) should include("It can be restored until")
    (read(ofFolder) should not).include("/srv/photos")
    (ofFolder should not).include(deletedTag)
    confirmations(ofFolder) shouldBe confirmations(open)

    val ended = deletion(now.minusDays(1))
    read(ended) should include("Its Recovery window ended on")
    confirmations(ended) shouldBe empty
    (read(ended) should not).include("Its files")

    val purged = deletion(now.plusDays(10), isPurged = true)
    (read(purged) should not).include("restored")
    confirmations(purged) shouldBe empty

    def outcomeOf(restored: Restored): String = RequestContext.repository.withValue(Some(library)) {
      val inAll = HistoryState(Some(archiveFolder), ExternalHistoryFilter.all(None))
      read(htmx.html.external_history_dialog(ExternalHistoryPage(Nil, next = None), inAll, restored = Some(restored)).body)
    }
    val none = Restored("Archive", ExternalRestore(Set.empty, Map.empty), isPaused = true)
    outcomeOf(none) should include("Archive has been restored. Scanning remains paused. Resume scanning to check for changes.")
    none.message shouldBe "Archive restored, with no assets"

    val some = Restored(
      "Archive",
      ExternalRestore(Set("a"), Map("c" -> "holder", "b" -> "holder"), Map("c" -> "x/c.png", "b" -> "b.png")),
      isPaused = false)
    val words = outcomeOf(some)
    words should include(
      "Archive and its 1 asset have been restored. A scan will check for changes made to the directory since it was deleted.")
    words should include(
      "2 additional assets could not be restored because other assets in the Library have identical content. Each will be " +
        "restored automatically if the duplicate is removed before its Recovery window expires.")
    words.indexOf("b.png") should be < words.indexOf("x/c.png")
    some.message shouldBe "Archive restored, with 1 asset: 2 additional assets remain recoverable"
  }
}
