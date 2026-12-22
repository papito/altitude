package altitude.core.unit

import altitude.test.TestFocus
import java.time.LocalDateTime
import org.scalatest.DoNotDiscover
import org.scalatest.funsuite
import org.scalatest.matchers.should.Matchers.*

import altitude.core.models.ExternalFile
import altitude.core.models.ExternalFileState
import altitude.core.models.ExternalFileState.*
import altitude.core.service.scan.Relocation

/**
 * Which file is which asset's original after files of an External folder's directory were moved and renamed, told from what is
 * remembered of them alone. In each test a content is one letter, an asset is named by the content it was made from, and a file
 * has the size of its content and the modified time that its content came with.
 */
@DoNotDiscover class RelocationTests extends funsuite.AnyFunSuite with TestFocus {
  private val indexedAt = LocalDateTime.of(2026, 1, 1, 12, 0)
  private val goneAt = indexedAt.plusDays(1)
  private val now = goneAt.plusDays(1)

  private def sizeOf(content: String): Long = 1000L + content.head

  private def remembered(relPath: String, content: Option[String], state: ExternalFileState, foundAt: LocalDateTime) =
    ExternalFile(
      id = Some(s"id of $relPath"),
      externalFolderId = "archive",
      relPath = relPath,
      sizeBytes = sizeOf(content.getOrElse("?")),
      modifiedAt = content.fold(0L)(_.head.toLong),
      foundAt = Some(foundAt),
      checksum = content,
      state = state,
      createdAt = Some(foundAt)
    )

  /** An asset's original, as its asset was made from it */
  private def original(relPath: String, content: String): ExternalFile =
    remembered(relPath, Some(content), Indexed, indexedAt).copy(assetId = Some(s"asset $content"))

  private def gone(relPath: String, content: String): ExternalFile = original(relPath, content).copy(goneAt = Some(goneAt))

  /** An asset's original that is there with another content, the same picture or another, or with one that was not read yet */
  private def changed(relPath: String, content: String, to: Option[String], isSamePicture: Boolean = false): ExternalFile =
    original(relPath, content).copy(
      state = Changed,
      newChecksum = to,
      isSamePicture = to.map(_ => isSamePicture),
      sizeBytes = sizeOf(to.getOrElse("?")),
      modifiedAt = to.fold(0L)(_.head.toLong),
      foundAt = Some(goneAt),
      changedAt = Some(goneAt)
    )

  /** A file that was found when the others were found gone, and has been read; `older` is one that was there with the originals */
  private def fresh(relPath: String, content: String): ExternalFile = remembered(relPath, Some(content), Seen, goneAt)
  private def older(relPath: String, content: String): ExternalFile = remembered(relPath, Some(content), Duplicate, indexedAt)

  /** `copied` are the contents of assets whose originals are in no External folder */
  private def relocated(memory: List[ExternalFile], isSure: Boolean = true, copied: Set[String] = Set.empty): List[Relocation] =
    Relocation.of(
      memory,
      isGone = _.goneAt.isDefined,
      isThere = _.goneAt.isEmpty,
      isSure = _ => isSure,
      sizeOf = file => sizeOf(file.checksum.get),
      now = now,
      isCopy = _.newChecksum.exists(copied.contains)
    )

  /** What is remembered once the relocations are written: the asset and the state of each file, by its path */
  private def written(
      memory: List[ExternalFile],
      isSure: Boolean = true,
      copied: Set[String] = Set.empty): Map[String, (Option[String], ExternalFileState)] = {
    val relocations = relocated(memory, isSure, copied)
    val (files, forgotten) = (relocations.flatMap(_.files), relocations.flatMap(_.forgotten))
    files.map(_.persistedId) ::: forgotten.map(_.persistedId) should have size (files ::: forgotten).map(_.persistedId).toSet.size
    val after = memory.map(file => file.persistedId -> file).toMap ++ files.map(file => file.persistedId -> file) --
      forgotten.map(_.persistedId)
    after.values.flatMap(_.assetId).toList.sorted shouldBe memory.flatMap(_.assetId).sorted
    after.values.map(file => file.relPath -> (file.assetId, file.state)).toMap
  }

