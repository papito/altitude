package altitude.core.unit

import altitude.test.Markup.plain
import java.time.LocalDateTime
import org.scalatest.DoNotDiscover
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Const
import altitude.core.RequestContext
import altitude.core.models.AccountSnapshot
import altitude.core.models.ExternalDeletion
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
import altitude.core.models.HoldReason
import altitude.core.models.Repository
import altitude.core.models.WindowOpen
import altitude.core.routes.web.partial.ExternalFolderController.HistoryFolder
import altitude.core.routes.web.partial.ExternalFolderController.HistoryState
import altitude.core.routes.web.partial.ExternalFolderController.Restored
import altitude.core.service.scan.ExternalReturns
import altitude.core.service.scan.Losses
import altitude.core.util.Util

/**
 * The External folder history as `htmx/external_history` and `htmx/external_history_files` render it, for cases that no test's
 * scan produces
 */
@DoNotDiscover class ExternalFolderDialogTests extends AnyFunSuite {

  private val library = Repository(id = Some("library"), name = "Library", rootFolderId = "root", fileStoreType = "FS")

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

  /** The text a reader sees, without the space that a bold path or name leaves before a colon */
  private def read(html: String): String = plain(html).replace(" :", ":")

  /** The markup of a reason that the page has no words for, shown as stored */
  private val storedCode = """class="code""""

