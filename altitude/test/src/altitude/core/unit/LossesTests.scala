package altitude.core.unit

import altitude.test.TestFocus
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.LocalDateTime
import org.scalatest.DoNotDiscover
import org.scalatest.funsuite
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Const
import altitude.core.models.ClosedDirectory
import altitude.core.models.ExternalFile
import altitude.core.models.ExternalFileState
import altitude.core.models.ExternalFileState.*
import altitude.core.models.ExternalFolder
import altitude.core.models.HoldReason
import altitude.core.models.Removals
import altitude.core.models.WindowOpen
import altitude.core.service.scan.DirectoryWalk.Found
import altitude.core.service.scan.DirectoryWalk.Unsure
import altitude.core.service.scan.DirectoryWalk.Walked
import altitude.core.service.scan.Losses
import altitude.core.service.scan.Losses.Decision

/**
 * What is decided on files that are gone from an External folder's directory, from what is remembered of it and a walk of it
 * alone. The originals of a test are in "Photos", 100 of them where it names no number, and were found a month before. In each
 * test the walk began at `now`, and a file that is gone was so since long enough to be taken for gone, unless the test says when.
 */
@DoNotDiscover class LossesTests extends funsuite.AnyFunSuite with TestFocus {
  private val C = Const.ExternalFolder
  private val now = LocalDateTime.of(2026, 5, 1, 12, 0)
  private val aMonthAgo = now.minusMonths(1)
  private val sinceAWhile = now.minusSeconds(Const.ExternalFolder.GONE_REST_SECONDS.toLong)
  private val sinceADay = now.minusHours(Const.ExternalFolder.DOUBT_HOURS.toLong)

  /** An original, whose content no other file has and whose size is its own */
  private def original(n: Int): ExternalFile =
    ExternalFile(
      id = Some(s"original $n"),
      externalFolderId = "archive",
      relPath = s"Photos/$n.png",
      sizeBytes = 1000L + n,
      modifiedAt = n.toLong,
      foundAt = Some(aMonthAgo),
      checksum = Some(s"content $n"),
      state = Indexed,
      assetId = Some(s"asset $n"),
      createdAt = Some(aMonthAgo)
    )

  private def originals(count: Int = 100): List[ExternalFile] = (1 to count).toList.map(original)

  /** A file that is no asset's original */
  private def other(name: String, size: Long, state: ExternalFileState, foundAt: LocalDateTime = aMonthAgo): ExternalFile =
    ExternalFile(
      id = Some(name),
      externalFolderId = "archive",
      relPath = name,
      sizeBytes = size,
      modifiedAt = 5L,
      foundAt = Some(foundAt),
      checksum = None,
      state = state,
      createdAt = Some(foundAt)
    )

  extension (files: List[ExternalFile])
    /** The first of them are gone */
    private def without(count: Int, since: LocalDateTime = sinceAWhile): List[ExternalFile] =
      files.take(count).map(_.copy(goneAt = Some(since))) ::: files.drop(count)

  private def found(file: ExternalFile): Found =
    Found(file.relPath, Path.of(file.relPath), file.sizeBytes, FileTime.fromMillis(file.modifiedAt), file.volume)

  private def losses(
      memory: List[ExternalFile],
      new_ : List[Found] = Nil,
      heldUpTo: Option[LocalDateTime] = None,
      mounts: Set[String] = Set.empty,
      unlisted: Set[String] = Set.empty,
      taken: Set[String] = Set.empty,
      closed: List[ClosedDirectory] = Nil,
      removedLately: Removals = Removals(),
      sizeOf: ExternalFile => Long = _.sizeBytes,
      isPathUnproven: Boolean = false,
      notFound: Set[String] = Set.empty): Losses =
    Losses(
      memory,
      Walked(
        files = memory.filter(file => file.goneAt.isEmpty && !notFound.contains(file.relPath)).map(found) ::: new_,
        unreadable = Nil,
        tooLong = Nil,
        sameName = Nil,
        own = None,
        isEmpty = false,
        unsure = Unsure(unlisted, Nil, Map.empty),
        mounts = mounts
      ),
      ExternalFolder(
        id = Some("archive"),
        folderId = "top",
        path = "/srv/photos",
        isPathUnproven = isPathUnproven,
        accountId = "admin",
        heldUpTo = heldUpTo),
      sizeOf = sizeOf,
      taken = taken,
      closed = closed,
      removedLately = removedLately,
      walkStarted = now,
      limit = 50
    )

  extension (file: ExternalFile)
    /** The file there with another content, as a scan found at that time and has read, or not read yet with none */
    private def changed(
        at: LocalDateTime = sinceAWhile,
        to: Option[String] = Some("new"),
        isSamePicture: Boolean = false): ExternalFile =
      file.copy(
        state = Changed,
        newChecksum = to,
        isSamePicture = to.map(_ => isSamePicture),
        foundAt = Some(at),
        changedAt = Some(at))

    private def accepted: ExternalFile = file.copy(acceptedChecksum = file.newChecksum)

  private def removed(decision: Decision): Set[String] = decision match {
    case Decision.Remove(files) => files.map(_.persistedId).toSet
    case other => fail(s"$other")
  }

  test("The assets of files that are gone are removed up to half of those there were, and below the limit") {

    /**
     * Setup:
     *
     * 10, 11 and 200 originals, of which some are gone.
     *
     * Assertions:
     *
     * Of 10, 4 and 5 are removed and 6 are held; of 11, 5 are removed and 6 held, which is more than half. Of 200, 49 are removed
     * and 50 held, the limit. With none gone nothing is decided.
     */
    for ((gone, count) <- List(4 -> 10, 5 -> 10, 5 -> 11, 49 -> 200)) withClue(s"$gone of $count: ") {
      removed(losses(originals(count).without(gone)).decision) shouldBe (1 to gone).map(n => s"original $n").toSet
    }
    for ((gone, count) <- List(6 -> 10, 6 -> 11, 50 -> 200, 200 -> 200)) withClue(s"$gone of $count: ") {
      losses(originals(count).without(gone)).decision shouldBe Decision.Hold(sinceAWhile)
    }
    losses(originals()).decision shouldBe Decision.Wait
  }

