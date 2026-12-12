package altitude.core.integration

import altitude.test.TestContext
import java.sql.SQLException
import java.util.Locale
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.{ shouldBe, shouldEqual }
import org.scalatest.tagobjects.Slow

import scala.util.Random

import altitude.core.Altitude
import altitude.core.Api
import altitude.core.Const
import altitude.core.DuplicateException
import altitude.core.FieldConst
import altitude.core.NotFoundException
import altitude.core.ValidationException
import altitude.core.models.Album
import altitude.core.models.Asset
import altitude.core.models.Folder
import altitude.core.models.Repository
import altitude.core.util.SearchQuery

@DoNotDiscover class AlbumServiceTests(override val testApp: Altitude) extends IntegrationTestCore with WholeSearches {

  private def albumCounts: Map[String, Int] =
    testApp.service.album.getAll.map(album => album.persistedId -> album.numOfAssets).toMap

  private def searchAlbum(album: Album): Set[String] =
    val query = new SearchQuery(params = Map(FieldConst.Asset.IS_RECYCLED -> false), albumIds = Set(album.persistedId), rpp = 100)
    testApp.service.library.search(query).records.map(r => (r: Asset).persistedId).toSet

  test("Album names are trimmed and cannot be empty") {

    /**
     * Setup:
     *
     * Album names that are empty, whitespace only, and padded with spaces.
     *
     * Assertions:
     *
     * Empty and blank names are rejected, and a padded name is stored trimmed.
     *
     * Edge cases:
     *
     * A name made only of spaces and a tab.
     */
    intercept[ValidationException] {
      testApp.service.album.add("")
    }
    intercept[ValidationException] {
      testApp.service.album.add(" \t ")
    }

    val album: Album = testApp.service.album.add("  Summer 2024  ")
    album.name shouldEqual "Summer 2024"
  }

  test(
    "An album name with a control character, longer than 250 characters once in NFC, or whose name key is too long, is refused") {

    /**
     * Setup:
     *
     * An album "Existing".
     *
     * Assertions:
     *
     * Adding an album, creating one for a selection, or renaming "Existing", to 250 of U+FB2C (250 characters as typed, 750 in
     * NFC) fails validation with the name field's too-long error, and to 100 of U+FDFA (whose name key NFKC spells out to 3300
     * bytes) with the name key error, and to a name holding a NUL with the control character error, which PostgreSQL would
     * otherwise refuse as a raw `SQLException`. The repository keeps "Existing" alone.
     */
    val max = Api.Constraints.MAX_ALBUM_NAME_LENGTH
    val existing: Album = testApp.service.album.add("Existing")
    val tooLong = Const.Msg.Err.VALUE_TOO_LONG.format(max)

    for (
      (name, message) <- List(
        lengthenedByNfc(max) -> tooLong,
        longKeyName(100) -> Const.Msg.Err.NAME_KEY_TOO_LONG,
        "Before\u0000after" -> Const.Msg.Err.CONTROL_CHARACTERS)
    ) {
      refusesName(Api.Field.Album.NAME, message)(testApp.service.album.add(name))
      refusesName(Api.Field.Album.NAME, message)(testApp.service.album.addAssetsToNewAlbum(name, Set.empty))
      refusesName(Api.Field.Album.NAME, message)(testApp.service.album.rename(existing.persistedId, name))
    }

    testApp.service.album.getAll.map(_.name) shouldEqual List("Existing")
  }

  test("Album names are unique per repository, ignoring case") {

    /**
     * Setup:
     *
     * Two albums, "Trip" and "Other".
     *
     * Assertions:
     *
     * Adding or renaming to a name that differs from another album's only by case is a duplicate, while an album can be renamed
     * to a different casing of its own name.
     *
     * Edge cases:
     *
     * Renaming an album to its own name in another case.
     */
    val album: Album = testApp.service.album.add("Trip")
    testApp.service.album.add("Other")

    intercept[DuplicateException] {
      testApp.service.album.add("trip")
    }

    intercept[DuplicateException] {
      testApp.service.album.rename(album.persistedId, "OTHER")
    }

    testApp.service.album.rename(album.persistedId, "TRIP")
    (testApp.service.album.getById(album.persistedId): Album).name shouldEqual "TRIP"
  }