  test("An asset follows its original to the path where its content is found") {

    /**
     * Setup:
     *
     * Two originals are gone, one renamed and one moved to another directory, where both are found as new files. A third is where
     * it was.
     *
     * Assertions:
     *
     * Each of the two assets has the file with its content as its original, in the same state, and nothing is remembered at the
     * old paths. The moves say from where to where, and none includes the third.
     *
     * Edge cases:
     *
     * The file keeps the time its original was first found, and the time it was itself found at its path.
     */
    val memory = List(
      gone("a.png", "A"),
      gone("Trips/b.png", "B"),
      original("c.png", "C"),
      fresh("renamed.png", "A"),
      fresh("Travel/b.png", "B"))

    written(memory) shouldBe Map(
      "renamed.png" -> (Some("asset A"), Indexed),
      "Travel/b.png" -> (Some("asset B"), Indexed),
      "c.png" -> (Some("asset C"), Indexed))
    relocated(memory).flatMap(_.moves).toSet shouldBe Set(
      Relocation.Move("asset A", "a.png", "renamed.png"),
      Relocation.Move("asset B", "Trips/b.png", "Travel/b.png"))
    relocated(memory).flatMap(_.files).map(file => (file.createdAt, file.foundAt)).toSet shouldBe
      Set((Some(indexedAt), Some(goneAt)))
  }

  test("An asset stays at its original path while its original remains there") {

    /**
     * Setup:
     *
     * An original that is where it was and one that changed to a content of its own, with a copy of each one's first content that
     * was there before.
     *
     * Assertions:
     *
     * Nothing is written: the one that changed was rewritten, whatever copy there is of what it was.
     */
    relocated(
      List(
        original("a.png", "A"),
        changed("b.png", "B", to = Some("X")),
        older("copy-a.png", "A"),
        older("copy-b.png", "B"))) shouldBe Nil
  }

  test("An asset follows a renamed original when its old path is reused and stays put when a copy was made") {

    /**
     * Setup:
     *
     * An original that is another picture now, while a file that appeared at the same time has its old content. Then the same
     * where it is still the same picture, with other metadata.
     *
     * Assertions:
     *
     * In the first case the asset has the file with its content, and the one at its old path counts as a new one, with its
     * content known. In the second nothing is written: the path says which of the two is the asset's.
     */
    val another = List(changed("a.png", "A", to = Some("N")), fresh("a-old.png", "A"))
    written(another) shouldBe Map("a-old.png" -> (Some("asset A"), Indexed), "a.png" -> (None, Seen))
    val freed = relocated(another).flatMap(_.files).find(_.relPath == "a.png").get
    (freed.checksum, freed.newChecksum, freed.isSamePicture) shouldBe (Some("N"), None, None)

    relocated(List(changed("a.png", "A", to = Some("N"), isSamePicture = true), fresh("a.png_original", "A"))) shouldBe Nil
  }

  test("An asset whose original was overwritten with another asset's content moves to a file with its own content") {

    /**
     * Setup:
     *
     * An original that has the content of an asset which the Library keeps now. Its own content is at no other path, or in a copy
     * that was there before.
     *
     * Assertions:
     *
     * Where there is the copy the asset has it, and the file at its old path is one that is no asset's. Otherwise nothing is
     * written.
     */
    val overwritten = changed("a.png", "A", to = Some("K"))
    written(List(overwritten, older("copy.png", "A")), copied = Set("K")) shouldBe
      Map("copy.png" -> (Some("asset A"), Indexed), "a.png" -> (None, Seen))
    relocated(List(overwritten), copied = Set("K")) shouldBe Nil
  }

  test("A rewritten original keeps its recorded state when it moves and resumes an interrupted Refresh there") {

    /**
     * Setup:
     *
     * An original that has the same picture with other metadata, went, and is found at another path. Then one whose refresh was
     * cut off as it wrote, and that is found at another path with the content its asset was made from.
     *
     * Assertions:
     *
     * The first is still marked as changed at its new path, with the same picture. So is the second, though the content is its
     * asset's: what the store has of the asset may be of another content. Its refresh is still marked as cut off, and whether the
     * picture is the same is to be checked again.
     */
    val since = Some(goneAt)
    val rewritten = changed("a.png", "A", to = Some("N"), isSamePicture = true).copy(goneAt = since)
    val moved = relocated(List(rewritten, fresh("b.png", "N"))).flatMap(_.files)
    moved.map(file => (file.relPath, file.state, file.newChecksum, file.isSamePicture)) shouldBe
      List(("b.png", Changed, Some("N"), Some(true)))

    val cutOff = changed("a.png", "A", to = Some("N")).copy(goneAt = since, refreshBeganAt = since)
    relocated(List(cutOff, fresh("b.png", "A")))
      .flatMap(_.files)
      .map(file => (file.relPath, file.state, file.newChecksum, file.isSamePicture, file.refreshBeganAt)) shouldBe
      List(("b.png", Changed, Some("A"), None, since))
  }