  test("Files that came since are not among those there were, whatever their number") {

    /**
     * Setup:
     *
     * 5 originals of which 3 are gone, and 40 that were found by the scan that missed those, as of another volume at the path,
     * and have been imported since. Then 40 that were found before.
     *
     * Assertions:
     *
     * The three are most of those there were, so they are held. With the 40 that were there they are removed.
     */
    val three = originals(5).without(3)
    def more(foundAt: LocalDateTime) = (101 to 140).toList.map(original).map(_.copy(createdAt = Some(foundAt)))

    losses(three ::: more(sinceAWhile)).decision shouldBe Decision.Hold(sinceAWhile)
    removed(losses(three ::: more(aMonthAgo)).decision) should have size 3
  }

  test("The files that are no asset's count with the others, and the originals by themselves too") {

    /**
     * Setup:
     *
     * 100 originals and 200 text files. Of the text files 49 are gone, then 50; then 30 of each. Then 10 originals beside the
     * text files, of which 5 are gone, and 6.
     *
     * Assertions:
     *
     * 49 are forgotten, and 50 held, and so are 30 of each. None of the assets is named where the text files alone are gone. Of
     * the 10 originals 5 are removed, and 6 are held: they are few of all files, and most of the assets.
     */
    val texts = (1 to 200).toList.map(n => other(s"$n.txt", size = 5000L + n, Final).copy(checksum = Some(s"text $n")))

    removed(losses(originals() ::: texts.without(49)).decision) shouldBe (1 to 49).map(n => s"$n.txt").toSet
    losses(originals() ::: texts.without(50)).decision shouldBe Decision.Hold(sinceAWhile)
    losses(originals().without(30) ::: texts.without(30)).decision shouldBe Decision.Hold(sinceAWhile)

    removed(losses(originals(10).without(5) ::: texts).decision) should have size 5
    losses(originals(10).without(6) ::: texts).decision shouldBe Decision.Hold(sinceAWhile)
  }

  test("A file is taken for gone only once it has been for a while, and then not while more are going") {

    /**
     * Setup:
     *
     * Originals that are gone for a moment less than the rest; 20 that are gone for long enough, beside 10 and beside 30 that
     * went a moment ago.
     *
     * Assertions:
     *
     * The first are left alone. The 20 are removed beside the 10, which are not, and wait beside the 30, with which they are as
     * many as the limit.
     */
    losses(originals().without(3, since = sinceAWhile.plusSeconds(1))).decision shouldBe Decision.Wait

    def going(count: Int) = originals().take(20).without(20) ::: originals().drop(20).without(count, since = now)
    removed(losses(going(10)).decision) shouldBe (1 to 20).map(n => s"original $n").toSet
    losses(going(30)).decision shouldBe Decision.Wait
  }

  test("A file that may be the one that is gone keeps its asset, until a day has passed") {

    /**
     * Setup:
     *
     * An original is gone, and one file is there whose content is not known: new to the walk, not read yet, to be retried, an
     * original that changed and was not read, or one that cannot be read, since the original went or since long; each of the size
     * of the original, or at its path but for case.
     *
     * Assertions:
     *
     * Nothing is removed while one of these is there. A day after the original went, an Admin is asked.
     *
     * Edge cases:
     *
     * So it is with a file that has the content, or has the size and was not read, and of which the walk cannot tell this time.
     *
     * A file of another size and path is none of them, and neither is one whose content is known. Beside each of these the asset
     * is removed at once.
     *
     * What is gone and no asset's has nothing to lose, so it is forgotten whatever is there.
     */
    val (size, path) = (original(1).sizeBytes, original(1).relPath)
    val doubts = List[(String, List[ExternalFile], List[Found])](
      ("new", Nil, List(found(other("new.png", size, Seen)))),
      ("not read", List(other("new.png", size, Seen, sinceAWhile)), Nil),
      ("not read since long", List(other("new.png", size, Seen)), Nil),
      ("to be retried", List(other("new.png", size, Retry)), Nil),
      ("cannot be read", List(other("new.png", size, Parked, sinceAWhile)), Nil),
      ("cannot be read since long", List(other("new.png", size, Parked)), Nil),
      ("at its path", List(other(path.toUpperCase, size + 5000, Seen, sinceAWhile)), Nil),
      ("changed original", List(original(500).copy(state = Changed, sizeBytes = size, foundAt = Some(now))), Nil),
      ("the file itself", List(other("new.png", size + 5000, Duplicate).copy(checksum = original(1).checksum)), Nil)
    )
    for ((kind, more, new_) <- doubts) withClue(s"$kind: ") {
      losses(originals().without(1) ::: more, new_).decision shouldBe Decision.Wait
      losses(originals().without(1, since = sinceADay) ::: more, new_).decision shouldBe Decision.Hold(sinceADay)
    }

    for (file <- List(other("new.png", size, Seen), other("new.png", 1L, Duplicate).copy(checksum = original(1).checksum)))
      withClue(s"$file: ") {
        def untold(since: LocalDateTime) =
          losses(originals().without(1, since) :+ file, unlisted = Set("new.png"), notFound = Set("new.png")).decision
        (untold(sinceAWhile), untold(sinceADay)) shouldBe (Decision.Wait, Decision.Hold(sinceADay))
      }

    val others = List(
      other("new.png", size + 5000, Seen),
      other("new.png", size, Final, sinceAWhile).copy(checksum = Some("something else")))
    for (file <- others) withClue(s"$file: ") {
      removed(losses(originals().without(1) ::: List(file)).decision) shouldBe Set("original 1")
    }

    val text = other("text.png", size, Final).copy(modifiedAt = 6L, goneAt = Some(sinceADay))
    removed(losses(originals() ::: List(text, other("new.png", size, Parked))).decision) shouldBe Set("text.png")
  }

  test("What may be on a volume that is away is held, however little it is") {

    /**
     * Setup:
     *
     * 100 originals on the directory's own volume, and 3 on one mounted at "usb", of which all or 2 are gone. Either nothing is
     * mounted at "usb" now, or a volume is. Then an original of the directory's own volume is gone, with a volume mounted over
     * it.
     *
     * Assertions:
     *
     * The three are held whether nothing is mounted there or something that has none of them, and so are the two where nothing
     * is, as then the third was found elsewhere. Where the volume has the third, the two were deleted from it and are removed.
     *
     * Edge cases:
     *
     * A file that was found on the volume since tells nothing: it may be another one's. The one that is mounted over is held.
     */
    val onUsb = (201 to 203).toList.map(original).map(file => file.copy(relPath = s"usb/${file.relPath}", volume = Some("usb")))

    losses(originals() ::: onUsb.without(3)).decision shouldBe Decision.Hold(sinceAWhile)
    losses(originals() ::: onUsb.without(3), mounts = Set("usb")).decision shouldBe Decision.Hold(sinceAWhile)
    val another =
      onUsb.without(3) ::: List(original(300).copy(relPath = "usb/new.png", volume = Some("usb"), foundAt = Some(now)))
    losses(originals() ::: another, mounts = Set("usb")).decision shouldBe Decision.Hold(sinceAWhile)
    losses(originals() ::: onUsb.without(2)).decision shouldBe Decision.Hold(sinceAWhile)
    removed(losses(originals() ::: onUsb.without(2), mounts = Set("usb")).decision) shouldBe Set("original 201", "original 202")

    losses(originals().without(1), mounts = Set("Photos")).decision shouldBe Decision.Hold(sinceAWhile)
  }