  test("Album names that differ only by case fold, canonical form or compatibility form are duplicates") {

    /**
     * Setup:
     *
     * Three albums, "Straße", "Café" with a precomposed "é" and "Summer", and a fourth, "Other", to rename.
     *
     * Assertions:
     *
     * Adding an album, or renaming "Other", to "STRASSE" (the case fold of "ß"), to "Café" with an "e" and a combining accent
     * (the canonical form) or to "Ｓummer" with a full-width "S" (the compatibility form) is a duplicate.
     *
     * Edge cases:
     *
     * An album can be renamed to another form of its own name.
     */
    val other: Album = testApp.service.album.add("Other")
    val clashes = List("Stra\u00DFe" -> "STRASSE", "Caf\u00E9" -> "Cafe\u0301", "Summer" -> "\uFF33ummer")

    for ((name, clash) <- clashes) withClue(s"[$clash]: ") {
      val album: Album = testApp.service.album.add(name)
      intercept[DuplicateException](testApp.service.album.add(clash))
      intercept[DuplicateException](testApp.service.album.rename(other.persistedId, clash))

      testApp.service.album.rename(album.persistedId, clash)
    }
  }

  test("An album name is stored in NFC, and its key does not depend on the default locale") {

    /**
     * Setup:
     *
     * An album added as "Café" and one renamed to "Crème", both typed with a combining accent; an album "Istanbul" added under a
     * Turkish default locale.
     *
     * Assertions:
     *
     * The two albums read back as "Café" and "Crème" with precomposed letters. Adding "Istanbul" again under the root locale is a
     * duplicate: the Turkish locale's dotless "ı" never reaches the key.
     *
     * Edge cases:
     *
     * A name with a full-width letter keeps it: the stored name is not folded.
     */
    val added: Album = testApp.service.album.add("Cafe\u0301")
    val renamed: Album = testApp.service.album.add("before")
    testApp.service.album.rename(renamed.persistedId, "Cre\u0300me")

    added.name shouldBe "Caf\u00E9"
    (testApp.service.album.getById(added.persistedId): Album).name shouldBe "Caf\u00E9"
    (testApp.service.album.getById(renamed.persistedId): Album).name shouldBe "Cr\u00E8me"

    withDefaultLocale(Locale.forLanguageTag("tr"))(testApp.service.album.add("Istanbul"))
    withDefaultLocale(Locale.ROOT) {
      intercept[DuplicateException](testApp.service.album.add("Istanbul"))
    }

    testApp.service.album.add("\uFF33ummer").name shouldBe "\uFF33ummer"
  }

  test("Albums are listed by name with their asset counts") {

    /**
     * Setup:
     *
     * Three albums named "beach", "Alps" and "Empty", and two imported assets: both in "beach", one in "Alps", none in "Empty".
     *
     * Assertions:
     *
     * Albums are listed in case-insensitive name order, each with the number of assets it holds.
     *
     * Edge cases:
     *
     * An album with no assets counts zero, and a lowercase name sorts among capitalized ones.
     */
    val beach: Album = testApp.service.album.add("beach")
    val alps: Album = testApp.service.album.add("Alps")
    val empty: Album = testApp.service.album.add("Empty")

    val asset1: Asset = testContext.persistAsset()
    val asset2: Asset = testContext.persistAsset()

    testApp.service.album.addAssets(beach.persistedId, Set(asset1.persistedId, asset2.persistedId))
    testApp.service.album.addAssets(alps.persistedId, Set(asset1.persistedId))

    val albums = testApp.service.album.getAll
    albums.map(_.name) shouldEqual List("Alps", "beach", "Empty")

    val counts = albumCounts
    counts(beach.persistedId) shouldEqual 2
    counts(alps.persistedId) shouldEqual 1
    counts(empty.persistedId) shouldEqual 0
  }