  test("When several files have the same content, the asset follows the path most like the old one") {

    /**
     * Setup:
     *
     * A directory with an original and a copy of it under another name is renamed, so that two new files have the content.
     * Another original was renamed in its directory, and a copy of it made at the top. A third was renamed, and has a copy of its
     * old name that was there before.
     *
     * Assertions:
     *
     * The first asset has the file of its old name, the second the one in its old directory, and the third the new one. The
     * others stay without one.
     */
    val memory = List(
      gone("Trips/Lisbon/b.png", "A"),
      fresh("Travel/Lisbon/a.png", "A"),
      fresh("Travel/Lisbon/b.png", "A"),
      gone("Pets/cat.png", "B"),
      fresh("a-copy.png", "B"),
      fresh("Pets/tom.png", "B"),
      gone("1.png", "C"),
      older("Backup/1.png", "C"),
      fresh("one.png", "C")
    )

    written(memory) shouldBe Map(
      "Travel/Lisbon/a.png" -> (None, Seen),
      "Travel/Lisbon/b.png" -> (Some("asset A"), Indexed),
      "a-copy.png" -> (None, Seen),
      "Pets/tom.png" -> (Some("asset B"), Indexed),
      "Backup/1.png" -> (None, Duplicate),
      "one.png" -> (Some("asset C"), Indexed)
    )
  }

  test("A preexisting copy becomes the original only after the old original is confirmed missing") {

    /**
     * Setup:
     *
     * An original that is gone, and a copy of it that was found when it was still there.
     *
     * Assertions:
     *
     * While it is not sure that the original is gone, as where a program is saving it, nothing moves. Once it is sure, the copy
     * is the original. A file found only since the original went is so at once.
     */
    val memory = List(gone("a.png", "A"), older("copy.png", "A"))

    written(memory, isSure = false) shouldBe Map("a.png" -> (Some("asset A"), Indexed), "copy.png" -> (None, Duplicate))
    written(memory) shouldBe Map("copy.png" -> (Some("asset A"), Indexed))
    written(gone("a.png", "A") :: fresh("new.png", "A") :: Nil, isSure = false) shouldBe
      Map("new.png" -> (Some("asset A"), Indexed))
  }

  test("Assets follow their originals when the files exchange names") {

    /**
     * Setup:
     *
     * Two originals have each other's content, and three more each the next one's. Every path is still there.
     *
     * Assertions:
     *
     * Each asset has the file that has its content. No file is without an asset, and none is forgotten.
     */
    val memory = List(
      changed("a.png", "A", to = Some("B")),
      changed("b.png", "B", to = Some("A")),
      changed("1.png", "K", to = Some("M")),
      changed("2.png", "L", to = Some("K")),
      changed("3.png", "M", to = Some("L"))
    )

    written(memory) shouldBe Map(
      "a.png" -> (Some("asset B"), Indexed),
      "b.png" -> (Some("asset A"), Indexed),
      "1.png" -> (Some("asset M"), Indexed),
      "2.png" -> (Some("asset K"), Indexed),
      "3.png" -> (Some("asset L"), Indexed)
    )
    val relocations = relocated(memory)
    relocations.map(_.moves.size).sorted shouldBe List(2, 3)
    relocations.flatMap(_.forgotten) shouldBe Nil
    relocations.flatMap(_.files).flatMap(_.newChecksum) shouldBe Nil
  }