  test("Originals with another content are held like files that are gone, until an Admin takes them as they are") {

    /**
     * Setup:
     *
     * 100 originals, of which 49 and 50 have another content now, or 30 while 20 others are gone.
     *
     * Assertions:
     *
     * 49 are not held. 50 are, and the 20 with the 30. Once an Admin has said that those which changed by then are to be taken as
     * they are, none is held, and the 20 are removed.
     *
     * Edge cases:
     *
     * Ones that were accepted with another content than they have now are held, and so are those that were accepted and are not
     * read yet with what they have now: those hold nothing, but nothing is removed beside as many. One that was given up counts
     * for nothing, as nothing is done with it.
     */
    def changed(count: Int, to: Option[String] = Some("new")) = originals().takeRight(count).map(_.changed(to = to))
    def rest(count: Int) = originals().dropRight(count)

    losses(rest(49) ::: changed(49)).decision shouldBe Decision.Wait
    losses(rest(50) ::: changed(50)).decision shouldBe Decision.Hold(now)
    losses(rest(30).without(20) ::: changed(30)).decision shouldBe Decision.Hold(sinceAWhile)
    losses(rest(50) ::: changed(50).map(_.accepted)).decision shouldBe Decision.Wait
    removed(losses(rest(30).without(20) ::: changed(30).map(_.accepted)).decision) should have size 20
    val changedAgain = changed(50).map(_.accepted.copy(newChecksum = Some("newer")))
    losses(rest(50) ::: changedAgain).decision shouldBe Decision.Hold(now)
    losses(rest(30).without(20) ::: changed(30).map(_.accepted.copy(newChecksum = None))).decision shouldBe Decision.Wait
    val givenUp = changed(50).map(_.copy(attempts = Const.ExternalFolder.MAX_ATTEMPTS))
    losses(rest(50) ::: givenUp).decision shouldBe Decision.Wait
    removed(losses(rest(50).without(20) ::: givenUp).decision) should have size 20

    losses(rest(50) ::: changed(50, to = None)).decision shouldBe Decision.Wait
    losses(rest(30).without(20) ::: changed(30, to = None)).decision shouldBe Decision.Wait
    losses(rest(30).without(20, since = sinceADay) ::: changed(30, to = None)).decision shouldBe Decision.Hold(sinceADay)
  }

  test("Originals that are the same pictures with other metadata hold nothing, however many, and are refreshed at once") {

    /**
     * Setup:
     *
     * 100 originals, each with other metadata alone, as a program that writes tags leaves a library. Then 60 of them so, while
     * the other 40 have another picture; and all of them so while 49 other files are gone, or 60 were held before.
     *
     * Assertions:
     *
     * None is held, and the assets of all are to be refreshed. The 40 with another picture are as many as if they were alone:
     * below the limit and not most, so they are refreshed too, and with 10 more they are held. What is gone beside them is
     * removed or held as without them, and they are refreshed either way.
     */
    def samePicture(files: List[ExternalFile]) =
      files.map(file => file.changed(at = now, to = Some(s"new $file"), isSamePicture = true))
    def another(files: List[ExternalFile]) =
      samePicture(files).map(_.copy(isSamePicture = Some(false)))

    val all = losses(samePicture(originals()))
    all.decision shouldBe Decision.Wait
    all.toRefresh should have size 100
    losses(samePicture(originals().take(60)) ::: another(originals().drop(60))).toRefresh should have size 100
    val many = losses(samePicture(originals().take(50)) ::: another(originals().drop(50)))
    many.decision shouldBe Decision.Hold(now)
    many.toRefresh should have size 50

    val others = (101 to 160).toList.map(original)
    val gone = losses(samePicture(originals()) ::: others.without(49))
    removed(gone.decision) should have size 49
    gone.toRefresh should have size 100
    losses(samePicture(originals()) ::: others.without(60), heldUpTo = Some(sinceAWhile)).toRefresh should have size 100
  }

  test("An asset is refreshed only from a file that was read and can be, and not while it may be held or have moved") {

    /**
     * Setup:
     *
     * 100 originals, one of which has another picture now. In each case one thing more is so: it was not read yet; it failed all
     * of its attempts; another asset has its content; 49 other files are gone; or the External folder is on a Removal hold. Then
     * a file is there that was found since, has the size of the old content and was not read yet.
     *
     * Assertions:
     *
     * Alone it is refreshed. It is not in any of the other cases, but on a hold once an Admin has said that it is to be taken as
     * it is. While a file that may be what it was is not read, it waits, for a day at most; one that was there before holds
     * nothing up.
     *
     * Edge cases:
     *
     * Of three files that have one content now, the first by its path alone is refreshed.
     */
    def one(isSamePicture: Option[Boolean] = Some(false), attempts: Int = 0, at: LocalDateTime = sinceAWhile) =
      original(100)
        .changed(at, to = isSamePicture.map(_ => "new"), isSamePicture.contains(true))
        .copy(attempts = attempts, sizeBytes = 7L)
    def refreshed(memory: List[ExternalFile], heldUpTo: Option[LocalDateTime] = None, taken: Set[String] = Set.empty) =
      losses(
        memory,
        heldUpTo = heldUpTo,
        taken = taken,
        sizeOf = file => if (file.state == Changed) 1100L else file.sizeBytes).toRefresh
        .map(_.relPath)
    val rest = originals().dropRight(1)
    val it_ = List("Photos/100.png")

    refreshed(rest :+ one()) shouldBe it_
    refreshed(rest :+ one(isSamePicture = None)) shouldBe Nil
    refreshed(rest :+ one(attempts = Const.ExternalFolder.MAX_ATTEMPTS)) shouldBe Nil
    refreshed(rest :+ one(), taken = Set("new")) shouldBe Nil
    refreshed(rest.without(49) :+ one()) shouldBe Nil
    refreshed(rest.without(48) :+ one()) shouldBe it_
    refreshed(rest.without(1) :+ one(), heldUpTo = Some(sinceAWhile)) shouldBe Nil
    refreshed(rest.without(1) :+ one().accepted, heldUpTo = Some(sinceAWhile)) shouldBe it_
    refreshed(originals().drop(3) ::: originals().take(3).map(_.changed())) shouldBe List("Photos/1.png")

    val unread = other("renamed.png", size = 1100L, Seen, foundAt = now)
    refreshed(rest :+ one() :+ unread) shouldBe Nil
    refreshed(rest :+ one(isSamePicture = Some(true)) :+ unread) shouldBe it_
    refreshed(rest :+ one(at = sinceADay) :+ unread) shouldBe it_
    refreshed(rest :+ one() :+ unread.copy(createdAt = Some(aMonthAgo))) shouldBe it_
  }