  test("Albums are listed in natural order on both engines, a renamed one by its new name") {

    /**
     * Setup:
     *
     * An album under each of `TestContext.NATURAL_NAMES`, added in a shuffled order, the first of the names added as "zzz" and
     * renamed, so a key left stale would list it last.
     *
     * Assertions:
     *
     * They are listed in that order on both engines, the order `SortKey.of` sorts the names in memory: case ignored, an accented
     * letter beside its base letter, a run of digits by its number.
     */
    val names = TestContext.NATURAL_NAMES
    testApp.service.album.rename(testApp.service.album.add("zzz").persistedId, names.head)
    Random.shuffle(names.tail).foreach(testApp.service.album.add)

    testApp.service.album.getAll.map(_.name) shouldEqual TestContext.NATURAL_NAMES
  }

  test("An asset's albums are read by name, and an asset in none has none") {

    /**
     * Setup:
     *
     * Two albums, "Trip" and "alpha", and three imported assets: the first in both, the second in "Trip" alone, the third in
     * none.
     *
     * Assertions:
     *
     * The first asset's albums come in case-insensitive name order, alpha then Trip; the second's is Trip alone; the third has
     * none.
     *
     * Edge cases:
     *
     * An album read this way carries no asset count, which only the listing computes.
     */
    val trip: Album = testApp.service.album.add("Trip")
    val alpha: Album = testApp.service.album.add("alpha")

    val inBoth: Asset = testContext.persistAsset()
    val inTrip: Asset = testContext.persistAsset()
    val inNone: Asset = testContext.persistAsset()

    testApp.service.album.addAssets(trip.persistedId, Set(inBoth.persistedId, inTrip.persistedId))
    testApp.service.album.addAssets(alpha.persistedId, Set(inBoth.persistedId))

    testApp.service.album.getAlbumsOfAsset(inBoth.persistedId).map(_.persistedId) shouldEqual
      List(alpha.persistedId, trip.persistedId)
    testApp.service.album.getAlbumsOfAsset(inTrip.persistedId).map(_.name) shouldEqual List("Trip")
    testApp.service.album.getAlbumsOfAsset(inNone.persistedId) shouldBe Nil
  }

  test("Rename an album") {

    /**
     * Setup:
     *
     * One album, renamed to a name padded with spaces.
     *
     * Assertions:
     *
     * The album reads back under the new, trimmed name.
     */
    val album: Album = testApp.service.album.add("before")

    testApp.service.album.rename(album.persistedId, " after ")

    val renamed: Album = testApp.service.album.getById(album.persistedId)
    renamed.name shouldEqual "after"
  }

  test("Deleting an album removes its memberships and leaves the assets alone") {

    /**
     * Setup:
     *
     * Two albums sharing one imported asset; the first album is deleted.
     *
     * Assertions:
     *
     * The deleted album is gone, while the asset is neither recycled nor dropped from the other album.
     */
    val album: Album = testApp.service.album.add("doomed")
    val other: Album = testApp.service.album.add("other")
    val asset: Asset = testContext.persistAsset()
    testApp.service.album.addAssets(album.persistedId, Set(asset.persistedId))
    testApp.service.album.addAssets(other.persistedId, Set(asset.persistedId))

    testApp.service.album.deleteById(album.persistedId)

    intercept[NotFoundException] {
      testApp.service.album.getById(album.persistedId)
    }

    val stillThere: Asset = testApp.service.asset.getById(asset.persistedId)
    stillThere.isRecycled shouldBe false
    testApp.service.album.getAssetIds(other.persistedId) shouldEqual Set(asset.persistedId)
  }

  test("Adding assets to an album is idempotent and an asset can be in many albums") {

    /**
     * Setup:
     *
     * Two albums and two imported assets in the root folder; one asset is added to the first album twice and to the second once.
     *
     * Assertions:
     *
     * Each add counts only the assets that were not already members, each album holds exactly its own assets, and the asset
     * itself stays in its folder and is not recycled.
     *
     * Edge cases:
     *
     * Adding an asset that is already a member alongside a new one.
     */
    val album1: Album = testApp.service.album.add("one")
    val album2: Album = testApp.service.album.add("two")
    val asset1: Asset = testContext.persistAsset()
    val asset2: Asset = testContext.persistAsset()

    testApp.service.album.addAssets(album1.persistedId, Set(asset1.persistedId)) shouldEqual 1
    // asset1 is already there - only asset2 is new
    testApp.service.album.addAssets(album1.persistedId, Set(asset1.persistedId, asset2.persistedId)) shouldEqual 1
    testApp.service.album.addAssets(album2.persistedId, Set(asset1.persistedId)) shouldEqual 1

    testApp.service.album.getAssetIds(album1.persistedId) shouldEqual Set(asset1.persistedId, asset2.persistedId)
    testApp.service.album.getAssetIds(album2.persistedId) shouldEqual Set(asset1.persistedId)

    val asset: Asset = testApp.service.asset.getById(asset1.persistedId)
    asset.folderId shouldEqual testContext.repository.rootFolderId
    asset.isRecycled shouldBe false
  }