  test("An overwritten original is recorded as missing at the former path of the file that replaced it") {

    /**
     * Setup:
     *
     * An original was moved over another one, whose content is then nowhere.
     *
     * Assertions:
     *
     * The first asset has the file. The second is not lost: it is remembered as gone from now on, at the path that the first came
     * from, with the size of its own content, a modified time that no file has, and the time its content was lost.
     *
     * Edge cases:
     *
     * Where the second was moved away before, it goes where its content is, and nothing is remembered at the first one's old
     * path.
     */
    val memory = List(gone("a.png", "A"), changed("b.png", "B", to = Some("A")))

    written(memory) shouldBe Map("b.png" -> (Some("asset A"), Indexed), "a.png" -> (Some("asset B"), Indexed))
    val left = relocated(memory).flatMap(_.files).find(_.relPath == "a.png").get
    (left.goneAt, left.checksum, left.sizeBytes, left.modifiedAt) shouldBe (Some(now), Some("B"), sizeOf("B"), 0L)
    left.lostAt shouldBe Some(goneAt)
    relocated(memory).flatMap(_.moves) shouldBe List(Relocation.Move("asset A", "a.png", "b.png"))

    written(memory :+ fresh("c.png", "B")) shouldBe
      Map("b.png" -> (Some("asset A"), Indexed), "c.png" -> (Some("asset B"), Indexed))
  }

  test("A new file at the vacated path is treated as the displaced asset's rewritten original if its content is missing") {

    /**
     * Setup:
     *
     * An original was moved over another one, whose content is then nowhere, and a new file put where the first was. Then the
     * same where the content of the second is found as a new file.
     *
     * Assertions:
     *
     * The first asset has the file with its content. The second has the file at the first one's path, as a changed original with
     * the new content. Where its own content is found it has that file instead, and the new file counts as one found for the
     * first time, with its content known.
     */
    val memory = List(changed("a.png", "A", to = Some("N")), changed("b.png", "B", to = Some("A")))

    written(memory) shouldBe Map("b.png" -> (Some("asset A"), Indexed), "a.png" -> (Some("asset B"), Changed))
    relocated(memory).flatMap(_.files).find(_.relPath == "a.png").get.newChecksum shouldBe Some("N")

    val found = memory :+ fresh("c.png", "B")
    written(found) shouldBe Map(
      "b.png" -> (Some("asset A"), Indexed),
      "c.png" -> (Some("asset B"), Indexed),
      "a.png" -> (None, Seen))
    relocated(found).flatMap(_.files).find(_.relPath == "a.png").get.checksum shouldBe Some("N")
  }

  test("A rewritten original stays at its path when an older copy can account for a different missing original") {

    /**
     * Setup:
     *
     * An original was overwritten by a copy of another one, and its asset stayed as it was, which an Admin or a scan accepted.
     * Later the other one is rewritten with another picture, or deleted.
     *
     * Assertions:
     *
     * The asset of the rewritten one stays at its path, as the path of a changed file says whose it is. The asset of the deleted
     * one has the copy, which has its content, and the copy's former asset is as one whose file is gone.
     *
     * Edge cases:
     *
     * Where the copy appeared as the other one was rewritten, they changed places. An accepted content stays accepted when its
     * file moves.
     */
    val stale = changed("a.png", "A", to = Some("B")).copy(changedAt = Some(indexedAt.plusHours(1)), acceptedChecksum = Some("B"))
    val rewritten = changed("b.png", "B", to = Some("N"))

    relocated(List(stale, rewritten)) shouldBe Nil
    written(List(stale, gone("b.png", "B"))) shouldBe Map(
      "a.png" -> (Some("asset B"), Indexed),
      "b.png" -> (Some("asset A"), Indexed))
    written(List(stale.copy(changedAt = rewritten.changedAt), rewritten)) shouldBe
      Map("a.png" -> (Some("asset B"), Indexed), "b.png" -> (Some("asset A"), Changed))

    val moved = List(stale.copy(goneAt = Some(goneAt)), fresh("c.png", "B"))
    val files = relocated(moved).flatMap(_.files)
    files.map(file => (file.relPath, file.newChecksum, file.isAccepted, file.changedAt)) shouldBe
      List(("c.png", Some("B"), true, stale.changedAt))
  }