  test("Where an edit has led to a directory that may be the wrong one, whatever is lost is for an Admin to decide on") {

    /**
     * Setup:
     *
     * 100 originals after an edit of the path. One of them is gone, since a while or just now; or one has another picture now; or
     * one is the same picture with other metadata, alone or beside one that is gone; or the walk cannot tell of one.
     *
     * Assertions:
     *
     * The directory is whole where every original is there with its picture, and then all goes as after no edit: a file that is
     * no asset's and is gone is forgotten. It is not whole in any other case. The one that is gone for a while is held and so is
     * the one with another picture, and one that is gone just now removes nothing. No asset is refreshed from such a directory,
     * also not for metadata, but where an Admin has said that the file is to be taken as it is.
     *
     * Edge cases:
     *
     * One that was given up says nothing, as long as it is there. Where no file is an original, or each was given up, all the
     * others have to be there.
     */
    def changed(isSamePicture: Boolean) = original(100).changed(isSamePicture = isSamePicture)
    val rest = originals().dropRight(1)
    def edited(memory: List[ExternalFile], notFound: Set[String] = Set.empty) =
      losses(memory, isPathUnproven = true, notFound = notFound)

    val notes = other("notes.txt", size = 7L, Final)
    val whole = edited(originals() ::: List(notes).without(1))
    (whole.isWhole, removed(whole.decision)) shouldBe (true, Set("notes.txt"))
    val tagged = edited(rest :+ changed(isSamePicture = true))
    (tagged.isWhole, tagged.decision, tagged.toRefresh.map(_.relPath)) shouldBe (true, Decision.Wait, List("Photos/100.png"))

    val gone = edited(originals().without(1))
    (gone.isWhole, gone.decision) shouldBe (false, Decision.Hold(sinceAWhile))
    removed(losses(originals().without(1)).decision) should have size 1
    edited(originals().without(1, since = now)).decision shouldBe Decision.Wait
    edited(originals(), notFound = Set("Photos/1.png")).isWhole shouldBe false

    val another = edited(rest :+ changed(isSamePicture = false))
    (another.isWhole, another.decision, another.toRefresh) shouldBe (false, Decision.Hold(now), Nil)
    val accepted = edited(rest :+ changed(isSamePicture = false).accepted)
    (accepted.isWhole, accepted.decision, accepted.toRefresh) should matchPattern { case (true, Decision.Wait, List(_)) => }
    edited(rest.without(1) :+ changed(isSamePicture = true)).toRefresh shouldBe Nil
    edited(rest.without(1) :+ changed(isSamePicture = false).accepted).toRefresh should have size 1

    val givenUp = changed(isSamePicture = false).copy(attempts = Const.ExternalFolder.MAX_ATTEMPTS)
    edited(rest :+ givenUp).isWhole shouldBe true
    edited(rest :+ givenUp, notFound = Set("Photos/100.png")).isWhole shouldBe false
    edited(List(givenUp, notes).without(0)).isWhole shouldBe true
    edited(List(givenUp, notes.copy(goneAt = Some(now)))).isWhole shouldBe false

    edited(List(notes)).isWhole shouldBe true
    edited(List(notes, other("gone.txt", size = 8L, Final)).without(1)).isWhole shouldBe false
  }

  test("An original that was overwritten by a copy of another asset's keeps its asset as it was") {

    /**
     * Setup:
     *
     * 100 originals, of which some have the content of other assets now.
     *
     * Assertions:
     *
     * Nothing is removed for that, and no asset is refreshed, as a content has one asset. Up to 49 are to be taken as they are,
     * and count no more with what changes after. With 50 an Admin is asked, and nothing is settled until then.
     *
     * Edge cases:
     *
     * Nothing is settled either on a hold, on a path that is not proven, or where the volume that had the file may be away. One
     * that was settled is refreshed once its content is no other asset's any more.
     */
    def copies(count: Int) = originals().take(count).map(file => file.changed(to = Some(s"copied ${file.relPath}")))
    def rest(count: Int) = originals().drop(count)
    val taken = copies(100).flatMap(_.newChecksum).toSet

    val few = losses(copies(49) ::: rest(49), taken = taken)
    (few.decision, few.toRefresh, few.toAccept.size) shouldBe (Decision.Wait, Nil, 49)
    val many = losses(copies(50) ::: rest(50), taken = taken)
    (many.decision, many.toRefresh, many.toAccept) shouldBe (Decision.Hold(now), Nil, Nil)
    val settled = losses(copies(50).map(_.accepted) ::: rest(50).take(40) ::: rest(90).map(_.changed()), taken = taken)
    (settled.decision, settled.toRefresh.size, settled.toAccept) shouldBe (Decision.Wait, 1, Nil)
    losses(copies(1).map(_.accepted) ::: rest(1)).toRefresh should have size 1

    losses(copies(1) ::: rest(1).without(1), heldUpTo = Some(sinceAWhile), taken = taken).toAccept shouldBe Nil
    losses(copies(1) ::: rest(1), isPathUnproven = true, taken = taken).toAccept shouldBe Nil
    losses(copies(1).map(_.copy(volume = Some("usb"))) ::: rest(1), taken = taken).toAccept shouldBe Nil
  }