  test("A new album is created with the selection in one step, and a duplicate name creates and adds nothing") {

    /**
     * Setup:
     *
     * The album "Trip", and two imported assets.
     *
     * Assertions:
     *
     * Creating an album for the selection stores the album, trimmed, holding exactly the selected assets, and reports how many it
     * added. A name taken by another album, in any case, is a duplicate: no album is created and no membership is written.
     *
     * Edge cases:
     *
     * A padded name, and a duplicate that differs only by case.
     */
    testApp.service.album.add("Trip")
    val asset1: Asset = testContext.persistAsset()
    val asset2: Asset = testContext.persistAsset()

    val (album, added) = testApp.service.album.addAssetsToNewAlbum("  Beach  ", Set(asset1.persistedId, asset2.persistedId))

    added shouldEqual 2
    album.name shouldEqual "Beach"
    testApp.service.album.getAssetIds(album.persistedId) shouldEqual Set(asset1.persistedId, asset2.persistedId)

    intercept[DuplicateException] {
      testApp.service.album.addAssetsToNewAlbum("trip", Set(asset1.persistedId))
    }
    testApp.service.album.getAll.map(_.name) shouldEqual List("Beach", "Trip")
    albumCounts(album.persistedId) shouldEqual 2
  }

  test("A whole search is added to an album and to a new one, and removed from an album, and no other asset is") {

    /**
     * Setup:
     *
     * A search of Browse narrowed by a folder, a Person and Search text (`NarrowedSearch`), two assets in it, and an album
     * holding the assets around it: the Exclusion, and one for each filter that misses that filter alone. The search's assets are
     * added to the album twice, then to a new album, and then removed from the first. Before each, once the search is counted,
     * one more asset comes to match it.
     *
     * Assertions:
     *
     * The first add counts three. The second counts one, the asset that came since: the other three are members already. The new
     * album holds all five matches and nothing else. The removal counts the four matches that were members and leaves the album
     * the assets it held at the start.
     *
     * Edge cases:
     *
     * Each is refused beside a description, writing nothing, so no new album either. The Exclusion and the assets that miss a
     * filter keep the memberships they had (`NarrowedSearch.run`).
     */
    val albums = testApp.service.album
    val search = new NarrowedSearch()
    val album: Album = albums.add("album")
    albums.addAssets(album.persistedId, search.left)

    search.run(albums.addMatching(album.persistedId, _, _)) shouldBe 3
    search.run(albums.addMatching(album.persistedId, _, _)) shouldBe 1
    albums.getAssetIds(album.persistedId) shouldBe search.matches ++ search.left

    val (created, added) = search.run(albums.addMatchingToNewAlbum("new", _, _))
    added shouldBe 5
    albums.getAssetIds(created.persistedId) shouldBe search.matches

    search.run(albums.removeMatching(album.persistedId, _, _)) shouldBe 4
    albums.getAssetIds(album.persistedId) shouldBe search.left
  }

  test("An add of a whole search to a new album that fails leaves no album") {

    /**
     * Setup:
     *
     * Two assets. Both are added to a new album while the database refuses one of the two memberships.
     *
     * Assertions:
     *
     * The add fails and there is no album: the new one went with the add.
     */
    val List(asset, refused) = List.fill(2)(testContext.insertAsset())
    val allowAdding = refuse("INSERT", "album_asset", refused.persistedId)

    try
      intercept[SQLException](testApp.service.album.addMatchingToNewAlbum("new", new SearchQuery(params = BROWSE), None))
    finally allowAdding()

    testApp.service.album.getAll shouldBe Nil
  }