  test("A rewritten original that later disappears is matched by its last known content or attributes") {

    /**
     * Setup:
     *
     * Three originals that a scan found changed, and that were then moved: one had been read since, one had not, and of the third
     * two new files have the size and the modified time it was found with.
     *
     * Assertions:
     *
     * The first has the new file with its new content, the second the one with its size and time, and each is still remembered as
     * changed, with the checksum of the content its asset was made from. Which of the two the third is cannot be told.
     */
    def moved(file: ExternalFile, content: String) =
      file.copy(goneAt = Some(goneAt), sizeBytes = sizeOf(content), modifiedAt = content.head.toLong)
    val memory = List(
      moved(changed("a.png", "A", to = Some("X")), "X"),
      fresh("Moved/a.png", "X"),
      moved(changed("b.png", "B", to = None), "Y"),
      fresh("Moved/b.png", "Y"),
      moved(changed("c.png", "C", to = None), "Z"),
      fresh("Moved/c.png", "Z"),
      fresh("Moved/d.png", "Z").copy(checksum = Some("z"))
    )

    written(memory) shouldBe Map(
      "Moved/a.png" -> (Some("asset A"), Changed),
      "Moved/b.png" -> (Some("asset B"), Changed),
      "c.png" -> (Some("asset C"), Changed),
      "Moved/c.png" -> (None, Seen),
      "Moved/d.png" -> (None, Seen)
    )
    relocated(memory).flatMap(_.files).map(file => (file.checksum, file.newChecksum)).toSet shouldBe
      Set((Some("A"), Some("X")), (Some("B"), Some("Y")))
  }

  test("An asset retains its original volume when its replacement on another volume has different content") {

    /**
     * Setup:
     *
     * Two originals are remembered on a volume, "card". The first was found changed and went, and what it had is in a new file on
     * the directory's own volume. The second was overwritten by an original from there.
     *
     * Assertions:
     *
     * Neither asset has a file with its content, so each is remembered with the volume that had it. What the first has at its new
     * place is of another content, and the second is gone.
     *
     * Edge cases:
     *
     * An asset whose content is found on another volume is on that one.
     */
    def onCard(file: ExternalFile) = file.copy(volume = Some("card"))
    def volumes(memory: List[ExternalFile]) =
      relocated(memory).flatMap(_.files).filter(_.isOriginal).map(file => (file.assetId.get, file.relPath, file.volume)).toSet

    volumes(List(onCard(changed("card/a.png", "A", to = Some("X")).copy(goneAt = Some(goneAt))), fresh("a.png", "X"))) shouldBe
      Set(("asset A", "a.png", Some("card")))
    volumes(List(gone("c.png", "C"), onCard(changed("card/b.png", "B", to = Some("C"))))) shouldBe
      Set(("asset C", "card/b.png", Some("card")), ("asset B", "c.png", Some("card")))
    volumes(List(onCard(gone("card/a.png", "A")), fresh("a.png", "A"))) shouldBe Set(("asset A", "a.png", None))
  }

  test("A case-only rename keeps the same file identity after a rewrite unless there are two candidates") {

    /**
     * Setup:
     *
     * Three originals are gone. A new file of another content has the path of the first in another case, two have that of the
     * second, and the one with that of the third is of a kind that no import takes.
     *
     * Assertions:
     *
     * The first asset has the new file, as one that changed. The others stay as they are.
     */
    val memory = List(
      gone("Trips/A.PNG", "A"),
      fresh("trips/a.png", "X"),
      gone("B.png", "B"),
      fresh("b.png", "Y"),
      fresh("b.PNG", "Z"),
      gone("C.png", "C"),
      fresh("c.png", "T").copy(state = Final)
    )

    written(memory) shouldBe Map(
      "trips/a.png" -> (Some("asset A"), Changed),
      "B.png" -> (Some("asset B"), Indexed),
      "b.png" -> (None, Seen),
      "b.PNG" -> (None, Seen),
      "C.png" -> (Some("asset C"), Indexed),
      "c.png" -> (None, Final)
    )
  }

  test("Renaming a directory tree relocates every original individually") {

    /**
     * Setup:
     *
     * 5,000 originals are gone, and as many new files have their contents in a directory of another name.
     *
     * Assertions:
     *
     * Every asset has its file there, and each move can be written without the others.
     */
    val contents = (1 to 5000).map(n => s"${('A' + n % 26).toChar}$n")
    val memory = contents.toList.flatMap(content => List(gone(s"Old/$content.png", content), fresh(s"New/$content.png", content)))

    val relocations = relocated(memory)
    relocations should have size 5000
    relocations.flatMap(_.moves).forall(move => move.to == move.from.replace("Old/", "New/")) shouldBe true
  }
}