  test("The files of another volume at the place of one that is away are held, however few they are") {

    /**
     * Setup:
     *
     * 100 originals on the directory's own volume, and 4 on one mounted at "usb", three of which have another picture now. What
     * is at "usb" now is a volume that has the fourth as it was, or one that has not, or none.
     *
     * Assertions:
     *
     * With the fourth there the three were edited, and are refreshed. In the other cases they are held, and none is refreshed.
     *
     * Edge cases:
     *
     * So it stays though one of them is rewritten once more, and though a file of the other volume has been found since the first
     * of them changed: it is no evidence of the one that was there before. One with the same picture is refreshed all the same.
     */
    val usb = (201 to 204).toList.map(original).map(file => file.copy(relPath = s"usb/${file.relPath}", volume = Some("usb")))
    val edited = usb.take(3).map(file => file.changed(to = Some(s"new $file")))
    def now_(files: List[ExternalFile], mounts: Set[String] = Set("usb")) = losses(originals() ::: files, mounts = mounts)

    val here = now_(edited :+ usb(3))
    (here.decision, here.toRefresh.size, here.isToAskOfRewritten) shouldBe (Decision.Wait, 3, false)
    val later = original(300).copy(relPath = "usb/more.png", volume = Some("usb"), foundAt = Some(sinceAWhile))
    val again = edited.take(2) :+ edited(2).copy(foundAt = Some(now), newChecksum = Some("newer"))
    for ((files, mounts) <- List(edited -> Set("usb"), (edited :+ usb(3)) -> Set.empty, (again :+ later) -> Set("usb")))
      withClue(s"${files.size} files, mounted $mounts: ") {
        val swapped = now_(files, mounts)
        (swapped.decision, swapped.toRefresh, swapped.isToAskOfRewritten) shouldBe (Decision.Hold(now), Nil, true)
      }
    now_(edited.map(_.copy(isSamePicture = Some(true)))).toRefresh should have size 3
  }

  test("What the scans of a day removed unasked counts with what is gone now") {

    /**
     * Setup:
     *
     * 160 originals, 10 of which are gone, where the scans of the last day removed 39, 40 and none. Then 4 of 14, where they
     * removed 6, which were found at the same time; and 5 where they removed as many.
     *
     * Assertions:
     *
     * With 39 the 10 are removed, with 40 they are as many as the limit and held. The 4 and the 6 are half of the 20 there were,
     * and are removed; with 5 they are more, and held.
     *
     * Edge cases:
     *
     * Files that came since the first of those removed went are not among those there were. Originals with another picture alone
     * are no removal, so what was removed counts for nothing with them. The files that were no asset's count by themselves.
     */
    def lately(assets: Int, files: Int = 0, since: LocalDateTime = sinceADay) =
      Removals(assets, assets + files, Some(since))

    removed(losses(originals(160).without(10), removedLately = lately(39)).decision) should have size 10
    losses(originals(160).without(10), removedLately = lately(40)).decision shouldBe Decision.Hold(sinceAWhile)
    removed(losses(originals(160).without(10)).decision) should have size 10
    losses(originals(160).without(10), removedLately = lately(1, files = 39)).decision shouldBe Decision.Hold(sinceAWhile)

    removed(losses(originals(14).without(4), removedLately = lately(6)).decision) should have size 4
    losses(originals(14).without(5), removedLately = lately(6)).decision shouldBe Decision.Hold(sinceAWhile)
    val since = originals(14).without(4) ::: (101 to 140).toList.map(original).map(_.copy(createdAt = Some(sinceADay)))
    losses(since, removedLately = lately(7)).decision shouldBe Decision.Hold(sinceAWhile)

    val rewritten = originals(14).take(2).map(file => file.changed(to = Some(s"new $file"))) ::: originals(14).drop(2)
    val edited = losses(rewritten, removedLately = lately(49))
    (edited.decision, edited.toRefresh.size) shouldBe (Decision.Wait, 2)
    losses(originals(160).without(10)).removalOf(originals(160).without(10).take(10) :+ other("1.txt", 1L, Final)) shouldBe
      Removals(assets = 10, files = 11, lostSince = Some(sinceAWhile))
  }

  test("A file that may have been another one until a moment ago is missed from then on") {

    /**
     * Setup:
     *
     * An original that is gone for an hour, and that may have been at another path until a moment ago, or until as long ago as a
     * file rests.
     *
     * Assertions:
     *
     * It is left alone in the first case, and removed in the second.
     *
     * Edge cases:
     *
     * Where a file that is not read yet may be it, and changes before every scan, an Admin is asked once it is gone for a day.
     */
    def maybeSeen(at: LocalDateTime, since: LocalDateTime = now.minusHours(1), more: List[ExternalFile] = Nil) =
      losses(originals().without(1, since).map(file => file.copy(maybeSeenAt = file.goneAt.map(_ => at))) ::: more)

    maybeSeen(now.minusSeconds(1)).decision shouldBe Decision.Wait
    removed(maybeSeen(sinceAWhile).decision) shouldBe Set("original 1")

    val restless = List(other("restless.db", original(1).sizeBytes, Seen, foundAt = now))
    maybeSeen(now, more = restless).decision shouldBe Decision.Wait
    maybeSeen(now, since = sinceADay, more = restless).decision shouldBe Decision.Hold(sinceADay)
  }

  test("A file that may have been moved to where the server cannot look is not removed unasked") {

    /**
     * Setup:
     *
     * Two originals are gone, one for an hour and one for a while, and a directory cannot be listed. It was found so before the
     * first of them went, between the two, with the second, or after both.
     *
     * Assertions:
     *
     * Found so before a file went, it keeps the asset of none. Found so since, it does: the first's where it was found between
     * the two, and both where it was found with the second or after. An Admin is asked once such a file was gone for a day.
     *
     * Edge cases:
     *
     * Another original that went as the directory was found so had been overwritten with the content of the first. So that may be
     * there by the other one, though its own file went later, and the assets of both stay.
     *
     * Where as many are gone as an Admin is asked of, they are at once. On a hold, an Admin's removal leaves such a file for a
     * day from when the directory was found so.
     */
    val both = originals().without(1, since = now.minusHours(1)) match {
      case first :: second :: rest => first :: second.copy(goneAt = Some(sinceAWhile)) :: rest
      case _ => Nil
    }
    def closed(at: LocalDateTime) = List(ClosedDirectory("lost+found", 1L, aMonthAgo), ClosedDirectory("private", 2L, at))

    removed(losses(both, closed = closed(now.minusHours(2))).decision) shouldBe Set("original 1", "original 2")
    removed(losses(both, closed = closed(now.minusMinutes(30))).decision) shouldBe Set("original 2")
    for (at <- List(sinceAWhile, now)) losses(both, closed = closed(at)).decision shouldBe Decision.Wait
    losses(originals().without(1, since = sinceADay), closed = closed(now)).decision shouldBe Decision.Hold(sinceADay)

    val twoHours = now.minusHours(2)
    val copy = original(0).changed(at = now.minusHours(3), to = original(1).checksum).copy(goneAt = Some(twoHours))
    losses(copy :: originals().without(1, since = now.minusHours(1)), closed = closed(twoHours)).decision shouldBe Decision.Wait

    val many = losses(originals().without(60), closed = closed(now))
    many.decision shouldBe Decision.Hold(sinceAWhile)
    many.whyKept(original(1).copy(goneAt = Some(sinceAWhile))).map(_.message) shouldBe Some(C.KEPT_CLOSED.format("private"))
    losses(originals().without(60, since = sinceADay), closed = closed(sinceADay))
      .whyKept(original(1).copy(goneAt = Some(sinceADay))) shouldBe None
  }