  test("Album memberships over a whole search wait for the tree's turn, holding no row, and read their matches after it") {

    /**
     * Setup:
     *
     * On PostgreSQL, two assets, an album holding neither and one holding both. While a folder delete holds the tree's turn, the
     * whole of Browse is added to the first album, added to a new one and removed from the second, each in a transaction of its
     * own. While the three wait, one of the two assets is recycled by its ID, and a third asset comes to Browse and to the second
     * album (`whileTheTreeIsHeld`).
     *
     * Assertions:
     *
     * The recycle ends without waiting, so none of the three holds the asset's row while it waits for its turn. Once each has the
     * turn it counts two, the assets in Browse then, the one that came while it waited among them: the first and the new album
     * hold those two alone, and the second none.
     */
    val albums = testApp.service.album
    val List(recycled, other) = List.fill(2)(testContext.insertAsset())
    val List(filled, emptied) = List("filled", "emptied").map(albums.add)
    albums.addAssets(emptied.persistedId, Set(recycled.persistedId, other.persistedId))
    val browse = new SearchQuery(params = BROWSE)

    val arrived =
      whileTheTreeIsHeld(recycled, arriving = asset => albums.addAssets(emptied.persistedId, Set(asset.persistedId)): Unit)(
        () => (albums.addMatching(filled.persistedId, browse, None) shouldBe 2): Unit,
        () => (albums.addMatchingToNewAlbum("new", browse, None)._2 shouldBe 2): Unit,
        () => (albums.removeMatching(emptied.persistedId, browse, None) shouldBe 2): Unit
      )

    val inBrowse = Set(other.persistedId, arrived.persistedId)
    albums.getAll.map(album => album.name -> albums.getAssetIds(album.persistedId)).toMap shouldBe
      Map("filled" -> inBrowse, "new" -> inBrowse, "emptied" -> Set.empty)
  }

  test("Recycled and unknown assets are not added to an album") {

    /**
     * Setup:
     *
     * One album, one live asset, one recycled asset and an asset ID that does not exist, all added in one call.
     *
     * Assertions:
     *
     * Only the live asset is added and counted.
     */
    val album: Album = testApp.service.album.add("album")
    val asset: Asset = testContext.persistAsset()
    val recycled: Asset = testContext.persistAsset()
    testApp.service.library.recycleAssets(Set(recycled.persistedId))

    val added = testApp.service.album.addAssets(album.persistedId, Set(asset.persistedId, recycled.persistedId, "bogus"))

    added shouldEqual 1
    testApp.service.album.getAssetIds(album.persistedId) shouldEqual Set(asset.persistedId)
  }

  test("Two adds of one asset to an album at once both succeed, the second counting only what it added") {

    /**
     * Setup:
     *
     * One album and two imported assets. The first add, of one asset, holds its transaction open until the second, of both, waits
     * for it (`contend`): a double submit.
     *
     * Assertions:
     *
     * Neither add fails. The first counts its asset, the second only the other one, and the album holds both, once each.
     *
     * Edge cases:
     *
     * On PostgreSQL the second cannot see the first's uncommitted member, so it inserts the same pair and waits on the unique
     * index, which must skip the row rather than fail the add.
     */
    val album: Album = testApp.service.album.add("album")
    val (asset1, asset2) = (testContext.persistAsset(), testContext.persistAsset())
    val counts = new java.util.concurrent.ConcurrentLinkedQueue[Int]()

    contend(
      first = counts.add(testApp.service.album.addAssets(album.persistedId, Set(asset1.persistedId))): Unit,
      second = counts.add(testApp.service.album.addAssets(album.persistedId, Set(asset1.persistedId, asset2.persistedId))): Unit
    )

    counts.toArray.toList shouldEqual List(1, 1)
    testApp.service.album.getAssetIds(album.persistedId) shouldEqual Set(asset1.persistedId, asset2.persistedId)
    albumCounts(album.persistedId) shouldEqual 2
  }

