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
 * The dialog of an External folder as `htmx/external_folder_dialog` renders it, its delete dialog, and the External folder
 * history as `htmx/external_history` and `htmx/external_history_files` do, for what no scan of a test brings about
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
            owner = "Ada",
            files = files,
            unreadable = Nil,
            hold = Option.when(reasons.nonEmpty)(HoldInDetail(hold, reasons, limit = 50, goneWork = none, changedWork = none)),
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
     * Off a hold it counts them as gone and says that the next scans decide what becomes of them, and that an asset they remove
     * can come back for as many days as the Recovery window has, in words that fit one file and several. On a hold it says that
     * they are on hold.
     *
     * Edge cases:
     *
     * Off a hold it says neither that an asset is removed nor that the files go on hold: some of them may be no asset's, and the
     * next scans may hold them all.
     */
    def counted(gone: Int) = ExternalFileCounts(Map(ExternalFileState.Indexed -> 5, ExternalFileState.Gone -> gone))

    dialog(files = counted(1)) should include(
      "1 gone: the next scans decide what becomes of it. An asset they remove can come back for 30 days.")
    dialog(files = counted(3), window = RecoveryWindow(45)) should include(
      "3 gone: the next scans decide what becomes of them. Assets they remove can come back for 45 days.")
    for (gone <- List(1, 3)) withClue(s"$gone gone: ") {
      val words = dialog(files = counted(gone))
      (words should not).include("removed")
      (words should not).include("on hold")
    }
    dialog(List(HoldReason.Unknown), gone = 3, files = counted(3)) should include("3 gone, on hold")
  }

  test("The delete dialog of the Library's last External folder says where to restore it from, and that of any other does not") {

    /**
     * Setup:
     *
     * The delete dialog of the External folder "Archive", with no assets and with 3, as the Library's last External folder and
     * beside another.
     *
     * Assertions:
     *
     * As the last one it says, after its lines on the External folder history, that it is restored or purged now from the History
     * of another External folder, which can be added at any path. Beside another it says nothing of the kind.
     */
    val last = "It is the Library's last External folder: to restore it or purge it now, open the History of another External " +
      "folder, which you can add at any path."
    def deleteDialog(assets: Int, isLast: Boolean): String = RequestContext.repository.withValue(Some(library)) {
      plain(
        htmx.html
          .delete_external_folder_dialog(
            ExternalFolder(id = Some("archive"), folderId = "top", path = "/srv/photos", accountId = "admin"),
            name = "Archive",
            work = AssetWork(assets, 0, 0, 0, 0),
            window = RecoveryWindow(30),
            isLast = isLast
          )
          .body)
    }
    for (assets <- List(0, 3); isLast <- List(true, false)) withClue(s"$assets assets, last: $isLast: ") {
      val words = deleteDialog(assets, isLast)
      if isLast then
        words should include(last)
        words.indexOf(last) should be > words.indexOf("Purge it now in the External folder history")
      else (words should not).include("last External folder")
    }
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
      htmx.html.external_history(ExternalHistoryPage(List(shown), next = None), HistoryState.of(archiveFolder)).body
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
      (entryOf(Kind.Removed), Map(Some("Missed") -> 3), List("Removed the assets of 3 files that were gone.", "by a scan")),
      (entryOf(Kind.Removed), Map(None -> 1), List("Removed the asset of 1 file that was gone.")),
      (
        entryOf(Kind.RemovedGone, Some(ada), why(ExternalHistoryCause.HoldDecided(endedHold = true, provedPath = true))),
        Map(None -> 4, Some("Unread") -> 1),
        List(
          "Removed the assets of 4 files on hold. 1 file stayed on hold.",
          "by Ada",
          "It ended the Removal hold, and proved the edited path right.")),
      (
        entryOf(Kind.HoldBegun, reason = ExternalHistoryReason.ofAll(List(HoldReason.AtLimit(2), HoldReason.VolumeAway("Card")))),
        Map.empty,
        List(
          "Put on a Removal hold.",
          "As many files were lost at once as the removal limit, or more, counted with 2 files that the scans had removed within " +
            "the day before. What was in Card was on another drive, which may have been away."
        )),
      (entryOf(Kind.HoldEnded), Map.empty, List("The Removal hold ended, as nothing on it was gone any more.")),
      (
        entryOf(Kind.ChangesAccepted, Some(ada), why(ExternalHistoryCause.HoldDecided(endedHold = true, provedPath = false))),
        Map(None -> 2),
        List("Accepted 2 changed files, as they are now.", "It ended the Removal hold.")),
      (
        entryOf(Kind.PathEdited, Some(ada), why(ExternalHistoryCause.MovedFrom("/srv/old"))),
        Map.empty,
        List("Path edited, to /srv/photos.", "It was at /srv/old before.")),
      (entryOf(Kind.PathProven), Map.empty, List("The edited path proved right: a scan found every original there.")),
      (
        entryOf(Kind.Paused, Some(ada), why(ExternalHistoryCause.OwnerDeactivated(bob))),
        Map.empty,
        List("Paused.", "by Ada", "Its owner, Bob, was deactivated.")),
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
      (entryOf(Kind.Deleted, Some(ada), assets = Some(12)), Map.empty, List("Deleted, with its 12 assets.")),
      (entryOf(Kind.Deleted, Some(ada), assets = Some(0)), Map.empty, List("Deleted, with no assets.")),
      (
        entryOf(Kind.Restored, Some(ada), assets = Some(10)),
        Map(Some("ContentTaken") -> 2),
        List("Restored, with 10 assets. 2 more stayed Recoverable assets, as other assets had their contents.")),
      (
        entryOf(Kind.Restored, Some(ada), assets = Some(0)),
        Map(Some("ContentTaken") -> 1),
        List("Restored, with no assets. 1 more stayed a Recoverable asset, as another asset had its content.")),
      (
        entryOf(Kind.PurgedNow, Some(ada), Some(ExternalHistoryReason("Entry", ujson.Obj("entry_id" -> "removal")))),
        Map(None -> 3),
        List("Purged 3 assets now.", "Those of an earlier entry that could still come back.")),
      (
        entryOf(Kind.PurgedNow, Some(ada), Some(ExternalHistoryReason("Deleted"))),
        Map(None -> 1),
        List("Purged 1 asset now.", "The deleted External folder was purged with them, so it can no longer be restored.")),
      (
        entryOf(Kind.Returned),
        Map(Some("ByContent") -> 2, Some("ByPicture") -> 1, Some("ContentTaken") -> 1),
        List("3 files came back, and their assets with them. 1 more file brought no asset back.")),
      (entryOf(Kind.Returned), Map(Some("ByContent") -> 1), List("1 file came back, and its asset with it.")),
      (entryOf(Kind.Returned), Map(Some("Several") -> 2), List("2 files brought no asset back.")),
      (entryOf(Kind.WindowEnded), Map(None -> 1), List("Purged 1 asset at the end of its Recovery window.", "by the daily purge"))
    )
    cases.map(_._1.kind).toSet shouldBe ExternalHistoryKind.values.toSet
    for ((entry, files, words) <- cases; text <- words)
      withClue(s"${entry.kind}: ")(read(historyOf(entry, files)) should include(text))

    val holds = List[(HoldReason, String)](
      (HoldReason.AtLimit(0), "As many files were lost at once as the removal limit, or more."),
      (
        HoldReason.MostFiles(3),
        "More than half of all the files were lost at once, counted with 3 files that the scans had removed within the day before."),
      (
        HoldReason.MostOriginals(1),
        "More than half of the files that assets were made from were lost at once, counted with 1 asset that the scans had " +
          "removed within the day before."),
      (
        HoldReason.PathUnproven,
        "The path was edited, and the directory it leads to did not have all that was there before: it may have been the wrong one."),
      (
        HoldReason.VolumeOver("Card"),
        "Another drive was mounted at Card: what was there before may have been there still, hidden below it."),
      (
        HoldReason.InDoubt,
        "It could not be told whether they were deleted: a file there may have been one of them, or they may have been in a " +
          "directory that could not be read."),
      (
        HoldReason.MayBeMany(1),
        "1 more file had changed or was gone, and the scans did not know yet what became of it: with it, that may have been too " +
          "many at once."),
      (
        HoldReason.MayBeMany(1200),
        "1,200 more files had changed or were gone, and the scans did not know yet what became of them: with them, that may " +
          "have been too many at once."),
      (HoldReason.Undecided, "No rule held any more, but what was on hold stayed so until an Admin decided.")
    )
    for ((reason, text) <- holds) withClue(s"$reason: ") {
      read(historyOf(entryOf(Kind.HoldBegun, reason = why(reason)))) should include(text)
    }
    (historyOf(entryOf(Kind.HoldBegun, reason = why(HoldReason.Unknown))) should not).include("""class="why"""")

    val renamed = entryOf(Kind.RemovedGone, Some(ada), Some(ExternalHistoryReason("RenamedSince", ujson.Obj("old_field" -> 3))))
    for (text <- List("Removed the asset of 1 file on hold.", "by Ada", "RenamedSince (old_field: 3)"))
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
      ("c.png", Fate.CameBack(later), "Came back"),
      ("d.png", Fate.Removed(later), "Removed again"),
      ("e.png", Fate.PurgedNow(later), "Purged now"),
      ("f.png", Fate.WindowEnded(later), ", as its Recovery window ended"),
      ("g.png", Fate.Purged, "Purged"),
      ("h.png", Fate.Recoverable(day.plusDays(30)), "Can come back until")
    ) ++ held.zipWithIndex.map((heldBy, n) => (s"held$n.png", Fate.HeldOpen(ended, heldBy), "Can still come back"))
    val markup = filesOf(removal, fates.map((path, fate, _) => (path, why(ExternalHistoryCause.Missed(day)), fate)))
    for ((path, _, words) <- fates) withClue(s"$path: ")(fileIn(markup, path) should include(words))
    fileIn(markup, "a.png") should include("The scans missed it from")
    val heldWords = Map[Option[WindowOpen], String](
      Some(WindowOpen.Paused) -> "but its External folder is paused: a scan after it is resumed decides.",
      Some(WindowOpen.Unavailable) -> "but its directory cannot be read: its drive may be away.",
      Some(WindowOpen.OnHold) -> "but its External folder is on a Removal hold, until you decide on it.",
      Some(WindowOpen.PathUnproven) -> "but the edited path is not proven yet.",
      Some(WindowOpen.NotWalkedSince) -> "but no scan has looked since: the next one decides.",
      Some(WindowOpen.VolumeAway) -> "but the drive that had its file is away.",
      Some(WindowOpen.InClosedDirectory) -> "but a directory that may have its file cannot be read.",
      Some(WindowOpen.ToBeReadAgain) -> "but a file there that may be it is to be read again.",
      Some(WindowOpen.Unread) -> "but a new file there that may be it is not read yet.",
      None -> "and nothing holds it any more: the next daily purge takes it."
    )
    heldWords.keySet shouldBe held.toSet
    for ((heldBy, n) <- held.zipWithIndex) withClue(s"$heldBy: ") {
      fileIn(markup, s"held$n.png") should include(s"Its Recovery window ended on")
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
      (later, Some(ExternalHistoryReason("ByContent")), "Its asset came back with it, by its content."),
      (later, Some(ExternalHistoryReason("ByPicture")), "Its asset came back with it, by its name and its picture."),
      (
        later,
        why(Why.Several(List("x", "y"))),
        "No asset came back with it: 2 Recoverable assets have its content, or its name and its picture, and nothing tells which it is."),
      (
        later,
        why(Why.ContentTaken("asset", "holder", isNewContent = false)),
        "Its asset did not come back: another asset (opens in a new tab) has the content it was made from."),
      (
        later,
        why(Why.ContentTaken("asset", "holder", isNewContent = true)),
        "Its asset did not come back: another asset (opens in a new tab) has the content that the file has now."),
      (
        later,
        why(Why.ImportedMeanwhile("asset", Some("holder"))),
        "Its asset did not come back: an import of its content came first, the asset it made (opens in a new tab)."),
      (later, why(Why.ImportedMeanwhile("asset", None)), "Its asset did not come back: an import of its content came first."),
      (
        later,
        why(Why.NoLongerRecoverable("asset")),
        "Its asset did not come back: by then it had come back with another file, or was purged."),
      (
        entryOf(Kind.Restored),
        why(Why.ContentTaken("asset", "holder", isNewContent = false)),
        "It stayed a Recoverable asset, as another asset (opens in a new tab) has its content."),
      (
        entryOf(Kind.RemovedGone),
        why(Losses.Kept.Untold),
        "Stayed on hold, as it cannot be told whether it is there: it, or a directory above it, cannot be read, or is a link or " +
          "an empty file now."),
      (
        entryOf(Kind.RemovedGone),
        why(Losses.Kept.Found("x/b.png")),
        "Stayed on hold, as its content is in the directory, and its asset cannot go there: x/b.png."),
      (
        entryOf(Kind.RemovedGone),
        why(Losses.Kept.Unread("b.png")),
        "Stayed on hold, as a file that may be it was not read yet: b.png."),
      (
        entryOf(Kind.RemovedGone),
        why(Losses.Kept.Closed("x")),
        "Stayed on hold, as it may have been moved into a directory that cannot be read: x.")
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
     * The Library's entry names the External folder and its path. While its window runs it says until when, offers its Restore
     * and its Purge now, which ask for the confirmations of the deleted External folder, and lists its files. Once its window has
     * ended it says so, and offers nothing. Purged now, it says neither. Each Restore's outcome counts the assets that came back,
     * says whether a scan follows, and lists the files of those that stay, in the order of their paths, and the snackbar says the
     * same counts.
     *
     * Edge cases:
     *
     * The External folder's own history says until when and offers the same Restore and Purge now, without naming the External
     * folder: they go by where the deletion stands, not by the scope. A Restore that brought no asset back says "no assets", as
     * its entry does.
     */
    val now = Util.utcNow.toLocalDateTime
    def deletion(until: LocalDateTime, isPurged: Boolean = false, of: Option[String] = None): String =
      RequestContext.repository.withValue(Some(library)) {
        val entry = entryOf(Kind.Deleted, Some(ada), assets = Some(2))
        val shown = ExternalHistoryShown(entry, ExternalHistoryCounts(Map.empty), Some(ExternalDeletion(until, isPurged)))
        htmx.html
          .external_history(
            ExternalHistoryPage(List(shown), next = None),
            HistoryState(archiveFolder, ExternalHistoryFilter.all(of)))
          .body
      }
    def confirmations(html: String) = """data-app-confirm-url="([^"]+)"""".r.findAllMatchIn(html).map(_.group(1)).toList

    val open = deletion(now.plusDays(10))
    read(open) should include("Archive /srv/photos Deleted, with its 2 assets.")
    read(open) should include("It can be restored until")
    confirmations(open) shouldBe
      List("/htmx/external-folders/r/library/dialogs/restore", "/htmx/external-folders/r/library/dialogs/purge-now")
    read(open) should include("Its files")

    val ofFolder = deletion(now.plusDays(10), of = Some("archive"))
    read(ofFolder) should include("It can be restored until")
    (read(ofFolder) should not).include("/srv/photos Deleted")
    confirmations(ofFolder) shouldBe confirmations(open)

    val ended = deletion(now.minusDays(1))
    read(ended) should include("Its Recovery window ended on")
    confirmations(ended) shouldBe empty
    (read(ended) should not).include("Its files")

    val purged = deletion(now.plusDays(10), isPurged = true)
    (read(purged) should not).include("restored")
    confirmations(purged) shouldBe empty

    def outcomeOf(restored: Restored): String = RequestContext.repository.withValue(Some(library)) {
      val inAll = HistoryState(archiveFolder, ExternalHistoryFilter.all(None))
      read(htmx.html.external_history_dialog(ExternalHistoryPage(Nil, next = None), inAll, restored = Some(restored)).body)
    }
    val none = Restored("Archive", ExternalRestore(Set.empty, Map.empty), isPaused = true)
    outcomeOf(none) should include(
      "Archive is restored, with no assets. It is paused, as it was: no scan runs until it is resumed.")
    none.message shouldBe "Archive restored, with no assets"

    val some = Restored(
      "Archive",
      ExternalRestore(Set("a"), Map("c" -> "holder", "b" -> "holder"), Map("c" -> "x/c.png", "b" -> "b.png")),
      isPaused = false)
    val words = outcomeOf(some)
    words should include("Archive is restored, with 1 asset. A scan catches up with what changed in its directory meanwhile.")
    words should include(
      "2 more stay Recoverable assets, as other assets have their contents now. Each comes back once no other asset has its " +
        "content, within its Recovery window:")
    words.indexOf("b.png") should be < words.indexOf("x/c.png")
    some.message shouldBe "Archive restored, with 1 asset: 2 more stay Recoverable assets"
  }
}