  test("A Removal hold lasts while a file that it holds is gone, and holds what goes meanwhile") {

    /**
     * Setup:
     *
     * An External folder on hold since an hour, with 60 files gone by then; then with one of them left; then with one whose
     * directory cannot be listed now. Another file went a while ago, and one a moment ago.
     *
     * Assertions:
     *
     * The hold stays with one file as with 60, and the one that cannot be told of. It takes in the file that went a while ago,
     * not the other. With none of its files gone any more it is over, and the file that went a while ago is removed as ever.
     */
    val held = now.minusHours(1)
    val later = originals().drop(90).without(1) ::: Nil
    val sinceAMoment = originals().take(1).map(_.copy(goneAt = Some(now.minusSeconds(1))))
    def rest(count: Int) = originals().slice(1, 90).without(count, since = held)

    for (count <- List(60, 1)) withClue(s"$count: ") {
      val now_ = losses(sinceAMoment ::: rest(count) ::: later, heldUpTo = Some(held))
      now_.held should have size count
      now_.decision shouldBe Decision.Hold(sinceAWhile)
    }
    val unlisted =
      losses(rest(1) ::: originals().take(1) ::: originals().drop(90), heldUpTo = Some(held), unlisted = Set("Photos"))
    unlisted.decision shouldBe Decision.Hold(held)

    val over = losses(rest(0) ::: originals().take(1) ::: later, heldUpTo = Some(held))
    over.held shouldBe Nil
    removed(over.decision) shouldBe Set("original 91")
  }

  test("A held file stays though an Admin asks, where the walk cannot tell of it or a file may be it, and says why") {

    /**
     * Setup:
     *
     * An External folder on hold with 60 files gone. Then it cannot be told of their directory; a file of the size of one was
     * found an hour ago and cannot be read; it was found two days ago; it was there for two days and changed an hour ago; the
     * walk finds one of that size for the first time; one was found two days ago and no scan has run since that could read it;
     * and the content of one is found elsewhere, for two days.
     *
     * Assertions:
     *
     * Alone each can be removed, and so it can beside the file that could not be read for two days, as no scan is going to tell
     * what it has. In each other case the one of the 60 stays, with the reason, and the others can be removed, but where it
     * cannot be told of their directory.
     */
    val memory = originals().without(60)
    def kept(more: List[ExternalFile] = Nil, new_ : List[Found] = Nil, unlisted: Set[String] = Set.empty): List[String] = {
      val held = losses(memory ::: more, new_, heldUpTo = Some(sinceAWhile), unlisted = unlisted)
      held.held should have size 60
      val reasons = held.held.map(held.whyKept(_).map(_.message))
      if (unlisted.isEmpty) reasons.tail.flatten shouldBe Nil else reasons.distinct should have size 1
      reasons.head.toList
    }
    val double = other("double.png", original(1).sizeBytes, Parked, foundAt = now.minusHours(1))
    val twoDaysAgo = Some(now.minusDays(2))

    kept() shouldBe Nil
    kept(List(double.copy(foundAt = twoDaysAgo, createdAt = twoDaysAgo))) shouldBe Nil
    kept(unlisted = Set("Photos")) shouldBe List(C.KEPT_UNTOLD)
    kept(List(double)) shouldBe List(C.KEPT_UNREAD.format("double.png"))
    kept(List(double.copy(createdAt = twoDaysAgo))) shouldBe List(C.KEPT_UNREAD.format("double.png"))
    kept(new_ = List(found(double))) shouldBe List(C.KEPT_UNREAD.format("double.png"))
    for (state <- List(Seen, Retry))
      kept(List(double.copy(state = state, foundAt = twoDaysAgo))) shouldBe List(C.KEPT_UNREAD.format("double.png"))
    val found_ = double.copy(state = Duplicate, sizeBytes = 1L, checksum = Some("content 1"), foundAt = twoDaysAgo)
    kept(List(found_)) shouldBe List(C.KEPT_FOUND.format("double.png"))
  }

  test("A file that is no asset's is forgotten once it is somewhere else in the directory, and counts for nothing") {

    /**
     * Setup:
     *
     * 100 originals and 80 text files that are gone. 79 are found in another directory: some have been read there, some not, but
     * have the size and the modified time they had.
     *
     * Assertions:
     *
     * The 79 have moved, and the last one alone is lost.
     */
    val texts = (1 to 80).toList.map(n => other(s"Old/$n.txt", size = 5000L + n, Final).copy(checksum = Some(s"text $n")))
    val moved = texts.take(79).zipWithIndex.map {
      (text, n) =>
        val there = text.copy(id = Some(s"new $n"), relPath = s"New/$n.txt", foundAt = Some(sinceAWhile))
        if (n % 2 == 0) there else there.copy(state = Seen, checksum = None)
    }
    val unread = texts.zipWithIndex.map((text, n) => if (n % 2 == 0) text else text.copy(checksum = None, state = Seen))

    val all = losses(originals() ::: unread.without(80) ::: moved)
    all.movedFiles.map(_.persistedId).toSet shouldBe texts.take(79).map(_.persistedId).toSet
    removed(all.decision) shouldBe Set("Old/80.txt")
  }