  test("Two adds of the same assets to an album at once, read in opposite orders, both succeed") {

    /**
     * Setup:
     *
     * An album and two imported assets, the one of the higher ID first in the table's physical order. Two adds of both: one reads
     * the assets by index, in ID order, the other by a sequential scan, in the table's order. A third transaction holds a lock
     * that stops each add before its second row (`pausingInserts`); then both adds start, each waiting on it; then it is let go
     * (`whileHolding`).
     *
     * Assertions:
     *
     * Neither fails: the adds count two between them, and the album holds both assets once each.
     *
     * Edge cases:
     *
     * Adds that wrote their rows in the order they read them would each hold the row the other inserts next, waiting on the
     * unique index for each other: a deadlock PostgreSQL ends by failing one of them.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val target: Album = testApp.service.album.add("album")
    val (higher, lower) = assetsOutOfIdOrder()
    val both = Set(higher.persistedId, lower.persistedId)
    val counts = new java.util.concurrent.ConcurrentLinkedQueue[Int]()
    def add(scans: String, pauseOn: Asset): () => Unit = () => {
      // The one read this add may use: by the ID index, or a sequential scan in the table's physical order
      List("enable_bitmapscan", "enable_indexonlyscan", scans).foreach(setting => update(s"SET LOCAL $setting = off"))
      update(s"SET LOCAL test.pause_on = '${pauseOn.persistedId}'")
      counts.add(testApp.service.album.addAssets(target.persistedId, both)): Unit
    }

    val cleanup = pausingInserts("album_asset")
    try
      whileHolding(query(s"SELECT pg_advisory_xact_lock($INSERT_PAUSE_KEY)"): Unit)(
        add("enable_seqscan", pauseOn = higher),
        add("enable_indexscan", pauseOn = lower))
    finally cleanup()

    counts.toArray.toList.map(_.asInstanceOf[Int]).sum shouldEqual 2
    testApp.service.album.getAssetIds(target.persistedId) shouldEqual both
    albumCounts(target.persistedId) shouldEqual 2
  }

  test("An add racing a recycle of the asset leaves it out of the album") {

    /**
     * Setup:
     *
     * One album and an imported asset. A recycle of the asset holds its transaction open until an add of it to the album waits
     * for it (`contend`).
     *
     * Assertions:
     *
     * The add counts nothing once the recycle commits, and the album holds no asset: its count matches what its grid shows.
     *
     * Edge cases:
     *
     * On PostgreSQL the add's read sees the asset live until the recycle commits, and the recycle's removal from every album
     * cannot see the add's uncommitted member.
     */
    val album: Album = testApp.service.album.add("album")
    val asset: Asset = testContext.persistAsset()
    val added = new java.util.concurrent.atomic.AtomicInteger(-1)

    contend(
      first = testApp.service.library.recycleAssets(Set(asset.persistedId)),
      second = added.set(testApp.service.album.addAssets(album.persistedId, Set(asset.persistedId)))
    )

    added.get shouldEqual 0
    testApp.service.album.getAssetIds(album.persistedId) shouldEqual Set()
    albumCounts(album.persistedId) shouldEqual 0
    searchAlbum(album) shouldEqual Set()
  }

  test("A removal from an album holds the assets it names, so a recycle of one waits for it") {

    /**
     * Setup:
     *
     * An album holding one of two imported assets. A removal of both from the album holds its transaction open until a recycle of
     * the one the album does not hold waits for it (`contend`).
     *
     * Assertions:
     *
     * The recycle waits, though the removal deletes no membership of its asset: the removal holds the assets themselves. Both
     * then succeed, the album empty and the asset in the Trash.
     *
     * Edge cases:
     *
     * On PostgreSQL the two delete the memberships of an album's asset each in an order of its own, so where one did not wait for
     * the other at the assets, each could hold a membership the other deletes next: a deadlock.
     */
    val album: Album = testApp.service.album.add("album")
    val (member, other) = (testContext.persistAsset(), testContext.persistAsset())
    testApp.service.album.addAssets(album.persistedId, Set(member.persistedId))

    contend(
      first = testApp.service.album.removeAssets(album.persistedId, Set(member.persistedId, other.persistedId)): Unit,
      second = testApp.service.library.recycleAssets(Set(other.persistedId)): Unit
    )

    testApp.service.album.getAssetIds(album.persistedId) shouldEqual Set()
    inTheTrash(Set(member.persistedId, other.persistedId)) shouldEqual Set(other.persistedId)
  }

