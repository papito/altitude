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

  /** An asset's original that is gone */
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

  /** `copied` are the contents that assets have whose originals are in no External folder */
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

  test("An asset goes with its original to the path where the content is found") {

    /**
     * Setup:
     *
     * Two originals are gone, one renamed and one moved to another directory, where both are found as new files. A third is where
     * it was.
     *
     * Assertions:
     *
     * Each of the two assets has the file of its content for its original, as it was, and nothing is remembered at the old paths.
     * The moves say from where to where. The third is not in any.
     *
     * Edge cases:
     *
     * The file is remembered since its original was first found, and as found at its path when it was.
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

  test("Nothing moves while every original is there, whatever else has its content") {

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

  test("An asset goes with its picture that was renamed for another to take its name, but not with a copy a program left") {

    /**
     * Setup:
     *
     * An original that is another picture now, while a file that came with that has its content. Then the same where it is the
     * same picture still, with other metadata.
     *
     * Assertions:
     *
     * In the first case the asset has the file with its content, and the one at its old path is like any that is new, with its
     * content known. In the second nothing is written: the path says which of the two is the asset's.
     */
    val another = List(changed("a.png", "A", to = Some("N")), fresh("a-old.png", "A"))
    written(another) shouldBe Map("a-old.png" -> (Some("asset A"), Indexed), "a.png" -> (None, Seen))
    val freed = relocated(another).flatMap(_.files).find(_.relPath == "a.png").get
    (freed.checksum, freed.newChecksum, freed.isSamePicture) shouldBe (Some("N"), None, None)

    relocated(List(changed("a.png", "A", to = Some("N"), isSamePicture = true), fresh("a.png_original", "A"))) shouldBe Nil
  }

  test("An asset whose file was overwritten by a copy of another asset's goes to any file that has its content") {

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

  test("What is known of a rewritten original goes with its asset, and an asset whose refresh was cut off is refreshed there") {

    /**
     * Setup:
     *
     * An original that has the same picture with other metadata, and went, and is found at another path. Then one whose refresh
     * was cut off as it wrote, and that is found at another path with the content its asset was made from.
     *
     * Assertions:
     *
     * The first is changed at its new path, the same picture still. The second is too, though the content is its asset's: what
     * the store has of the asset may be of another one. It is known to be cut off there too, and whether the picture is the same
     * is to be looked at again.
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

  test("Of several files with the content, the one whose path is most like the old one is it") {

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

  test("A copy that was there before becomes the original only once the first is surely gone") {

    /**
     * Setup:
     *
     * An original that is gone, and a copy of it that was found when it was still there.
     *
     * Assertions:
     *
     * While it is not sure that the original is gone, as where a program is saving it, nothing moves. Then the copy is the
     * original. A file that was found only since is so at once.
     */
    val memory = List(gone("a.png", "A"), older("copy.png", "A"))

    written(memory, isSure = false) shouldBe Map("a.png" -> (Some("asset A"), Indexed), "copy.png" -> (None, Duplicate))
    written(memory) shouldBe Map("copy.png" -> (Some("asset A"), Indexed))
    written(gone("a.png", "A") :: fresh("new.png", "A") :: Nil, isSure = false) shouldBe
      Map("new.png" -> (Some("asset A"), Indexed))
  }

  test("Files that change names with each other take their assets along") {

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

  test("An original that another was moved over is gone from the place that the other left") {

    /**
     * Setup:
     *
     * An original was moved over another one, whose content is then nowhere.
     *
     * Assertions:
     *
     * The first asset has the file. The second is not lost with that: it is remembered as gone at the path that the first came
     * from, since now, with the size of its own content and no modified time that a file has, and with when its content was lost.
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

  test("An asset whose place another took has what is now at the other's, where a new file is there") {

    /**
     * Setup:
     *
     * An original was moved over another one, whose content is then nowhere, and a new file put where the first was. Then the
     * same where the content of the second is found as a new file.
     *
     * Assertions:
     *
     * The first asset has the file with its content. The second is the asset of the file at the first one's path, as one that has
     * changed, with the new content for its own. Where its content is found it has that file instead, and the new file is one
     * like any that is found for the first time, whose content is known.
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

  test(
    "An original that was rewritten stays at its path though a copy of what it was lies over another one's file since before") {

    /**
     * Setup:
     *
     * An original was overwritten by a copy of another one, and its asset stayed as it was, which an Admin or a scan accepted.
     * Later the other one is rewritten with another picture, or deleted.
     *
     * Assertions:
     *
     * The asset of the one that is rewritten stays its path's, as a file that was changed says whose it is by its path. The one
     * that is deleted has the copy, which is its content, and the asset of that file is as one whose file is gone.
     *
     * Edge cases:
     *
     * Where the copy came as the other one was rewritten, they changed places. What was accepted of a content goes with the
     * asset.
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

  test("An original that changed and then went is found by what it had last") {

    /**
     * Setup:
     *
     * Three originals that a scan found changed, and that were then moved: one had been read since, one had not, and of the third
     * two new files have the size and the modified time it was found with.
     *
     * Assertions:
     *
     * The first is the new file of its new content, the second the one of its size and time, and each is remembered as changed
     * still, with the checksum of the content its asset was made from. It is not told which of the two the third is.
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

  test("What an asset was made from stays on its volume, where the file that is its original now is on another") {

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

  test("A file renamed in case alone is the same one though it was rewritten, unless there are two") {

    /**
     * Setup:
     *
     * Two originals are gone, and a new file of another content has the path of the first but for case. Two have that of the
     * second, and one of a third original's path is of a kind that no import takes.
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

  test("A whole tree that is renamed is as many relocations, each of its own") {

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