  test("Why files are on hold is told by the rules that the scans hold them by, and that none of these holds any more") {

    /**
     * Setup:
     *
     * 100 originals with a removal limit of 50. Of them 50 are gone; 20 are, and the scans removed 30 in the last day; 50 have
     * another picture. Then 10 originals, of which 6 are gone, or 5 and the scans removed 3 files with 2 assets, without other
     * files and with 40 of those. Then one is gone, or has another picture, after an edit of the path; and two are gone that were
     * on a volume mounted at "Photos/Card", with nothing else on it, with a file on it that was there before they went, with one
     * that came after, and with the volume not mounted. Last, one alone is gone, or has another picture, with nothing of all
     * that, as where the rest of a hold was decided on: beside files that may be it and files that cannot, and with a directory
     * that could not be looked into since it went, or long before.
     *
     * Assertions:
     *
     * The first three are as many as the limit. Of the 10 originals more than half of the files are lost, and beside the other
     * files more than half of the originals alone. Each rule says how many removals it counted: files, or the assets of the
     * originals. After the edit the reason is the path. The two on the volume are gone with it where nothing that was there
     * before is left, so also beside the file that came later, and where it is not mounted whatever is left. The last has no
     * reason, and only waits for the Admin. It is in doubt where a file is there that may be it: one that was not read and has
     * its size or its name in another case, or one with its content; or where it may be in the directory that cannot be looked
     * into.
     *
     * Edge cases:
     *
     * All that holds is told: many files that are gone from a bare volume after an edit of the path have three reasons. Files
     * that have another picture count no removal, as with none that is gone the rules count none. Whatever the scans would hold
     * has a reason.
     */
    def reasons(
        memory: List[ExternalFile],
        removedLately: Removals = Removals(),
        isPathUnproven: Boolean = false,
        closed: List[ClosedDirectory] = Nil,
        mounts: Set[String] = Set.empty,
        sizeOf: ExternalFile => Long = _.sizeBytes): List[HoldReason] = {
      val lost = losses(
        memory,
        removedLately = removedLately,
        isPathUnproven = isPathUnproven,
        closed = closed,
        mounts = mounts,
        sizeOf = sizeOf)
      val told = lost.reasonsToHold(upTo = now)
      if (lost.decision.isInstanceOf[Decision.Hold]) told should not be empty
      told
    }
    def onCard(files: List[ExternalFile]) = files.map(_.copy(volume = Some("Photos/Card")))

    reasons(originals().without(50)) shouldBe List(HoldReason.AtLimit(0))
    reasons(originals().without(20), Removals(assets = 29, files = 30)) shouldBe List(HoldReason.AtLimit(30))
    reasons(originals().take(50).map(_.changed()) ::: originals().drop(50), Removals(assets = 30, files = 30)) shouldBe
      List(HoldReason.AtLimit(0))

    val others = (1 to 40).toList.map(n => other(s"$n.txt", size = n, Final).copy(checksum = Some(s"text $n")))
    val removed = Removals(assets = 2, files = 3)
    reasons(originals(10).without(6)) shouldBe List(HoldReason.MostFiles(0))
    reasons(originals(10).without(5), removed) shouldBe List(HoldReason.MostFiles(3))
    reasons(originals(10).without(6) ::: others) shouldBe List(HoldReason.MostOriginals(0))
    reasons(originals(10).without(5) ::: others, removed) shouldBe List(HoldReason.MostOriginals(2))

    reasons(originals().without(1), isPathUnproven = true) shouldBe List(HoldReason.PathUnproven)
    reasons(original(1).changed() :: originals().tail, isPathUnproven = true) shouldBe List(HoldReason.PathUnproven)

    val (card, away) = (Set("Photos/Card"), HoldReason.VolumeAway("Photos/Card"))
    val onIt = onCard(originals().take(3).map(file => file.copy(relPath = file.relPath.replace("/", "/Card/"))))
    val (two, third, rest) = (onIt.take(2).without(2), onIt.drop(2), originals().drop(3))
    reasons(two ::: rest, mounts = card) shouldBe List(away)
    reasons(two ::: third ::: rest, mounts = card) shouldBe Nil
    reasons(two ::: third.map(_.copy(foundAt = Some(now))) ::: rest, mounts = card) shouldBe List(away)
    reasons(two ::: third ::: rest) shouldBe List(away)

    val one = originals().without(1)
    reasons(one) shouldBe Nil
    reasons(original(1).changed() :: originals().tail) shouldBe Nil
    for (
      double <- List(
        other("unread.png", size = 1001, Parked),
        other("photos/1.PNG", size = 7, Seen),
        other("copy.png", size = 1001, Duplicate).copy(checksum = Some("content 1")))
    ) reasons(double :: one) shouldBe List(HoldReason.InDoubt)
    val unlike = List(other("a.png", size = 7, Parked), other("b.txt", size = 1001, Final).copy(checksum = Some("a text")))
    reasons(unlike ::: one) shouldBe Nil
    reasons(other("unread.png", size = 50, Seen) :: one, sizeOf = _ => 50) shouldBe List(HoldReason.InDoubt)
    reasons(one, closed = List(ClosedDirectory("Private", look = 1, foundAt = now))) shouldBe List(HoldReason.InDoubt)
    reasons(one, closed = List(ClosedDirectory("lost+found", look = 1, foundAt = aMonthAgo))) shouldBe Nil

    reasons(onIt.without(3) ::: originals(150).drop(3).without(50), isPathUnproven = true, mounts = card) shouldBe
      List(HoldReason.PathUnproven, away, HoldReason.AtLimit(0))
  }