  test("A selection larger than a statement's parameter limit is added to and removed from an album", Slow) {

    /**
     * Setup:
     *
     * An album, one imported asset, and a selection of that asset among 70,000 unknown IDs, more than a PostgreSQL statement
     * takes parameters for. The selection is added to the album, removed from it, added again and removed from every album.
     *
     * Assertions:
     *
     * Each statement runs and counts the one asset.
     */
    val album: Album = testApp.service.album.add("album")
    val asset: Asset = testContext.persistAsset()
    val selection = amongManyUnknownIds(Set(asset.persistedId))

    testApp.service.album.addAssets(album.persistedId, selection) shouldEqual 1
    testApp.service.album.removeAssets(album.persistedId, selection) shouldEqual 1
    testApp.service.album.addAssets(album.persistedId, selection) shouldEqual 1
    testApp.service.album.removeAssetsFromAllAlbums(selection) shouldEqual 1
  }

  test("Removing assets from an album leaves the assets alone") {

    /**
     * Setup:
     *
     * An album holding two imported assets; one of them is removed.
     *
     * Assertions:
     *
     * The removal counts one, the album keeps only the other asset, and the removed asset is not recycled.
     */
    val album: Album = testApp.service.album.add("album")
    val asset1: Asset = testContext.persistAsset()
    val asset2: Asset = testContext.persistAsset()
    testApp.service.album.addAssets(album.persistedId, Set(asset1.persistedId, asset2.persistedId))

    testApp.service.album.removeAssets(album.persistedId, Set(asset1.persistedId)) shouldEqual 1

    testApp.service.album.getAssetIds(album.persistedId) shouldEqual Set(asset2.persistedId)
    (testApp.service.asset.getById(asset1.persistedId): Asset).isRecycled shouldBe false
  }

  test("Recycling an asset removes it from every album and restoring does not add it back") {

    /**
     * Setup:
     *
     * Two albums: one holds the asset to recycle and a keeper, the other holds only the asset to recycle.
     *
     * Assertions:
     *
     * Recycling the asset drops it from both albums, and restoring it from the recycle bin leaves both albums as they were.
     */
    val album1: Album = testApp.service.album.add("one")
    val album2: Album = testApp.service.album.add("two")
    val asset: Asset = testContext.persistAsset()
    val keeper: Asset = testContext.persistAsset()
    testApp.service.album.addAssets(album1.persistedId, Set(asset.persistedId, keeper.persistedId))
    testApp.service.album.addAssets(album2.persistedId, Set(asset.persistedId))

    testApp.service.library.recycleAssets(Set(asset.persistedId))

    testApp.service.album.getAssetIds(album1.persistedId) shouldEqual Set(keeper.persistedId)
    testApp.service.album.getAssetIds(album2.persistedId) shouldEqual Set()

    testApp.service.library.restoreRecycledAssets(Set(asset.persistedId))

    testApp.service.album.getAssetIds(album1.persistedId) shouldEqual Set(keeper.persistedId)
    testApp.service.album.getAssetIds(album2.persistedId) shouldEqual Set()
  }

  test("Deleting a folder removes its assets from albums") {

    /**
     * Setup:
     *
     * An album holding an asset in a folder and an asset at the root; the folder is then deleted.
     *
     * Assertions:
     *
     * Only the root asset stays in the album.
     */
    val album: Album = testApp.service.album.add("album")
    val folder: Folder = testApp.service.folder.add("folder")
    val inFolder: Asset = testContext.persistAsset(folder = Some(folder))
    val atRoot: Asset = testContext.persistAsset()
    testApp.service.album.addAssets(album.persistedId, Set(inFolder.persistedId, atRoot.persistedId))

    testApp.service.library.deleteFolderById(folder.persistedId)

    testApp.service.album.getAssetIds(album.persistedId) shouldEqual Set(atRoot.persistedId)
  }

  test("Deleting an asset row removes its album memberships through the schema") {

    /**
     * Setup:
     *
     * An album holding two assets; the row of one of them is deleted directly, the way the purge pipeline and dangling-asset
     * pruning do.
     *
     * Assertions:
     *
     * The album drops the deleted asset by schema cascade alone, in both its asset IDs and its count.
     */
    val album: Album = testApp.service.album.add("album")
    val asset: Asset = testContext.persistAsset()
    val keeper: Asset = testContext.persistAsset()
    testApp.service.album.addAssets(album.persistedId, Set(asset.persistedId, keeper.persistedId))

    testApp.service.asset.deleteById(asset.persistedId)

    testApp.service.album.getAssetIds(album.persistedId) shouldEqual Set(keeper.persistedId)
    albumCounts(album.persistedId) shouldEqual 1
  }