  test("External folder history explains each change, its actor, and its reason, including unrecognized reason codes") {

    /**
     * Setup:
     *
     * The history of an External folder with one entry at a time: of each kind, by an Admin or by no one, with reasons of the
     * codes that its writers store, and files of the reasons that they list; then with reasons that the code does not know.
     *
     * Assertions:
     *
     * Each kind renders, with the number of files or assets worded for one and for several. An Admin's entry names the Admin, the
     * daily purge's says so, and any other is a scan's. A reason that names a directory, a path, an account or a count names it,
     * a change of several reasons shows each, and a known problem is shown in the app's words for it. Each Removal hold reason
     * that the code could tell is shown, and no known reason is shown as its stored code.
     *
     * Edge cases:
     *
     * A Removal hold whose reason the code could not tell gives none. A code that the page has no words for, and a known code
     * whose parameters are missing, as after a case was renamed, are shown as stored, with their parameters, and the rest of the
     * entry as for any other.
     */
    val Dir = Const.ScannedDirectory
    def problemWords(problem: String) = Dir.statusWords(problem).capitalize
    val cases = List[(ExternalHistoryEntry, Map[Option[String], Int], List[String])](
      (entryOf(Kind.Removed), Map(Some("Missed") -> 3), List("3 assets", "by a scan")),
      (entryOf(Kind.Removed), Map(None -> 1), List("1 asset")),
      (
        entryOf(Kind.RemovedGone, Some(ada), why(ExternalHistoryCause.HoldDecided(endedHold = true, provedPath = true))),
        Map(None -> 4, Some("Unread") -> 1),
        List("4 assets", "1 file", "Ada")),
      (
        entryOf(Kind.HoldBegun, reason = ExternalHistoryReason.ofAll(List(HoldReason.AtLimit(2), HoldReason.VolumeAway("Card")))),
        Map.empty,
        List("2 files", "Card")),
      (entryOf(Kind.HoldEnded), Map.empty, Nil),
      (
        entryOf(Kind.ChangesAccepted, Some(ada), why(ExternalHistoryCause.HoldDecided(endedHold = true, provedPath = false))),
        Map(None -> 2),
        List("2 files")),
      (
        entryOf(Kind.PathEdited, Some(ada), why(ExternalHistoryCause.MovedFrom("/srv/old"))),
        Map.empty,
        List("/srv/photos", "/srv/old")),
      (entryOf(Kind.PathProven), Map.empty, Nil),
      (entryOf(Kind.Paused, Some(ada), why(ExternalHistoryCause.OwnerDeactivated(bob))), Map.empty, List("Ada", "Bob")),
      (entryOf(Kind.Paused, reason = why(ExternalHistoryCause.OwnerDemoted(bob))), Map.empty, List("Bob")),
      (entryOf(Kind.Resumed, Some(ada)), Map.empty, List("Ada")),
      (
        entryOf(Kind.Unavailable, reason = why(ExternalHistoryCause.Problem(Dir.PATH_MISSING))),
        Map.empty,
        List(problemWords(Dir.PATH_MISSING))),
      (
        entryOf(Kind.Unavailable, reason = why(ExternalHistoryCause.Problem(Dir.PATH_OVERLAPS_DATA))),
        Map.empty,
        List(problemWords(Dir.PATH_OVERLAPS_DATA))),
      (entryOf(Kind.Available), Map.empty, Nil),
      (entryOf(Kind.Deleted, Some(ada), assets = Some(12)), Map.empty, List("12 assets")),
      (entryOf(Kind.Deleted, Some(ada), assets = Some(0)), Map.empty, Nil),
      (
        entryOf(Kind.Restored, Some(ada), assets = Some(10)),
        Map(Some("ContentTaken") -> 2),
        List("10 assets", "2 additional assets")),
      (entryOf(Kind.Restored, Some(ada), assets = Some(0)), Map(Some("ContentTaken") -> 1), List("1 additional asset")),
      (
        entryOf(Kind.PurgedNow, Some(ada), Some(ExternalHistoryReason("Entry", ujson.Obj("entry_id" -> "removal")))),
        Map(None -> 3),
        List("3 assets")),
      (entryOf(Kind.PurgedNow, Some(ada), Some(ExternalHistoryReason("Deleted"))), Map(None -> 1), List("1 asset")),
      (
        entryOf(Kind.Returned),
        Map(Some("ByContent") -> 2, Some("ByPicture") -> 1, Some("ContentTaken") -> 1),
        List("3 missing files", "1 additional file")),
      (entryOf(Kind.Returned), Map(Some("ByContent") -> 1), List("1 missing file")),
      (entryOf(Kind.Returned), Map(Some("Several") -> 2), List("2 missing files")),
      (entryOf(Kind.WindowEnded), Map(None -> 1), List("1 asset", "by the daily purge"))
    )
    cases.map(_._1.kind).toSet shouldBe ExternalHistoryKind.values.toSet
    for ((entry, files, words) <- cases) withClue(s"${entry.kind}: ") {
      val page = historyOf(entry, files)
      (page should not).include(storedCode)
      for (text <- words) read(page) should include(text)
    }

    val holds = List[(HoldReason, List[String])](
      (HoldReason.AtLimit(0), Nil),
      (HoldReason.MostFiles(3), List("3 files")),
      (HoldReason.MostOriginals(1), List("1 asset")),
      (HoldReason.PathUnproven, Nil),
      (HoldReason.VolumeOver("Card"), List("Card")),
      (HoldReason.InDoubt, Nil),
      (HoldReason.MayBeMany(1), List("1 additional file")),
      (HoldReason.MayBeMany(1200), List("1,200 additional files")),
      (HoldReason.Undecided, Nil)
    )
    for ((reason, words) <- holds) withClue(s"$reason: ") {
      val page = historyOf(entryOf(Kind.HoldBegun, reason = why(reason)))
      page should include("""class="why"""")
      (page should not).include(storedCode)
      for (text <- words) read(page) should include(text)
    }
    (historyOf(entryOf(Kind.HoldBegun, reason = why(HoldReason.Unknown))) should not).include("""class="why"""")

    val renamed = entryOf(Kind.RemovedGone, Some(ada), Some(ExternalHistoryReason("RenamedSince", ujson.Obj("old_field" -> 3))))
    val renamedPage = historyOf(renamed, Map(None -> 1))
    renamedPage should include(storedCode)
    for (text <- List("1 asset", "Ada", "RenamedSince (old_field: 3)")) read(renamedPage) should include(text)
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

  /** The markup of the file's item, from just after its tag name */
  private def itemOf(markup: String, path: String): String =
    markup.split("<li").find(_.contains(s"""<span class="path">$path</span>""")).getOrElse(fail(s"No $path in $markup"))

  test("History lists each file's current outcome and reason and offers Purge now for Recoverable assets") {

    /**
     * Setup:
     *
     * A page of the files of a scan's removal, each with a different outcome since: no asset's, in the Library, come back,
     * removed again, purged now or at the end of its window, purged, recoverable, or past the end of its window for each thing
     * that can still bring it back. Then the files of a scan's returns, of an Admin's removal and of a Restore, each of a reason
     * that their writers store.
     *
     * Assertions:
     *
     * Each is marked by what became of it. A Recoverable asset, and one past its window, has a Purge now of its own asset, and
     * the first page has one for all that the entry keeps. Each reason is shown, never as its stored code. A reason names the
     * count or the path it is about, and one that names the asset holding a content links to it, announced as opening in a new
     * tab.
     *
     * Edge cases:
     *
     * A later page has no Purge now of the whole entry, nor does a first page of an entry of a kind that keeps nothing
     * recoverable, while the first page of a removal whose files are not all read has one even if none of the page's files is
     * recoverable.
     */
    val removal = entryOf(Kind.Removed)
    val later = entryOf(Kind.Returned)
    val ended = day.minusDays(1)
    val held = WindowOpen.values.toList.map(Some(_)) :+ None
    val fates = List[(String, ExternalHistoryFate, String)](
      ("a.png", Fate.NoAsset, "none"),
      ("b.png", Fate.InLibrary, "back"),
      ("c.png", Fate.CameBack(later), "back"),
      ("d.png", Fate.Removed(later), "removed"),
      ("e.png", Fate.PurgedNow(later), "purged"),
      ("f.png", Fate.WindowEnded(later), "purged"),
      ("g.png", Fate.Purged, "purged"),
      ("h.png", Fate.Recoverable(day.plusDays(30)), "recoverable")
    ) ++ held.zipWithIndex.map((heldBy, n) => (s"held$n.png", Fate.HeldOpen(ended, heldBy), "recoverable"))
    val markup = filesOf(removal, fates.map((path, fate, _) => (path, why(ExternalHistoryCause.Missed(day)), fate)))
    for ((path, _, outcome) <- fates) withClue(s"$path: ")(itemOf(markup, path) should startWith(s""" class="$outcome""""))
    for ((path, fate, _) <- fates) withClue(s"$path: ") {
      val purgeNow = s"""&quot;assetId&quot;:&quot;asset-$path&quot;"""
      if (fate.isRecoverable) markup should include(purgeNow) else (markup should not).include(purgeNow)
    }
    markup should include("""class="purge-all"""")
    (filesOf(removal, fates.map((path, fate, _) => (path, None, fate)), isFirst = false) should not).include("purge-all")
    filesOf(removal, List(("a.png", None, Fate.Purged)), hasNext = true) should include("purge-all")
    (filesOf(entryOf(Kind.PurgedNow), List(("a.png", None, Fate.Purged)), hasNext = true) should not).include("purge-all")

    val Why = ExternalReturns.Why
    val newTab = "(opens in a new tab)"
    val reasons = List[(ExternalHistoryEntry, Option[ExternalHistoryReason], String)](
      (later, why(Why.Several(List("x", "y"))), "2 Recoverable assets"),
      (later, why(Why.ContentTaken("asset", "holder", isNewContent = false)), newTab),
      (later, why(Why.ContentTaken("asset", "holder", isNewContent = true)), newTab),
      (later, why(Why.ImportedMeanwhile("asset", Some("holder"))), newTab),
      (entryOf(Kind.Restored), why(Why.ContentTaken("asset", "holder", isNewContent = false)), newTab),
      (entryOf(Kind.RemovedGone), why(Losses.Kept.Found("x/b.png")), "x/b.png"),
      (entryOf(Kind.RemovedGone), why(Losses.Kept.Unread("b.png")), "b.png"),
      (entryOf(Kind.RemovedGone), why(Losses.Kept.Closed("x/y")), "x/y")
    )
    val wordless = List[(ExternalHistoryEntry, Option[ExternalHistoryReason])](
      (later, Some(ExternalHistoryReason("ByContent"))),
      (later, Some(ExternalHistoryReason("ByPicture"))),
      (later, why(Why.ImportedMeanwhile("asset", None))),
      (later, why(Why.NoLongerRecoverable("asset"))),
      (entryOf(Kind.RemovedGone), why(Losses.Kept.Untold))
    )
    def reasonIn(entry: ExternalHistoryEntry, reason: Option[ExternalHistoryReason]): String = {
      val item = itemOf(filesOf(entry, List(("a.png", reason, Fate.InLibrary))), "a.png")
      item should include("<small>")
      (item should not).include(storedCode)
      read(item)
    }
    for ((entry, reason, words) <- reasons) withClue(s"${entry.kind} ${reason.map(_.code)}: ") {
      reasonIn(entry, reason) should include(words)
    }
    for ((entry, reason) <- wordless) withClue(s"${entry.kind} ${reason.map(_.code)}: ")(reasonIn(entry, reason))
    filesOf(later, List(("a.png", why(Why.ContentTaken("asset", "holder", isNewContent = false)), Fate.InLibrary))) should
      include("""href="/r/library/asset/holder"""")
  }

  test("Library history names the External folder and offers Restore while a deleted folder is recoverable") {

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
     * entry of a live External folder does not say it is deleted. While its window runs the deletion's entry tells of the window,
     * offers its Restore and its Purge now, which ask for the confirmations of the deleted External folder, and lists its files.
     * Once its window has ended it still tells of it, and offers nothing. Purged now, it does neither. Each Restore's outcome
     * counts the assets that came back, says whether a scan follows, and lists the files of those that stay, in the order of
     * their paths, and the snackbar says the same counts.
     *
     * Edge cases:
     *
     * The External folder's own history tells of the window and offers the same Restore and Purge now, without naming the
     * External folder or saying it is deleted: they go by where the deletion stands, not by the scope. A Restore that brought no
     * asset back gives no count in its outcome, while its snackbar says "no assets", as its entry does.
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
    val window = """<p class="deletion">"""
    val files = "data-app-files-url="
    open should include(window)
    confirmations(open) shouldBe
      List("/htmx/external-folders/r/library/dialogs/restore", "/htmx/external-folders/r/library/dialogs/purge-now")
    open should include(files)

    val ofFolder = deletion(now.plusDays(10), of = Some("archive"))
    ofFolder should include(window)
    (read(ofFolder) should not).include("/srv/photos")
    (ofFolder should not).include(deletedTag)
    confirmations(ofFolder) shouldBe confirmations(open)

    val ended = deletion(now.minusDays(1))
    ended should include(window)
    confirmations(ended) shouldBe empty
    (ended should not).include(files)

    val purged = deletion(now.plusDays(10), isPurged = true)
    (purged should not).include(window)
    confirmations(purged) shouldBe empty

    def outcomeOf(restored: Restored): String = RequestContext.repository.withValue(Some(library)) {
      val inAll = HistoryState(Some(archiveFolder), ExternalHistoryFilter.all(None))
      read(htmx.html.external_history_dialog(ExternalHistoryPage(Nil, next = None), inAll, restored = Some(restored)).body)
    }
    val none = Restored("Archive", ExternalRestore(Set.empty, Map.empty), isPaused = true, isImportOff = false)
    outcomeOf(none) should include("Archive has been restored. Scanning remains paused. Resume scanning to check for changes.")
    none.message shouldBe "Archive restored, with no assets"
    outcomeOf(none.copy(isPaused = false, isImportOff = true)) should include(
      "Archive has been restored. Import is turned off in this Library, so this folder isn’t scanned.")

    val some = Restored(
      "Archive",
      ExternalRestore(Set("a"), Map("c" -> "holder", "b" -> "holder"), Map("c" -> "x/c.png", "b" -> "b.png")),
      isPaused = false,
      isImportOff = false)
    val words = outcomeOf(some)
    words should include(
      "Archive and its 1 asset have been restored. A scan will check for changes made to the directory since it was deleted.")
    words should include("2 assets will return if their matching copies are removed before their Recovery windows end.")
    words.indexOf("b.png") should be < words.indexOf("x/c.png")
    some.message shouldBe "Archive restored, with 1 asset: 2 additional assets remain recoverable"
  }
}