  test("A hold for a drive that is mounted over the files, or for files that may be more yet, says so") {

    /**
     * Setup:
     *
     * 100 originals with a removal limit of 50. One is gone, or has another picture, where a volume is mounted over its directory
     * now that has no file which is remembered; then where one is mounted in the directory of a volume that had the file. Last,
     * one is gone for a day, while 60 others have changed and were not read yet, or 59 have and one went a moment ago.
     *
     * Assertions:
     *
     * The scans hold each of these. The reason is the volume over the file, by the directory that it is mounted at, and for the
     * last how many files there are beside those on hold of which nobody knows yet.
     *
     * Edge cases:
     *
     * Once the 60 turn out to be the same pictures, nothing is left that would be a reason.
     */
    def held(memory: List[ExternalFile], mounts: Set[String] = Set.empty): List[HoldReason] = {
      val lost = losses(memory, mounts = mounts)
      lost.decision shouldBe a[Decision.Hold]
      lost.reasonsToHold(upTo = sinceAWhile)
    }
    val over = HoldReason.VolumeOver("Photos")
    held(originals().without(1), mounts = Set("Photos")) shouldBe List(over)
    held(original(1).changed() :: originals().tail, mounts = Set("Photos")) shouldBe List(over)
    val nested = original(200).copy(relPath = "usb/DCIM/1.png", volume = Some("usb"), goneAt = Some(sinceAWhile))
    held(nested :: originals(), mounts = Set("usb", "usb/DCIM")) shouldBe List(HoldReason.VolumeOver("usb/DCIM"))

    val (one, rest) = (originals().take(1).without(1, since = sinceADay), originals().drop(1))
    val unread = rest.take(60).map(_.changed(to = None)) ::: rest.drop(60)
    held(one ::: unread) shouldBe List(HoldReason.MayBeMany(60))
    val going = rest.take(59).map(_.changed(to = None)) ::: rest.slice(59, 60).without(1, since = now) ::: rest.drop(60)
    held(one ::: going) shouldBe List(HoldReason.MayBeMany(60))
    losses(one ::: rest.take(60).map(_.changed(isSamePicture = true)) ::: rest.drop(60), heldUpTo = Some(sinceADay))
      .reasonsToHold(upTo = sinceADay) shouldBe Nil
  }

  test("The window of a Recoverable asset stays open while what is remembered says that its file may be there unseen") {

    /**
     * Setup:
     *
     * Four originals that are there, found a month ago, and the file of a Recoverable asset, removed a day after, which is
     * remembered no more: one of the five, in "Photos", or on a volume mounted at "usb" with the others. Then a volume that is
     * mounted over it since, a directory that cannot be listed, or a file that is not read, by the size of the asset's content or
     * by its file name.
     *
     * Assertions:
     *
     * Nothing holds the window open but where the file may be there unseen, or about to bring the asset back: its volume has none
     * of the files it had, none is mounted where it was, or another one is mounted over it; a directory found closed since the
     * removal may have it; a file that has its content, which no asset has, is to be read again, as a copy of an asset gone since
     * is, or one whose import failed, and so is a file of its name, which may have its picture, whose content no asset has; or a
     * file of its size or name is to be read, or was found within a day.
     *
     * Edge cases:
     *
     * A file of the volume that went away with it and came back counts as one it had. A directory closed since before the removal
     * says nothing, and nor does a file of its size whose content is known, nor one that is not to be read and was found long
     * ago, nor a copy whose content another asset has, which brings nothing back, nor a file of its content that is out of
     * attempts. Nor does a file of its name whose content another asset has, or where another has the content that the asset was
     * made from: either keeps the asset from coming back.
     */
    val removedAt = aMonthAgo.plusDays(1)
    def lostAt(relPath: String, volume: Option[String] = None): ExternalFile =
      original(1).copy(id = None, relPath = relPath, volume = volume, goneAt = Some(removedAt), foundAt = None, createdAt = None)
    val (inPhotos, onUsb) = (lostAt("Photos/1.png"), lostAt("usb/Photos/1.png", volume = Some("usb")))
    val rest = originals(5).tail
    val restOnUsb = rest.map(file => file.copy(relPath = s"usb/${file.relPath}", volume = Some("usb")))
    def why(
        memory: List[ExternalFile],
        lost: ExternalFile = inPhotos,
        mounts: Set[String] = Set.empty,
        closed: List[ClosedDirectory] = Nil,
        live: Set[String] = Set.empty): Option[WindowOpen] =
      losses(memory, mounts = mounts, closed = closed).whyOpen(lost, fileName = "1.png", live)

    val unread = other("unread.png", size = 1001, Seen)
    // A file there that has its content
    def copy(state: ExternalFileState) = other("copy.png", size = 1001, state).copy(checksum = Some("content 1"))
    // A file there of its name, read, with the same picture and other metadata
    val retagged = other("Trips/1.PNG", size = 1201, Duplicate).copy(checksum = Some("retagged 1"))
    val cases = List(
      ("nothing", why(rest), None),
      ("its volume, with the others", why(restOnUsb, onUsb, mounts = Set("usb")), None),
      (
        "its volume, its files found again since",
        why(restOnUsb.map(_.copy(foundAt = Some(now))), onUsb, mounts = Set("usb")),
        None),
      ("its volume, not mounted", why(rest, onUsb), Some(WindowOpen.VolumeAway)),
      (
        "its volume, with none of its files",
        why(restOnUsb.map(_.copy(foundAt = Some(now), createdAt = Some(now))), onUsb, mounts = Set("usb")),
        Some(WindowOpen.VolumeAway)),
      ("a volume over it", why(rest, mounts = Set("Photos")), Some(WindowOpen.VolumeAway)),
      (
        "a directory closed since",
        why(rest, closed = List(ClosedDirectory("Private", 1, now))),
        Some(WindowOpen.InClosedDirectory)),
      ("a directory closed before", why(rest, closed = List(ClosedDirectory("lost+found", 1, aMonthAgo))), None),
      ("a file of its size to be read", why(unread :: rest), Some(WindowOpen.Unread)),
      ("a file of its name to be read", why(other("Trips/1.PNG", size = 7, Seen) :: rest), Some(WindowOpen.Unread)),
      (
        "a file of its size that failed lately",
        why(other("bad.png", 1001, Parked, foundAt = now) :: rest),
        Some(WindowOpen.Unread)),
      ("a file of its size that failed long ago", why(other("bad.png", 1001, Parked) :: rest), None),
      ("a file of its size, read", why(unread.copy(state = Duplicate, checksum = Some("a copy")) :: rest), None),
      ("a copy of its content, of an asset gone since", why(copy(Duplicate) :: rest), Some(WindowOpen.ToBeReadAgain)),
      ("a copy of its content, of an asset there", why(copy(Duplicate) :: rest, live = Set("content 1")), None),
      ("a file of its content whose import failed", why(copy(Retry) :: rest), Some(WindowOpen.ToBeReadAgain)),
      ("a file of its content that is out of attempts", why(copy(Parked) :: rest), None),
      ("a file of its name, read, of an asset gone since", why(retagged :: rest), Some(WindowOpen.ToBeReadAgain)),
      ("a file of its name, read, of an asset there", why(retagged :: rest, live = Set("retagged 1")), None),
      ("a file of its name, read, with its content another asset's", why(retagged :: rest, live = Set("content 1")), None)
    )
    for ((name, open, expected) <- cases) withClue(s"$name: ")(open shouldBe expected)
  }
}