  test("Albums are scoped to the repository") {

    /**
     * Setup:
     *
     * An album with one asset in the first repository, then a second repository with an album of the same name.
     *
     * Assertions:
     *
     * The same name is allowed in another repository, and each repository sees only its own albums and counts.
     */
    val firstRepo: Repository = testContext.repository
    val album: Album = testApp.service.album.add("shared name")
    val asset: Asset = testContext.persistAsset()
    testApp.service.album.addAssets(album.persistedId, Set(asset.persistedId))

    val secondRepo: Repository = testContext.persistRepository()
    switchContextRepo(secondRepo)

    testApp.service.album.add("shared name")
    testApp.service.album.getAll.map(_.name) shouldEqual List("shared name")
    albumCounts.values.sum shouldEqual 0

    switchContextRepo(firstRepo)
    testApp.service.album.getAll.length shouldEqual 1
    albumCounts(album.persistedId) shouldEqual 1
  }

  test("Another repository's album is not found by ID, and nothing is added to it") {

    /**
     * Setup:
     *
     * An album in the first repository, then a second repository holding an asset of its own.
     *
     * Assertions:
     *
     * From the second repository the first one's album is not found: neither read by ID nor added to, and it keeps no membership.
     */
    val firstRepo: Repository = testContext.repository
    val album: Album = testApp.service.album.add("theirs")

    val secondRepo: Repository = testContext.persistRepository()
    switchContextRepo(secondRepo)
    val asset: Asset = testContext.persistAsset(repository = Some(secondRepo))

    intercept[NotFoundException] {
      testApp.service.album.getById(album.persistedId)
    }
    intercept[NotFoundException] {
      testApp.service.album.addAssets(album.persistedId, Set(asset.persistedId))
    }

    switchContextRepo(firstRepo)
    testApp.service.album.getAssetIds(album.persistedId) shouldEqual Set()
  }

  test("Searching by album returns only its non-recycled assets") {

    /**
     * Setup:
     *
     * An album holding one asset at the root and one in a folder, an asset outside the album, and a second, empty album.
     *
     * Assertions:
     *
     * An album search returns the album's assets from any folder and nothing else, while an unfiltered search still finds the
     * asset outside it. The album search drops an asset once it is recycled, and finds nothing in an empty album.
     */
    val album: Album = testApp.service.album.add("album")
    val folder: Folder = testApp.service.folder.add("folder")
    val inAlbum1: Asset = testContext.persistAsset()
    val inAlbum2: Asset = testContext.persistAsset(folder = Some(folder))
    val notInAlbum: Asset = testContext.persistAsset()
    testApp.service.album.addAssets(album.persistedId, Set(inAlbum1.persistedId, inAlbum2.persistedId))

    searchAlbum(album) shouldEqual Set(inAlbum1.persistedId, inAlbum2.persistedId)
    val everything = testApp.service.library.search(new SearchQuery(rpp = 100)).records.map(_.persistedId).toSet
    everything shouldEqual Set(inAlbum1.persistedId, inAlbum2.persistedId, notInAlbum.persistedId)

    testApp.service.library.recycleAssets(Set(inAlbum2.persistedId))
    searchAlbum(album) shouldEqual Set(inAlbum1.persistedId)

    val emptyAlbum: Album = testApp.service.album.add("empty")
    searchAlbum(emptyAlbum) shouldEqual Set()
  }

  test("An album records when it was created") {

    /**
     * Setup:
     *
     * One album, read back by ID and through the list.
     *
     * Assertions:
     *
     * Both reads carry the creation time the database set when the album was added.
     */
    val album: Album = testApp.service.album.add("Summer 2024")

    testApp.service.album.getById(album.persistedId).createdAt.isDefined shouldBe true
    testApp.service.album.getAll.head.createdAt.isDefined shouldBe true
  }
}
