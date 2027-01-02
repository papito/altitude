package altitude.core.controller

import altitude.test.IntegrationTestUtil.withJvmTimeZone
import altitude.test.LoggedLine
import altitude.test.Markup.batchEventsIn
import altitude.test.Markup.cellsOf
import altitude.test.Markup.divIn
import altitude.test.TestContext
import ch.qos.logback.classic.Level
import java.time.{ LocalDateTime, OffsetDateTime, ZoneOffset }
import org.apache.commons.dbutils.QueryRunner
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.{ empty, have, include, not, should, shouldBe, startWith }

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.RequestContext
import altitude.core.Urls
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.AccountType
import altitude.core.models.Asset
import altitude.core.models.AssetType
import altitude.core.models.CaptureDateSource
import altitude.core.models.CustomFieldType
import altitude.core.models.Folder
import altitude.core.models.Permission
import altitude.core.models.Permissions
import altitude.core.models.Person
import altitude.core.models.SceneEmbeddings
import altitude.core.models.Settings
import altitude.core.service.SearchService
import altitude.core.util.CaptureDate
import altitude.core.util.SearchCursor
import altitude.core.util.TriageSubset
import altitude.core.util.Util

/** The grouped HTML grid of the search results route, its continuation by cursor, and the ungrouped grid next to it */
@DoNotDiscover class SearchResultsControllerTests extends ControllerTestCore {

  private val jsonHeaders = Map("Accept" -> "application/json")

  private def persistDated(taken: String, filename: String): Asset = {
    val asset = testContext.persistAsset()
    testApp.service.asset.rename(asset.persistedId, filename)
    val takenAt = LocalDateTime.parse(taken)
    testContext.setAssetDates(asset.persistedId, Some(takenAt), OffsetDateTime.of(takenAt, ZoneOffset.UTC))
    asset
  }

  /** A dated frame in triage, for `inSequence` to stamp into a Sequence */
  private def persistFrame(taken: String, filename: String): Asset = {
    val asset = testContext.persistAsset(isTriaged = true)
    testApp.service.asset.rename(asset.persistedId, filename)
    val takenAt = LocalDateTime.parse(taken)
    testContext.setAssetDates(asset.persistedId, Some(takenAt), OffsetDateTime.of(takenAt, ZoneOffset.UTC))
    asset
  }

  private def inSequence(frames: Asset*): String = {
    val sequenceId = BaseDao.genId
    testApp.txManager.withTransaction(testApp.DAO.asset.setSequence(frames.map(_.persistedId).toSet, sequenceId))
    sequenceId
  }

  private def search(host: String, repoId: String, params: Map[String, String], headers: Map[String, String] = jsonHeaders) =
    requests.get(s"$host/htmx/search/r/$repoId", params = params, headers = headers, cookies = testContext.cookies, check = false)

  // Identity encoding because the client cannot read a compressed empty body (the 204)
  private def htmlSearch(host: String, repoId: String, params: Map[String, String]) =
    search(host, repoId, params, headers = Map("Accept-Encoding" -> "identity"))

  private def cell(asset: Asset): String = s"""id="asset-${asset.persistedId}""""

  private def persistUndated(filename: String): Asset = {
    val asset = persistDated("2026-09-06T10:00:00", filename)
    testContext.setAssetDates(asset.persistedId, None, OffsetDateTime.parse("2026-09-06T12:00:00Z"))
    asset
  }

  test("Each result cell shows its media type, and Videos also show a play badge and duration") {

    /**
     * Setup:
     *
     * A logged-in user's repository with an imported image and a 65-second MP4 Video added directly as a completed asset.
     *
     * Assertions:
     *
     * Each cell names its media type, and only the Video's wears the play badge and shows its duration as 1:05.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    withServer(App) {
      host =>
        val image = testContext.persistAsset()
        val clip = testContext.insertAsset(
          testContext
            .makeAsset(filename = "clip.mp4")
            .copy(assetType = AssetType("video", "mp4", "video/mp4"), durationMs = Some(65_000L)))

        val page = htmlSearch(host, repoId, Map("sort" -> "filename0")).text()
        // Each cell's markup runs from its id to the next cell's
        val cells = page.split("""(?=id="asset-)""").toList
        val imageCell = cells.find(_.startsWith(cell(image))).get
        val clipCell = cells.find(_.startsWith(cell(clip))).get

        imageCell should include("""data-media-type="image"""")
        (imageCell should not).include("play-badge")
        (imageCell should not).include("""class="duration"""")
        clipCell should include("""data-media-type="video"""")
        clipCell should include("play-badge")
        clipCell should include("""<div class="duration" title="1:05">""")
    }
  }

  /**
   * A cell's folder path row as read from its markup: its tooltip, what is spoken after the icon's label, and its two visible
   * parts. `eye` is what its icon says of an External folder, none for a folder of the Library's own.
   */
  private case class PathRow(
      title: String,
      spoken: String,
      ancestors: String,
      name: String,
      isHidden: Boolean,
      eye: Option[Eye] = None)

  /** What marks an External asset: the eye, slashed where its original cannot be read */
  private enum Eye:
    case Open, Slashed

  /** The row of an asset in no folder */
  private val noPath = PathRow("", "", "", "", isHidden = true)

  /**
   * The row of a folder under the names above it, as the cell shows them: the separator goes with the folder's own name, if there
   * is one above it
   */
  private def pathRow(names: String*): PathRow = {
    val path = names.mkString(" › ")
    PathRow(
      title = path,
      spoken = path,
      ancestors = names.init.mkString(" › "),
      name = (if (names.size > 1) " › " else "") + names.last,
      isHidden = false)
  }

  /**
   * The folder path row of a cell, which has exactly one, after its file name and led by its icon, with every text as the markup
   * escapes it
   */
  private def pathRowOf(cell: String): PathRow = {
    "class=\"folderPath\"".r.findAllMatchIn(cell).size shouldBe 1
    val row = divIn(cell, """<div class="folderPath"""")
    val fileName = divIn(cell, """<div class="fileName"""")
    cell.substring(cell.indexOf(fileName) + fileName.length).trim should startWith(row)
    val Some(icon) = """<i class="fas fa-folder([^"]*)" aria-hidden="true"></i><span class="visually-hidden">([^<:]*): """.r
      .findFirstMatchIn(row)
      .map(found => (found.group(1), found.group(2))): @unchecked

    def textOf(part: String): String = {
      val text = s"""<span class="$part">([^<]*)</span>""".r.findAllMatchIn(row).map(_.group(1)).toList
      withClue(s"The $part in: $row\n")(text.size shouldBe 1)
      text.head
    }
    val opening = row.substring(0, row.indexOf('>') + 1)
    PathRow(
      title = "title=\"([^\"]*)\"".r.findFirstMatchIn(opening).get.group(1),
      spoken = textOf("spoken"),
      ancestors = textOf("ancestors"),
      name = textOf("name"),
      isHidden = opening.endsWith(" hidden>"),
      eye = icon match {
        case ("", "Folder") => None
        case (" external-icon", "External folder") => Some(Eye.Open)
        case (" external-icon unavailable", "External folder") => Some(Eye.Slashed)
        case other => fail(s"The icon and its label are $other")
      }
    )
  }

  /** The statements that read while the block runs, the server's requests included */
  private def readsDuring(block: => Unit): List[String] =
    LoggedLine.tracedDuring(block).map(_.message).filter(_.startsWith("SELECT SQL")).toList

  private def pathReadsDuring(block: => Unit): Int = readsDuring(block).count(_.contains("path_of"))

  /** The badge on the thumbnail of a cell, none for one of the Library's own; its markup must also hold the badge's spoken text */
  private def badgeOf(cell: String): Option[Eye] =
    if (!cell.contains("external-badge")) None
    else {
      val thumbnail = divIn(cell, """<div class="drag-drop"""")
      val badge = divIn(thumbnail, """<div class="external-badge""")
      badge should include(
        """<span class="visually-hidden">External asset<span class="away">, original unavailable</span></span>""")
      "external-badge( unavailable)?\"".r
        .findFirstMatchIn(badge)
        .map(found => if (found.group(1) == null) Eye.Open else Eye.Slashed)
    }

  test("The first and subsequent result pages mark only External assets with an External badge") {

    /**
     * Setup:
     *
     * A logged-in user's repository with two assets of the Library's own and two of an External folder, three cells to a page by
     * file name.
     *
     * Assertions:
     *
     * On the two pages only the cells of the two External assets carry `data-is-external`, by which the page's script leaves them
     * unchanged after a move by its dialog.
     */
    val repoId = testContext.persistRepository().persistedId
    login()
    val own = List.fill(2)(testContext.insertAsset())
    val external = addExternalAssets(addExternalFolder("Archive"), 2)

    withServer(App) {
      host =>
        val params = Map("rpp" -> "3", "sort" -> "filename0")
        val first = htmlSearch(host, repoId, params).text()
        val scrolledTo = params ++ Map("isContinuousScroll" -> "true", "after" -> cursorOf(first).head)
        val second = htmlSearch(host, repoId, scrolledTo).text()

        List(first, second).map(cellIds(_).size) shouldBe List(3, 1)
        for (asset <- own ++ external) withClue(s"$asset: ") {
          val List(tag) = List(first, second).flatMap(page => s"<div ${cell(asset)}[^>]*>".r.findFirstIn(page)): @unchecked
          tag.contains("""data-is-external="true"""") shouldBe asset.isExternal
        }
    }
  }

  test("External assets show a badge and folder icon throughout the results, with a slash when the original is unavailable") {

    /**
     * Setup:
     *
     * A Library with an asset of its own in the folder "Trips" and two External folders: "Archive" with an asset in "2026" and
     * one in "2025" whose file a scan has missed, and "Drive", whose directory cannot be read, with one asset. All four are in an
     * album and at a Location, and a named Person is on them. An Admin and a Guest are logged in.
     *
     * Assertions:
     *
     * Over Browse, flat and in each grouping, the album, the Person, the Location, a map area, as the map's crowded-pin panel
     * asks for one, and each External folder, only the cells of the External assets have the badge. It is slashed for the asset
     * whose file is gone and for Drive's. Their folder path rows have the External folder's icon, also for a folder below the top
     * one, and a screen reader hears it as an External folder. That icon is slashed for Drive alone, since Archive's directory
     * can be read. Only the cell whose file is gone says so, so that the page keeps its badge slashed.
     *
     * Edge cases:
     *
     * The Guest sees the same, and neither is told a path on the server or why a directory cannot be read. When paused, Drive is
     * no longer unavailable, and its cell is like any External asset's.
     */
    val library = testContext.persistRepository()
    val repoId = library.persistedId
    login()
    val own = testContext.insertAssetIn(testApp.service.folder.add("Trips"))
    val (archive, drive) = (addExternalFolder("Archive"), addExternalFolder("Drive"))
    val List(readable, gone) = List("2026", "2025").map(addExternalAsset(archive, _)): @unchecked
    val away = addExternalAsset(drive)
    val all = List(own, readable, gone, away)
    val reason = "the directory is on a drive that nobody is told of"
    testApp.txManager.withTransaction {
      val goneFile = testContext.externalMemory(archive).find(_.assetId == gone.id).get
      testApp.DAO.externalFile.wentAway(archive.persistedId, Set(goneFile.relPath), Util.utcNow) shouldBe 1
      testApp.DAO.externalFolder.setStatusReason(drive.persistedId, drive.path, Some(reason)) shouldBe 1
    }
    val ids = all.map(_.persistedId).toSet
    val album = testApp.service.album.addAssetsToNewAlbum("Best", ids).album
    val place = testApp.service.location.addLocation("Beach", 1, 2)
    testApp.service.location.setLocation(place.persistedId, ids)
    val ana = testApp.service.person.addPerson(Person(name = Some("Ana")))
    for ((asset, n) <- all.zipWithIndex) testContext.addTestFace(ana, asset, TestContext.unitVector(n))

    val S = Api.Field.Search
    val views: List[(Map[String, String], List[Asset])] = List(
      Map.empty -> all,
      Map(S.GROUP_BY -> "dateTaken") -> all,
      Map(S.GROUP_BY -> "location") -> all,
      Map(S.ALBUM_ID -> album.persistedId) -> all,
      Map(S.PERSON_ID -> ana.persistedId) -> all,
      Map(S.LOCATION_ID -> place.persistedId) -> all,
      Map(S.BBOX -> "0,0,10,10") -> all,
      Map(S.FOLDER_ID -> archive.folderId) -> List(readable, gone),
      Map(S.FOLDER_ID -> drive.folderId) -> List(away)
    )
    val badges = Map(own -> None, readable -> Some(Eye.Open), gone -> Some(Eye.Slashed), away -> Some(Eye.Slashed))
    val rows = Map(
      own -> pathRow("Trips"),
      readable -> pathRow("Archive", "2026").copy(eye = Some(Eye.Open)),
      gone -> pathRow("Archive", "2025").copy(eye = Some(Eye.Open)),
      away -> pathRow("Drive").copy(eye = Some(Eye.Slashed))
    )

    withServer(App) {
      host =>
        val guest = sessionOf(host, library, AccountType.Guest, Permissions.none)
        for ((cookies, who) <- List(testContext.cookies -> "Admin", guest -> "Guest"); (params, found) <- views)
          withClue(s"$who, $params: ") {
            val page = requests.get(s"$host/htmx/search/r/$repoId", params = params, cookies = cookies).text()
            cellIds(page) should have size found.size
            for (asset <- found) withClue(s"${asset.fileName} of ${rows(asset).title}: ") {
              val List(cell) = cellsOf(List(page), asset): @unchecked
              badgeOf(cell) shouldBe badges(asset)
              pathRowOf(cell) shouldBe rows(asset)
              cell.contains("""data-is-original-gone="true"""") shouldBe (asset == gone)
            }
            for (secret <- List(archive.path, drive.path, reason)) (page should not).include(secret)
          }

        testApp.service.externalFolder.pause(drive.persistedId)
        val List(paused) = cellsOf(List(htmlSearch(host, repoId, Map.empty).text()), away): @unchecked
        (badgeOf(paused), pathRowOf(paused).eye) shouldBe (Some(Eye.Open), Some(Eye.Open))
    }
  }

  /**
   * The folder icons of results outside their cells: the classes each adds to a folder's glyph, and whether an External folder's
   * label follows it, whose second part is heard if the icon is slashed
   */
  private def folderIconsOf(page: String): List[(String, Boolean)] = {
    val label = """<span class="visually-hidden">External folder<span class="away">, unavailable</span>: </span>"""
    val icon = """<i class="fas fa-folder([^"]*)" aria-hidden="true"></i>""".r
    val aboveCells = page.replaceAll("(?s)<div class=\"folderPath\".*?</div>", "")
    icon.findAllMatchIn(aboveCells).map(found => (found.group(1).trim, found.after.toString.startsWith(label))).toList
  }

  test("The results title and filter chip show the External folder icon with a slash while the folder is unavailable") {

    /**
     * Setup:
     *
     * A Library with the folder "Trips" and two External folders with an asset each: "Archive", in its folder "2026", and
     * "Drive", whose directory cannot be read. An Admin and a Guest are logged in.
     *
     * Assertions:
     *
     * The results of Archive, and those of its folder 2026, are under the External folder icon, which a screen reader hears.
     * Drive's is slashed, which is heard too. Trips has a plain folder's. Within a date range each has the icon on the folder's
     * filter chip. Empty results show the same icon.
     *
     * Edge cases:
     *
     * The Guest sees the same, and is told no path on the server nor why a directory cannot be read. When paused, Drive is no
     * longer unavailable. The map layout has the same title icon as the grid.
     */
    val library = testContext.persistRepository()
    val repoId = library.persistedId
    login()
    val trips = testApp.service.folder.add("Trips")
    testContext.insertAssetIn(trips): Unit
    val (archive, drive) = (addExternalFolder("Archive"), addExternalFolder("Drive"))
    val inArchive = addExternalAsset(archive, "2026")
    addExternalAsset(drive): Unit
    val reason = "the directory is on a drive that nobody is told of"
    testApp.txManager.withTransaction {
      testApp.DAO.externalFolder.setStatusReason(drive.persistedId, drive.path, Some(reason)) shouldBe 1
    }

    val S = Api.Field.Search
    val (mark, slashed) = ("external-icon", "external-icon unavailable")

    withServer(App) {
      host =>
        val guest = sessionOf(host, library, AccountType.Guest, Permissions.none)
        for (
          (cookies, isGuest) <- List(testContext.cookies -> false, guest -> true);
          (folderId, eye) <- List(
            archive.folderId -> Some(mark),
            inArchive.folderId -> Some(mark),
            drive.folderId -> Some(slashed),
            trips.persistedId -> None)
        ) withClue(s"${if (isGuest) "Guest" else "Admin"}, $folderId: ") {
          // The icons over the folder's results, narrowed by the parameters too
          def icons(params: (String, String)*): List[String] = {
            val page =
              requests
                .get(s"$host/htmx/search/r/$repoId", params = Map(S.FOLDER_ID -> folderId) ++ params, cookies = cookies)
                .text()
            for (secret <- List(archive.path, drive.path, reason)) (page should not).include(secret)
            folderIconsOf(page).map((classes, isLabelled) => s"$classes${if (isLabelled) ", labelled" else ""}")
          }
          val title = "kind-icon" + eye.fold("")(classes => s" $classes, labelled")
          icons() shouldBe List(title)
          icons(S.LAYOUT -> "map") shouldBe List(title)
          icons(S.IMPORTED_FROM -> "2020-01-01") shouldBe List(eye.fold("")(classes => s"$classes, labelled"))
          if (!isGuest)
            icons(S.VIEW -> Const.Search.View.TRIAGE) shouldBe
              List(title, eye.fold("")(classes => s"$classes, labelled"))
        }

        testApp.service.externalFolder.pause(drive.persistedId)
        folderIconsOf(htmlSearch(host, repoId, Map(S.FOLDER_ID -> drive.folderId)).text()) shouldBe
          List((s"kind-icon $mark", true))
    }
  }

  test("Each page checks original availability in one query if it contains External assets") {

    /**
     * Setup:
     *
     * A logged-in user's repository with an asset of its own in the folder "Trips", and two External folders with five and two
     * assets, the second of which cannot be read. Pages of one to seven assets by the time of their import, the newest first, so
     * that the asset of the Library's own comes last, on a page by itself.
     *
     * Assertions:
     *
     * A page of one External asset and one of all seven take as many statements each. One of these asks which originals are away.
     * A continuation page takes one for it too. The page with only the Library's own asset does not ask, and takes one statement
     * fewer than a page that does.
     */
    val repoId = testContext.persistRepository().persistedId
    login()
    val own = testContext.insertAssetIn(testApp.service.folder.add("Trips"))
    val (archive, drive) = (addExternalFolder("Archive"), addExternalFolder("Drive"))
    addExternalAssets(archive, 5)
    addExternalAssets(drive, 2)
    testApp.txManager.withTransaction {
      testApp.DAO.externalFolder.setStatusReason(drive.persistedId, drive.path, Some("away")) shouldBe 1
    }

    withServer(App) {
      host =>
        // The page, how many statements it read by, and how many of them asked of the External folders' files
        def read(params: (String, String)*): (String, Int, Int) = {
          var page = ""
          val reads = readsDuring { page = htmlSearch(host, repoId, Map("sort" -> "created_at1") ++ params).text() }
          (page, reads.size, reads.count(_.contains("external_file")))
        }
        // The first request of a server reads what later ones have in memory
        read("rpp" -> "1"): Unit

        val (one, ofOne, asked) = read("rpp" -> "1")
        val (seven, ofSeven, askedOfSeven) = read("rpp" -> "7")
        (cellIds(one).size, cellIds(seven).size) shouldBe (1, 7)
        (seven should not).include(own.persistedId)
        (asked, askedOfSeven) shouldBe (1, 1)
        ofOne shouldBe ofSeven

        def after(page: String, rpp: Int) =
          read("rpp" -> s"$rpp", "isContinuousScroll" -> "true", "after" -> cursorOf(page).head)
        val (_, ofContinued, askedOfContinued) = after(one, rpp = 6)
        askedOfContinued shouldBe 1
        val (last, ofLast, askedOfLast) = after(seven, rpp = 6)
        cellIds(last) shouldBe List(own.persistedId)
        (ofLast, askedOfLast) shouldBe (ofContinued - 1, 0)
    }
  }

  test("A result cell shows its folder name separately from the parent path") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Family" holding "Holidays 2024", which holds a folder whose name is markup,
     * quotes and an ampersand. An asset in that one, one in Family, and one at the top level. Browse's results, flat and grouped
     * by Date Taken.
     *
     * Assertions:
     *
     * Each cell has the one folder path row, after its file name, led by the folder icon, which a screen reader hears as
     * "Folder:" and then the path. The deepest folder's has the folders above apart from its own name, which carries the
     * separator before it, and the full path in its title; a top-level folder's has its name alone, with no separator. The asset
     * at the top level has the row too, empty and hidden.
     *
     * Edge cases:
     *
     * The name that is markup is escaped wherever the row has it.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    withServer(App) {
      host =>
        val folders = testApp.service.folder
        val family = folders.add("Family")
        val holidays = folders.add("Holidays 2024", family.id)
        val markup = folders.add("""<b title="x">R&D</b>""", holidays.id)
        val deep = testContext.insertAssetIn(markup)
        val shallow = testContext.insertAssetIn(family)
        val atTopLevel = testContext.insertAsset()

        for (shape <- gridShapes) withClue(s"$shape: ") {
          val page = htmlSearch(host, repoId, shape).text()
          def rowOf(asset: Asset): PathRow = {
            val List(cell) = cellsOf(List(page), asset): @unchecked
            pathRowOf(cell)
          }
          rowOf(deep) shouldBe pathRow("Family", "Holidays 2024", "&lt;b title=&quot;x&quot;&gt;R&amp;D&lt;/b&gt;")
          rowOf(shallow) shouldBe pathRow("Family")
          rowOf(atTopLevel) shouldBe noPath
          (page should not).include("<b title")
        }
    }
  }

  test("Triage shows paths for Triaged folders and Trash shows paths for deleted folders") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips". In Triage, an asset in the Triaged folder "Inbox" under Trips, one
     * in no folder and one moved onto the root folder. In the Trash, the asset of the folder "Old" under Trips, deleted with it.
     *
     * Assertions:
     *
     * In Triage the first asset's cell has the path Trips and Inbox, and in Browse with the triaged items shown it does too; the
     * other two have the row empty and hidden. In the Trash the recycled asset's cell has the path Trips and Old, though the
     * folder is deleted.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    withServer(App) {
      host =>
        val folders = testApp.service.folder
        val trips = folders.add("Trips")
        val inbox = folders.add("Inbox", trips.id, fromTriage = true)
        val old = folders.add("Old", trips.id)
        val inInbox = testContext.insertAssetIn(inbox, isTriaged = true)
        val inNoFolder = testContext.insertAsset(testContext.makeAsset(isTriaged = true))
        val atRoot = testContext.insertAsset(testContext.makeAsset(isTriaged = true))
        testApp.service.library.moveAssetsToFolder(Set(atRoot.persistedId), testContext.repository.rootFolderId)
        val recycled = testContext.insertAssetIn(old)
        testApp.service.library.deleteFolderById(old.persistedId)

        def rowIn(asset: Asset, params: (String, String)*): PathRow = {
          val List(cell) = cellsOf(List(htmlSearch(host, repoId, params.toMap).text()), asset): @unchecked
          pathRowOf(cell)
        }
        val inTriage = Api.Field.Search.VIEW -> Const.Search.View.TRIAGE
        rowIn(inInbox, inTriage) shouldBe pathRow("Trips", "Inbox")
        rowIn(inInbox, Api.Field.Search.TRIAGED -> "true") shouldBe pathRow("Trips", "Inbox")
        rowIn(inNoFolder, inTriage) shouldBe noPath
        rowIn(atRoot, inTriage) shouldBe noPath
        rowIn(recycled, Api.Field.Search.VIEW -> Const.Search.View.TRASHBIN) shouldBe pathRow("Trips", "Old")
    }
  }

  test("Each page loads folder paths once and shows the path in every asset cell") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folders "Trips" and "Work", "Lisbon" under Trips, and the Locations "Beach" and
     * "Lake". Four assets, by file name: one in Lisbon and Lake, one in Trips, one in Work, and one at the top level and in
     * Beach. Browse's results by file name, flat and grouped by Location, three cells to a page, each with its continuation.
     *
     * Assertions:
     *
     * Every cell has its asset's path, those of the continuations too. A page reads the paths of its folders in one statement,
     * whether the three of the flat first page or the one of a continuation.
     *
     * Edge cases:
     *
     * The flat continuation, whose only asset is at the top level, reads no path.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    withServer(App) {
      host =>
        val folders = testApp.service.folder
        val trips = folders.add("Trips")
        val lisbon = folders.add("Lisbon", trips.id)
        val work = folders.add("Work")
        def named(filename: String, folder: Option[Folder]): Asset =
          testContext.insertAsset(testContext.makeAsset(filename = filename, folder = folder))
        val inLisbon = named("a.jpg", Some(lisbon))
        val inTrips = named("b.jpg", Some(trips))
        val inWork = named("c.jpg", Some(work))
        val atTopLevel = named("d.jpg", None)
        for ((name, asset) <- List("Beach" -> atTopLevel, "Lake" -> inLisbon)) {
          val location = testApp.service.location.addLocation(name, 1, 2)
          testApp.service.location.setLocation(location.persistedId, Set(asset.persistedId))
        }
        val expected = List(
          inLisbon -> pathRow("Trips", "Lisbon"),
          inTrips -> pathRow("Trips"),
          inWork -> pathRow("Work"),
          atTopLevel -> noPath)

        // A first page with how many reads of paths it took, then the page after it with its own
        def walk(params: Map[String, String]): List[(String, Int)] = {
          def counted(params: Map[String, String]): (String, Int) = {
            var page = ""
            val reads = pathReadsDuring { page = htmlSearch(host, repoId, params).text() }
            (page, reads)
          }
          val first = counted(params + ("sort" -> "filename0"))
          val continued =
            params ++ Map("sort" -> "filename0", "isContinuousScroll" -> "true", "after" -> cursorOf(first._1).head)
          List(first, counted(continued))
        }

        val flat = walk(Map("rpp" -> "3"))
        flat.map(_._2) shouldBe List(1, 0)
        for ((asset, row) <- expected) withClue(s"${asset.fileName}: ") {
          cellsOf(flat.map(_._1), asset).map(pathRowOf) shouldBe List(row)
        }

        val byLocation = walk(Map("groupBy" -> "location", "rpp" -> "3"))
        byLocation.map(_._2) shouldBe List(1, 1)
        for ((asset, row) <- expected) withClue(s"By Location, ${asset.fileName}: ") {
          cellsOf(byLocation.map(_._1), asset).map(pathRowOf) shouldBe List(row)
        }
    }
  }

  /** A cell's Location row as read from its markup: its tooltip and the names it shows, each as the markup escapes it */
  private case class LocationRow(title: String, names: String, isHidden: Boolean)

  /** The Location row of a cell, which has exactly one, right after its folder path row and led by the Location icon */
  private def locationRowOf(cell: String): LocationRow = {
    "class=\"location\"".r.findAllMatchIn(cell).size shouldBe 1
    val row = divIn(cell, """<div class="location"""")
    val pathRow = divIn(cell, """<div class="folderPath"""")
    cell.substring(cell.indexOf(pathRow) + pathRow.length).trim should startWith(row)
    val icon = """<i class="fas fa-map-marker-alt" aria-hidden="true"></i><span class="visually-hidden">[^<]*</span>"""
    val names = s"""$icon([^<]*?)\\s*</div>""".r.findFirstMatchIn(row).map(_.group(1))
    withClue(s"The names in: $row\n")(names.isDefined shouldBe true)
    val opening = row.substring(0, row.indexOf('>') + 1)
    LocationRow(
      title = "title=\"([^\"]*)\"".r.findFirstMatchIn(opening).get.group(1),
      names = names.get,
      isHidden = opening.endsWith(" hidden>"))
  }

  test("Cells show their asset's Location, loaded in one query per page") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the Category "Italy" holding the Location "Rome", and a top-level Location whose name is
     * markup, quotes and an ampersand. Three assets, by file name: one in each Location, and one in none. Browse's results by
     * file name, flat and grouped by Location, two cells to a page, followed by cursor to the last page.
     *
     * Assertions:
     *
     * Every cell has one Location row, right after its folder path row and led by the Location icon. It shows the name of the
     * asset's Location, and its title has the Location's Category before it. Each page, first or continuation, reads the
     * Locations of its assets in one statement.
     *
     * Edge cases:
     *
     * The asset in no Location has the row too, empty and hidden. The name that is markup is escaped wherever the row has it.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    withServer(App) {
      host =>
        val locations = testApp.service.location
        val italy = locations.addCategory("Italy")
        val rome = locations.addLocation("Rome", 1, 2, Some(italy.persistedId))
        val markup = locations.addLocation("""Milan <b>&</b> "Old"""", 1, 2)
        def named(filename: String): Asset = testContext.insertAsset(testContext.makeAsset(filename = filename))
        val inRome = named("a.jpg")
        val inMarkup = named("b.jpg")
        val inNone = named("c.jpg")
        locations.setLocation(rome.persistedId, Set(inRome.persistedId))
        locations.setLocation(markup.persistedId, Set(inMarkup.persistedId))

        val escaped = "Milan &lt;b&gt;&amp;&lt;/b&gt; &quot;Old&quot;"
        val expected = List(
          inRome -> LocationRow("Italy › Rome", "Rome", isHidden = false),
          inMarkup -> LocationRow(escaped, escaped, isHidden = false),
          inNone -> LocationRow("", "", isHidden = true)
        )

        // Every page from the cursor on, each with how many reads of Locations it took
        def walk(params: Map[String, String], after: Option[String] = None): List[(String, Int)] = {
          var page = ""
          val asked = params ++ Map("sort" -> "filename0", "rpp" -> "2") ++
            after.map(cursor => Map("isContinuousScroll" -> "true", "after" -> cursor)).getOrElse(Map.empty)
          val reads = readsDuring { page = htmlSearch(host, repoId, asked).text() }.count(_.contains("JOIN location_asset la"))
          (page, reads) :: cursorOf(page).headOption.toList.flatMap(cursor => walk(params, Some(cursor)))
        }

        val flat = walk(Map.empty)
        flat.map(_._2) shouldBe List(1, 1)
        for ((asset, row) <- expected) withClue(s"${asset.fileName}: ") {
          cellsOf(flat.map(_._1), asset).map(locationRowOf) shouldBe List(row)
        }

        val byLocation = walk(Map("groupBy" -> "location"))
        byLocation.map(_._2) shouldBe List(1, 1)
        for ((asset, row) <- expected) withClue(s"By Location, ${asset.fileName}: ") {
          cellsOf(byLocation.map(_._1), asset).map(locationRowOf) shouldBe List(row)
        }
        for ((page, _) <- flat ++ byLocation) (page should not).include("Milan <b>")
    }
  }

  test("Location grouping renders paths and continues by cursor to No location") {

    /**
     * Setup:
     *
     * A Beach Location under the Italy category holding two undated assets, and a third asset in no Location, grouped by Location
     * one asset to a page.
     *
     * Assertions:
     *
     * The first page heads the group with its Category › Location path, and reflects the grouping in the Group menu and the
     * fragment. The continuation finishes Beach without repeating its header and opens No location.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    withServer(App) {
      host =>
        val category = testApp.service.location.addCategory("Italy")
        val location = testApp.service.location.addLocation("Beach", 1, 2, Some(category.persistedId))
        val first = persistUndated("a.jpg")
        val second = persistUndated("b.jpg")
        val unlocated = persistUndated("c.jpg")
        testApp.service.location.setLocation(location.persistedId, Set(first.persistedId, second.persistedId))
        val params = Map("groupBy" -> "location", "rpp" -> "1", "sort" -> "filename0")
        val page = htmlSearch(host, repoId, params)
        page.statusCode shouldBe 200
        page.text() should include(
          """<span class="place" title="Italy › Beach"><span class="category">Italy › </span><span class="name">Beach</span></span>""")
        page.text() should include(header(location.persistedId))
        // The Group menu reflects the grouping, and the grid carries it for its continuations
        page.text() should include(
          """data-app-search-group-by="location" data-app-search-group-direction="" aria-checked="true"""")
        page.text() should include("""data-results-group-by="location"""")
        page.text() should include("""data-results-group-direction=""""")
        page.text() should include(cell(first))
        val next = htmlSearch(
          host,
          repoId,
          params ++ Map("after" -> cursorOf(page.text()).head, "isContinuousScroll" -> "true", "rpp" -> "2"))
        next.statusCode shouldBe 200
        next.text().contains(header(location.persistedId)) shouldBe false
        ordered(next.text(), cell(second), noGroupHeader)
        ordered(next.text(), noGroupHeader, cell(unlocated))
    }
  }

  private def curateButton(sequenceId: String): String = s"""data-app-sequence-id="$sequenceId""""

  private val sequenceOption = """data-app-search-group-by="sequence""""

  test("Grouping by Sequence shows the first capture time and offers Curate for two or more frames") {

    /**
     * Setup:
     *
     * In triage: a Sequence of two frames, a Sequence of one, a frame in none, read grouped by Sequence one and then all to a
     * page.
     *
     * Assertions:
     *
     * Each header is the day and time of the group's first capture beside its count, with No sequence last. Only the Sequence of
     * two has a Curate button, naming it and carrying `Const.Curation.MIN_FRAMES`. A frame's cell is its plain ID. The Group menu
     * marks the option, and the grid carries the grouping, with no direction, for its continuations.
     *
     * Edge cases:
     *
     * A continuation that finishes a group repeats neither its header nor its button. A header has the day alone once the first
     * capture is a date with no time.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val a = persistFrame("2026-09-06T10:00:05", "a.jpg")
        val b = persistFrame("2026-09-06T10:00:07", "b.jpg")
        val lone = persistFrame("2026-09-06T14:30:00", "c.jpg")
        val loose = persistFrame("2026-09-05T08:00:00", "d.jpg")
        val burst = inSequence(a, b)
        val single = inSequence(lone)
        val params = Map(Api.Field.Search.VIEW -> "triage", Api.Field.Search.GROUP_BY -> "sequence", "sort" -> "filename0")

        val page = htmlSearch(host, repoId, params)
        page.statusCode shouldBe 200
        val html = page.text()
        html should include("""<time datetime="2026-09-06T10:00:05">Sunday, September 6, 2026, 10:00:05 AM</time>""")
        html should include("""<time datetime="2026-09-06T14:30">Sunday, September 6, 2026, 2:30:00 PM</time>""")
        ordered(html, header(burst), header(single))
        ordered(html, header(single), noGroupHeader)
        ordered(html, "(2 items)", curateButton(burst))
        html should include(
          s"""${curateButton(burst)} data-min-frames="${Const.Curation.MIN_FRAMES}" @click="$$dispatch(window.Const.events.curateRequested, { sequenceId: $$el.dataset.appSequenceId })">""")
        (html should not).include(curateButton(single))
        "data-app-sequence-id=".r.findAllIn(html).size shouldBe 1
        html should include(cell(a))
        html should include(cell(loose))
        (html should not).include(s"""id="asset-${a.persistedId}-in-""")
        html should include(s"""$sequenceOption data-app-search-group-direction="" aria-checked="true"""")
        html should include("""data-results-group-by="sequence"""")
        html should include("""data-results-group-direction=""""")

        // The page ends inside the burst: the next finishes it under the same header and opens the next group
        val first = htmlSearch(host, repoId, params + (Api.Field.Search.RESULTS_PER_PAGE -> "1")).text()
        first should include(curateButton(burst))
        val next = htmlSearch(
          host,
          repoId,
          params ++ Map(
            Api.Field.Search.AFTER -> cursorOf(first).head,
            Api.Field.Search.IS_CONTINUOUS_SCROLL -> "true",
            Api.Field.Search.RESULTS_PER_PAGE -> "3"
          )
        ).text()
        (next should not).include(header(burst))
        (next should not).include(curateButton(burst))
        ordered(next, cell(b), header(single))
        ordered(next, header(single), noGroupHeader)
        ordered(next, noGroupHeader, cell(loose))

        testApp.service.library
          .setDateAlone(lone.persistedId, CaptureDate(LocalDateTime.parse("2026-09-06T00:00"), CaptureDateSource.ManualDateOnly))
        htmlSearch(host, repoId, params).text() should include("""<time datetime="2026-09-06">Sunday, September 6, 2026</time>""")
    }
  }

  test("Curate is offered for a Sequence only when the search matches at least two of its frames") {

    /**
     * Setup:
     *
     * A Sequence of three frames, two of them in an album and one of them in another, read in triage over each album.
     *
     * Assertions:
     *
     * The button follows the count of the group's matching frames: two shown have it, one shown does not.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val a = persistFrame("2026-09-06T10:00:00", "a.jpg")
        val b = persistFrame("2026-09-06T10:00:01", "b.jpg")
        val c = persistFrame("2026-09-06T10:00:02", "c.jpg")
        val burst = inSequence(a, b, c)
        val two = testApp.service.album.add("Two")
        val one = testApp.service.album.add("One")
        testApp.service.album.addAssets(two.persistedId, Set(a.persistedId, b.persistedId))
        testApp.service.album.addAssets(one.persistedId, Set(c.persistedId))
        val params = Map(Api.Field.Search.VIEW -> "triage", Api.Field.Search.GROUP_BY -> "sequence")

        val overTwo = htmlSearch(host, repoId, params + (Api.Field.Search.ALBUM_ID -> two.persistedId)).text()
        overTwo should include(curateButton(burst))
        overTwo should include("(2 items)")
        val overOne = htmlSearch(host, repoId, params + (Api.Field.Search.ALBUM_ID -> one.persistedId)).text()
        overOne should include(header(burst))
        (overOne should not).include(curateButton(burst))
    }
  }

  test("With Curate own, the Curate action counts only the account's own frames in the Sequence") {

    /**
     * Setup:
     *
     * A User holding Curate own alone, logged in; in triage, a Sequence of two of its frames, and a Sequence of one of its frames
     * and two another account owns; read grouped by Sequence.
     *
     * Assertions:
     *
     * The first Sequence has its Curate button. The second has none, since only one of its three frames is the User's to curate,
     * too few for Curation.
     *
     * Edge cases:
     *
     * A User holding Curate all is offered Curate on both.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    testContext.grant(
      testContext.user,
      testContext.repository,
      altitude.core.models.Permissions.of(altitude.core.models.Permission.CurateOwn))
    login()

    withServer(App) {
      host =>
        val mine = inSequence(persistFrame("2026-09-06T10:00:00", "a.jpg"), persistFrame("2026-09-06T10:00:01", "b.jpg"))
        val ownInMixed = persistFrame("2026-09-07T10:00:00", "c.jpg")
        val theirs = List(persistFrame("2026-09-07T10:00:01", "d.jpg"), persistFrame("2026-09-07T10:00:02", "e.jpg"))
        // Persisted after the frames: persisting a frame needs the test context to hold a single account
        val other = testContext.persistUser()
        testApp.txManager.withTransaction {
          for (frame <- theirs)
            testApp.DAO.asset
              .updateByBySql("UPDATE asset SET owner_user_id = ? WHERE id = ?", List(other.persistedId, frame.persistedId))
        }
        val mixed = inSequence(ownInMixed :: theirs*)
        val params = Map(Api.Field.Search.VIEW -> "triage", Api.Field.Search.GROUP_BY -> "sequence")

        val html = htmlSearch(host, repoId, params).text()
        html should include(curateButton(mine))
        html should include(header(mixed))
        (html should not).include(curateButton(mixed))

        val curator = testContext.persistUser()
        testContext.grant(
          curator,
          testApp.service.repository.getById(repoId),
          altitude.core.models.Permissions.of(altitude.core.models.Permission.CurateAll))
        val all = requests
          .get(
            s"$host/htmx/search/r/$repoId",
            params = params,
            headers = Map("Accept-Encoding" -> "identity"),
            cookies = cookiesOf(host, curator))
          .text()
        all should include(curateButton(mine))
        all should include(curateButton(mixed))
    }
  }

  test("Sequence grouping is offered in Triage and ignored elsewhere") {

    /**
     * Setup:
     *
     * Two frames of one Sequence in triage, two assets in the library and one in the Trash, read in each view with and without
     * `groupBy=sequence`.
     *
     * Assertions:
     *
     * Only Triage's Group menu offers Sequence. Elsewhere the grouping is ignored rather than refused: no header, "No grouping"
     * checked and no grouping carried for continuations, while the URL keeps what was asked for, so a reload still knows it.
     *
     * Edge cases:
     *
     * A direction with the grouping is refused wherever it is asked for, as with a Location grouping. A continuation outside
     * Triage under the grouping is flat.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val a = persistFrame("2026-09-06T10:00:00", "a.jpg")
        val b = persistFrame("2026-09-06T10:00:01", "b.jpg")
        inSequence(a, b)
        persistDated("2026-09-06T11:00:00", "c.jpg")
        persistDated("2026-09-06T12:00:00", "d.jpg")
        testApp.service.library.recycleAssets(Set(testContext.insertAsset().persistedId))
        val locationOption = """data-app-search-group-by="location""""

        val triage = htmlSearch(host, repoId, Map(Api.Field.Search.VIEW -> "triage")).text()
        triage should include(sequenceOption)
        triage should include(locationOption)

        for (view <- List("repository", "trashbin")) withClue(view) {
          val plain = htmlSearch(host, repoId, Map(Api.Field.Search.VIEW -> view)).text()
          (plain should not).include(sequenceOption)
          plain should include(locationOption)

          val asked = htmlSearch(
            host,
            repoId,
            Map(Api.Field.Search.VIEW -> view, Api.Field.Search.GROUP_BY -> "sequence", Api.Field.Search.RESULTS_PER_PAGE -> "1"))
          asked.statusCode shouldBe 200
          (asked.text() should not).include("result-group")
          (asked.text() should not).include(sequenceOption)
          asked.text() should include("""data-app-search-group-by="" data-app-search-group-direction="" aria-checked="true"""")
          asked.text() should include("""data-results-group-by=""""")
          asked.headers("hx-replace-url").head should include("groupBy=sequence")
        }

        val elsewhere = Map(
          Api.Field.Search.VIEW -> "repository",
          Api.Field.Search.GROUP_BY -> "sequence",
          Api.Field.Search.RESULTS_PER_PAGE -> "1")
        val next = htmlSearch(
          host,
          repoId,
          elsewhere ++ Map(
            Api.Field.Search.AFTER -> cursorOf(htmlSearch(host, repoId, elsewhere).text()).head,
            Api.Field.Search.IS_CONTINUOUS_SCROLL -> "true")
        )
        next.statusCode shouldBe 200
        (next.text() should not).include("result-group")

        // The order is fixed: a direction is refused, in Triage and wherever else the grouping is asked for
        for (view <- List("triage", "repository")) withClue(view) {
          val refused = htmlSearch(
            host,
            repoId,
            Map(
              Api.Field.Search.VIEW -> view,
              Api.Field.Search.GROUP_BY -> "sequence",
              Api.Field.Search.GROUP_DIRECTION -> "asc"))
          refused.statusCode shouldBe 400
          refused.text() should include("groupDirection")
        }
    }
  }

  test("Location and bbox filter both grid shapes, and map layout ignores grouping and paging") {

    /**
     * Setup:
     *
     * A Beach Location pinned at 1, 2 with one undated member, and an undated asset outside it.
     *
     * Assertions:
     *
     * The Location and box filters narrow the ungrouped, Location and day grids to the member, and the fragment carries the
     * Location scope. The map layout plots and totals the whole search with the Group control disabled, keeping layout, Location
     * and box in the replaced URL. A malformed box or layout is a plain-text 400.
     *
     * Edge cases:
     *
     * The map layout ignores invalid grouping, cursor and paging parameters rather than refusing them. A latitude out of range
     * makes the box malformed.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    withServer(App) {
      host =>
        val location = testApp.service.location.addLocation("Beach", 1, 2)
        val member = persistUndated("a.jpg")
        val outside = persistUndated("b.jpg")
        testApp.service.location.setLocation(location.persistedId, Set(member.persistedId))
        val scope = Map("locationId" -> location.persistedId, "bbox" -> "0,0,10,10")
        for (group <- List(Map.empty[String, String], Map("groupBy" -> "location"), Map("groupBy" -> "dateTaken"))) {
          withClue(s"$group: ") {
            val grid = htmlSearch(host, repoId, scope ++ group)
            grid.statusCode shouldBe 200
            grid.text() should include(cell(member))
            grid.text().contains(s"asset-${outside.persistedId}") shouldBe false
            grid.text() should include(s"""data-results-location-id="${location.persistedId}"""")
          }
        }
        // In map layout the bbox is the panel's scope: the map's total and bounds cover the whole search, the URL keeps it
        val response = htmlSearch(
          host,
          repoId,
          scope ++ Map(
            "bbox" -> "50,50,60,60",
            "layout" -> "map",
            "groupBy" -> "bad",
            "groupDirection" -> "up",
            "after" -> "bad",
            "rpp" -> "0",
            "isContinuousScroll" -> "true")
        )
        response.statusCode shouldBe 200
        val page = response.text()
        page should include("""id="map"""")
        page should include("""data-map-bounds="1.0,2.0,1.0,2.0"""")
        page should include("""data-map-count="1"""")
        page should include("""data-results-total="1"""")
        page should include("""data-results-total-capped="false"""")
        page.contains("""id="assets"""") shouldBe false
        "(?s)<div id=\"groupMenuHost\".*?>".r.findFirstIn(page).get should include("data-choice-menu-disabled")
        page should include("""id="mapPanel" hidden""")
        page should include("""id="bboxScope"""")
        page should include("""data-results-layout="map"""")
        pressedLayout(page) shouldBe "map"
        val url = java.net.URLDecoder.decode(response.headers("hx-replace-url").head, "UTF-8")
        url should include("layout=map")
        url should include(s"locationId=${location.persistedId}")
        url should include("bbox=50,50,60,60")
        for (params <- List(Map("bbox" -> "bad"), Map("bbox" -> "-91,0,0,0"), Map("layout" -> "other"))) {
          withClue(s"$params: ") {
            val invalid = htmlSearch(host, repoId, params)
            invalid.statusCode shouldBe 400
            invalid.headers("content-type").head should include("text/plain")
          }
        }
    }
  }

  test("The No date header crosses a page boundary and is not repeated on continuation") {

    /**
     * Setup:
     *
     * Assets taken on 2026-09-05 and 2026-09-06 and two undated ones, grouped by capture day three to a page.
     *
     * Assertions:
     *
     * Descending, No date trails the dated days with its full count and no date element; the continuation adds the remaining
     * undated asset without another header and ends the cursor. Ascending, No date leads.
     *
     * Edge cases:
     *
     * This is SQLite's null placement, which the controller tests run on.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    withServer(App) {
      host =>
        val older = persistDated("2026-09-05T10:00:00", "a.jpg")
        val newer = persistDated("2026-09-06T10:00:00", "b.jpg")
        val first = persistUndated("c.jpg")
        val second = persistUndated("d.jpg")
        val params = Map("groupBy" -> "dateTaken", "groupDirection" -> "desc", "rpp" -> "3", "sort" -> "filename0")
        val page = htmlSearch(host, repoId, params).text()
        ordered(page, cell(newer), cell(older))
        ordered(page, cell(older), noGroupHeader)
        ordered(page, noGroupHeader, cell(first))
        page should include("""<span class="count" data-count="2">(2 items)</span>""")
        page should include("""class="result-group"""")
        page.contains("""<time datetime="">""") shouldBe false
        val next = htmlSearch(host, repoId, params ++ Map("after" -> cursorOf(page).head, "isContinuousScroll" -> "true")).text()
        next should include(cell(second))
        next.contains("""class="result-group"""") shouldBe false
        cursorOf(next) shouldBe Nil
        val ascending = htmlSearch(host, repoId, params + ("groupDirection" -> "asc")).text()
        ordered(ascending, noGroupHeader, cell(first))
        ordered(ascending, cell(second), cell(older))
    }
  }

  test("The no date badge follows the effective capture sort on grouped and ungrouped pages") {

    /**
     * Setup:
     *
     * One dated and one undated asset, searched ungrouped and grouped by capture day, under the capture time, import time and
     * filename sorts.
     *
     * Assertions:
     *
     * The no date badge and marker appear on the undated asset's cell alone, and only when sorted by capture time.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    withServer(App) {
      host =>
        val dated = persistDated("2026-09-06T10:00:00", "a.jpg")
        val undated = persistUndated("b.jpg")
        for {
          grouping <- List(Map.empty[String, String], Map("groupBy" -> "dateTaken"))
          sort <- List("original_created_at1", "created_at1", "filename0")
        } {
          val page = htmlSearch(host, repoId, grouping + ("sort" -> sort)).text()
          // Match rendered elements; class names also occur inside the response's style block.
          val badge = """<div class="no-date-marker">"""
          page.contains(badge) shouldBe (sort == "original_created_at1")
          page.contains("""alt-has-no-date="true"""") shouldBe (sort == "original_created_at1")
          val datedCell = page.substring(page.indexOf(cell(dated))).takeWhile(_ != '<')
          datedCell.contains("alt-has-no-date") shouldBe false
          if (sort == "original_created_at1") {
            val undatedCell = page.substring(page.indexOf(cell(undated)))
            undatedCell.takeWhile(_ != '<') should include("""alt-has-no-date="true"""")
            undatedCell should include(badge)
          }
        }
    }
  }

  private def header(day: String): String = s"""data-group-key="$day""""

  /** The header of the trailing group, of the assets with no date, Location or Sequence */
  private val noGroupHeader = header("")

  test("Results reject unknown parameters on first and subsequent pages") {

    /**
     * Setup:
     *
     * A logged-in user's repository with two assets, whose results are read one asset a page.
     *
     * Assertions:
     *
     * A first page and its continuation are each answered. The same two requests with a parameter the results do not know are
     * each a 400, so a filter under a misspelled name is never read as a search without it.
     *
     * Edge cases:
     *
     * A refusal is logged once, at WARN. The line holds the unknown name with its line break escaped, so the name cannot start a
     * line of its own, and never the parameter's value.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    testContext.insertAsset()
    testContext.insertAsset()

    withServer(App) {
      host =>
        val first = Map(Api.Field.Search.RESULTS_PER_PAGE -> "1")
        val page = htmlSearch(host, repoId, first)
        page.statusCode shouldBe 200
        val next = first ++
          Map(Api.Field.Search.AFTER -> cursorOf(page.text()).head, Api.Field.Search.IS_CONTINUOUS_SCROLL -> "true")
        htmlSearch(host, repoId, next).statusCode shouldBe 200

        for (params <- List(first, next)) withClue(s"${params.keys.mkString(", ")}: ") {
          htmlSearch(host, repoId, params + ("folder" -> "trips")).statusCode shouldBe 400
        }

        val warned = LoggedLine
          .during(htmlSearch(host, repoId, first + ("fol\nder" -> "value-kept-out-of-the-log")).statusCode shouldBe 400)
          .filter(_.level == Level.WARN)
        warned should have size 1
        warned.head.message should include("fol\\u000ader")
        (warned.head.message should not).include("\n")
        (warned.head.message should not).include("value-kept-out-of-the-log")
    }
  }

  private def pressedLayout(html: String): String =
    "(?s)aria-pressed=\"true\"\\s+data-app-search=\"click\" data-app-search-layout=\"([a-z]+)\"".r
      .findFirstMatchIn(html)
      .get
      .group(1)

  /** Every cursor on the page; a page carries at most one, on its last cell */
  private def cursorOf(html: String): List[String] =
    "data-app-search-after=\"([^\"]+)\"".r.findAllMatchIn(html).map(_.group(1)).toList

  /** `first` comes before `second` in `html`, both present */
  private def ordered(html: String, first: String, second: String): Unit = {
    html should include(first)
    html should include(second)
    (html.indexOf(first) < html.indexOf(second)) shouldBe true
  }

  private def cellIds(html: String): List[String] = "id=\"asset-([^\"]+)\"".r.findAllMatchIn(html).map(_.group(1)).toList

  /**
   * Writes `copies` copies of the asset, each with its version 1, straight to the tables, with "seeded-" IDs and checksums: more
   * assets than a test could import. Returns their removal, since every test shares the bundle's database.
   */
  private def seedCopies(repositoryId: String, template: Asset, copies: Int): () => Unit = {
    val (id, checksum) =
      if (testApp.dataSourceType == Const.DbEngineName.POSTGRES)
        ("'seeded-' || lpad(g.n::text, 29, '0')", "'seeded-' || lpad(g.n::text, 57, '0')")
      else ("printf('seeded-%029d', g.n)", "printf('seeded-%057d', g.n)")
    def run(sql: String, values: Object*): Unit =
      testApp.txManager.withTransaction(new QueryRunner().update(RequestContext.getConn, sql, values*): Unit)

    run(
      s"""WITH RECURSIVE g (n) AS (SELECT 1 UNION ALL SELECT n + 1 FROM g WHERE n < $copies)
         |INSERT INTO asset (id, repository_id, owner_user_id, original_owner, checksum, media_type, media_subtype, mime_type,
         |                   width, height, area_size, folder_id, filename, filename_sort, size_bytes, stored_bytes, is_triaged, is_recycled,
         |                   is_purged, is_pipeline_processed, original_created_at, created_at)
         |SELECT $id, repository_id, owner_user_id, original_owner, $checksum, media_type, media_subtype, mime_type,
         |       width, height, area_size, folder_id, filename, filename_sort, size_bytes, stored_bytes, is_triaged, is_recycled,
         |       is_purged, is_pipeline_processed, original_created_at, created_at
         |  FROM asset CROSS JOIN g
         | WHERE asset.id = ?""".stripMargin,
      template.persistedId
    )
    run(
      """INSERT INTO asset_version (repository_id, asset_id, version, file_key, checksum, media_type, media_subtype, mime_type,
        |                           filename, size_bytes, width, height, source, created_by_account_id, created_at)
        |SELECT repository_id, id, version, file_key, checksum, media_type, media_subtype, mime_type,
        |       filename, size_bytes, width, height, 'import', owner_user_id, created_at
        |  FROM asset
        | WHERE repository_id = ? AND id LIKE 'seeded-%'""".stripMargin,
      repositoryId
    )
    () => run("DELETE FROM asset WHERE repository_id = ? AND id LIKE 'seeded-%'", repositoryId)
  }

  test("The first page displays the capped search total and indicates the cap in every grid layout") {

    /**
     * Setup:
     *
     * A logged-in user's repository with one asset and as many copies as the cap a search counts to, 10,000: one match past it.
     *
     * Assertions:
     *
     * The first page of the flat grid, the grouped grid and the map layout each shows the cap that its own query counted to as
     * its total and says there are more.
     *
     * Edge cases:
     *
     * With the original recycled, exactly the cap's matches, each shows the cap and does not say there are more.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val template = testContext.insertAsset()
        val cap = Const.Search.TOTAL_CAP
        val layouts = List(
          Map.empty[String, String],
          Map(Api.Field.Search.GROUP_BY -> "dateTaken"),
          Map(Api.Field.Search.LAYOUT -> Const.Search.Layout.MAP))

        /** Each layout's first page of two assets shows the cap as its total, and says there are more or does not */
        def totals(isCapped: Boolean): Unit =
          for (layout <- layouts) withClue(s"$layout: ") {
            val page = htmlSearch(host, repoId, layout + ("rpp" -> "2")).text()
            page should include(s"""data-results-total="$cap"""")
            page should include(s"""data-results-total-capped="$isCapped"""")
          }

        val removeCopies = seedCopies(repoId, template, cap)
        try {
          totals(isCapped = true)
          testApp.service.library.recycleAssets(Set(template.persistedId))
          totals(isCapped = false)
        } finally removeCopies()
    }
  }

  test("Grouped HTML pages open each day with a header and carry the cursor on the last cell") {

    /**
     * Setup:
     *
     * Three assets taken on 2026-09-06 and one on 2026-09-05, grouped by capture day two to a page in filename order.
     *
     * Assertions:
     *
     * The first page is an HTML fragment whose replaced URL carries the grouping, with the day's header giving its whole count,
     * the overall total, cells in sort order and the grouping in the Group menu; only its last cell carries the cursor. The
     * continuation completes the day without repeating its header, opens the next and, as the last page, carries no cursor.
     *
     * Edge cases:
     *
     * Continuing after the remaining assets were recycled is a 204 with nothing to append.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val a1 = persistDated("2026-09-06T10:00:00", "a1.jpg")
        val a2 = persistDated("2026-09-06T09:00:00", "a2.jpg")
        val a3 = persistDated("2026-09-06T08:00:00", "a3.jpg")
        val b1 = persistDated("2026-09-05T08:00:00", "b1.jpg")

        val params = Map(
          Api.Field.Search.GROUP_BY -> "dateTaken",
          Api.Field.Search.GROUP_DIRECTION -> "desc",
          Api.Field.Search.RESULTS_PER_PAGE -> "2",
          Api.Field.Search.SORT -> "filename0"
        )

        val response = htmlSearch(host, repoId, params)
        response.statusCode shouldBe 200
        response.headers("content-type").head should include("text/html")
        response.headers("hx-replace-url").head should include("sort=filename0&groupBy=dateTaken&groupDirection=desc")
        val page1 = response.text()

        page1 should include("""<time datetime="2026-09-06">Sunday, September 6, 2026</time>""")
        page1 should include("""<span class="count" data-count="3">(3 items)</span>""")
        page1 should include("""data-results-total="4"""")
        page1 should include("""data-results-total-capped="false"""")
        page1.contains(header("2026-09-05")) shouldBe false
        ordered(page1, header("2026-09-06"), cell(a1))
        ordered(page1, cell(a1), cell(a2))
        page1.contains(cell(a3)) shouldBe false

        page1 should include(
          """data-app-search-group-by="dateTaken" data-app-search-group-direction="desc" aria-checked="true"""")
        page1 should include("""data-results-group-by="dateTaken"""")
        page1 should include("""data-results-group-direction="desc"""")

        val cursors = cursorOf(page1)
        cursors.length shouldBe 1
        ordered(page1, cell(a2), "data-app-search-after")

        // The continuation completes the day without repeating its header, then opens the next day; it is the last page
        val continued = htmlSearch(
          host,
          repoId,
          params + (Api.Field.Search.AFTER -> cursors.head) + (Api.Field.Search.IS_CONTINUOUS_SCROLL -> "true"))
        continued.statusCode shouldBe 200
        val page2 = continued.text()
        page2.contains("searchControl") shouldBe false
        page2.contains(header("2026-09-06")) shouldBe false
        ordered(page2, cell(a3), header("2026-09-05"))
        page2 should include("""<time datetime="2026-09-05">Saturday, September 5, 2026</time>""")
        ordered(page2, header("2026-09-05"), cell(b1))
        page2.contains("data-app-search-after") shouldBe false

        // Past the end, once the remaining assets left the results, there is nothing to append
        testApp.service.library.recycleAssets(Set(a3.persistedId, b1.persistedId))
        val past = htmlSearch(
          host,
          repoId,
          params + (Api.Field.Search.AFTER -> cursors.head) + (Api.Field.Search.IS_CONTINUOUS_SCROLL -> "true"))
        past.statusCode shouldBe 204
    }
  }

  test("Grouped HTML honors the view") {

    /**
     * Setup:
     *
     * Two assets taken on the same day, one of them recycled.
     *
     * Assertions:
     *
     * The date-grouped trash view shows only the recycled asset under its day, and the library view only the kept one.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val kept = persistDated("2026-09-06T10:00:00", "a1.jpg")
        val recycled = persistDated("2026-09-06T11:00:00", "a2.jpg")
        testApp.service.library.recycleAssets(Set(recycled.persistedId))

        val trash =
          htmlSearch(host, repoId, Map(Api.Field.Search.GROUP_BY -> "dateTaken", Api.Field.Search.VIEW -> "trashbin"))
        trash.statusCode shouldBe 200
        val trashPage = trash.text()
        ordered(trashPage, header("2026-09-06"), cell(recycled))
        trashPage.contains(cell(kept)) shouldBe false
        trashPage should include(
          """data-app-search-group-by="dateTaken" data-app-search-group-direction="desc" aria-checked="true"""")

        val library = htmlSearch(host, repoId, Map(Api.Field.Search.GROUP_BY -> "dateTaken")).text()
        ordered(library, header("2026-09-06"), cell(kept))
        library.contains(cell(recycled)) shouldBe false
    }
  }

  test("Invalid grouped requests are plain-text 400 errors") {

    /**
     * Setup:
     *
     * Two dated assets and a real cursor taken from a one-asset grouped page.
     *
     * Assertions:
     *
     * Every malformed or contradictory grouping, direction, cursor, page size or sort is a plain-text 400 naming the parameter at
     * fault. A cursor is refused for another search but accepted with another page size, and refused for its search once its
     * group key is edited.
     *
     * Edge cases:
     *
     * An empty groupBy, a dateImported grouping, a direction with the Location grouping, a cursor decoding to an empty JSON
     * object, the page sizes 0 and 501, and a valid cursor without isContinuousScroll.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        persistDated("2026-09-06T10:00:00", "a1.jpg")
        persistDated("2026-09-06T11:00:00", "a2.jpg")
        val grouped = Map(Api.Field.Search.GROUP_BY -> "dateTaken")
        val cursor = cursorOf(htmlSearch(host, repoId, grouped + (Api.Field.Search.RESULTS_PER_PAGE -> "1")).text()).head

        def rejected(params: Map[String, String]): String = {
          val response = htmlSearch(host, repoId, params)
          response.statusCode shouldBe 400
          response.headers("content-type").head should include("text/plain")
          response.text()
        }

        rejected(Map(Api.Field.Search.GROUP_BY -> "date")) should include("groupBy")
        rejected(Map(Api.Field.Search.GROUP_BY -> "dateImported")) should include("groupBy")
        rejected(Map(Api.Field.Search.GROUP_BY -> "")) should include("groupBy")
        rejected(Map(Api.Field.Search.GROUP_DIRECTION -> "asc")) should include("groupBy")
        rejected(grouped + (Api.Field.Search.GROUP_DIRECTION -> "up")) should include("groupDirection")
        // A Location grouping has a fixed order
        rejected(Map(Api.Field.Search.GROUP_BY -> "location", Api.Field.Search.GROUP_DIRECTION -> "asc")) should
          include("groupDirection")
        rejected(Map(Api.Field.Search.AFTER -> "abc")) should include("cursor")
        rejected(grouped + (Api.Field.Search.AFTER -> "abc")) should include("cursor")
        rejected(grouped + (Api.Field.Search.AFTER -> "e30")) should include("cursor")
        rejected(grouped + (Api.Field.Search.RESULTS_PER_PAGE -> "0")) should include("rpp")
        rejected(grouped + (Api.Field.Search.RESULTS_PER_PAGE -> "501")) should include("rpp")
        rejected(grouped + (Api.Field.Search.SORT -> "checksum0")) should include("sort")
        rejected(grouped + (Api.Field.Search.SORT -> "filename")) should include("sort")
        rejected(grouped + (Api.Field.Search.AFTER -> cursor)) should include("isContinuousScroll")

        // A cursor belongs to one search; the page size is not part of it
        rejected(
          grouped + (Api.Field.Search.GROUP_DIRECTION -> "asc") + (Api.Field.Search.AFTER -> cursor) +
            (Api.Field.Search.IS_CONTINUOUS_SCROLL -> "true")) should include("cursor")
        val otherPageSize = htmlSearch(
          host,
          repoId,
          grouped + (Api.Field.Search.RESULTS_PER_PAGE -> "5") + (Api.Field.Search.AFTER -> cursor) +
            (Api.Field.Search.IS_CONTINUOUS_SCROLL -> "true"))
        otherPageSize.statusCode shouldBe 200

        // A cursor edited by hand keeps its search's fingerprint, and is refused for the value it carries
        val edited = SearchCursor.decode(cursor).copy(key = Some("not a day")).encode
        rejected(grouped + (Api.Field.Search.AFTER -> edited) + (Api.Field.Search.IS_CONTINUOUS_SCROLL -> "true")) should
          include("cursor")
    }
  }

  test("An ungrouped request with an out-of-range page size returns a plain-text 400") {

    /**
     * Setup:
     *
     * Two dated assets, and the cursor of a one-asset first page.
     *
     * Assertions:
     *
     * A page size outside 1..500 is a plain-text 400 stating the bounds, on a first page and a continuation alike; 1 and 500 are
     * served.
     *
     * Edge cases:
     *
     * The page sizes 0, -1 and 501.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val older = persistDated("2026-09-06T10:00:00", "a1.jpg")
        val newer = persistDated("2026-09-07T10:00:00", "a2.jpg")

        val one = htmlSearch(host, repoId, Map(Api.Field.Search.RESULTS_PER_PAGE -> "1")).text()
        List(older, newer).count(asset => one.contains(cell(asset))) shouldBe 1
        val continuation = Map(Api.Field.Search.AFTER -> cursorOf(one).head, Api.Field.Search.IS_CONTINUOUS_SCROLL -> "true")

        def rejected(params: Map[String, String]): String = {
          val response = htmlSearch(host, repoId, params)
          response.statusCode shouldBe 400
          response.headers("content-type").head should include("text/plain")
          response.text()
        }

        // No page size reads every match, so it is refused like one past the bound
        for (rpp <- List("0", "-1", "501")) withClue(s"rpp=$rpp: ") {
          rejected(Map(Api.Field.Search.RESULTS_PER_PAGE -> rpp)) shouldBe "rpp must be between 1 and 500"
          rejected(continuation + (Api.Field.Search.RESULTS_PER_PAGE -> rpp)) shouldBe "rpp must be between 1 and 500"
        }

        val largest = htmlSearch(host, repoId, Map(Api.Field.Search.RESULTS_PER_PAGE -> "500"))
        largest.statusCode shouldBe 200
        List(older, newer).foreach(asset => largest.text() should include(cell(asset)))
    }
  }

  test("Text searches sort by Relevance by default, and Relevance requires text") {

    /**
     * Setup:
     *
     * beach.jpg taken on 2026-09-06 and sand.jpg taken on 2026-09-05 in the "Beach days" album, searched for "beach".
     *
     * Assertions:
     *
     * Search text defaults to the Relevance sort on every grid shape and the map layout, ranking the album match above the
     * file-name match; a sort the request names wins, and no usable text defaults to the newest import. A Relevance page
     * continues by cursor. The Relevance sort without usable text, or with a direction, is a plain-text 400.
     *
     * Edge cases:
     *
     * Text without a usable term ("- OR") is no text. The day grouping puts the two assets on different days, so their order is
     * not compared there.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val album = testApp.service.album.add("Beach days")
        val byName = persistDated("2026-09-06T10:00:00", "beach.jpg")
        val inAlbum = persistDated("2026-09-05T10:00:00", "sand.jpg")
        testApp.service.album.addAssets(album.persistedId, Set(inAlbum.persistedId))
        val text = Map(Api.Field.Search.QUERY_TEXT -> "beach")
        def effectiveSort(params: Map[String, String]): String = {
          val response = htmlSearch(host, repoId, params)
          response.statusCode shouldBe 200
          "sort=([^&#]+)".r.findFirstMatchIn(response.headers("hx-replace-url").head).get.group(1)
        }

        // The album outranks the file name, on a flat page and within a day or a Location
        for (group <- List(Map.empty[String, String], Map("groupBy" -> "location"), Map("groupBy" -> "dateTaken")))
          withClue(s"$group: ") {
            effectiveSort(text ++ group) shouldBe "relevance"
            if (!group.get("groupBy").contains("dateTaken"))
              ordered(htmlSearch(host, repoId, text ++ group).text(), cell(inAlbum), cell(byName))
          }
        effectiveSort(text + (Api.Field.Search.LAYOUT -> "map")) shouldBe "relevance"
        effectiveSort(text + (Api.Field.Search.SORT -> "filename0")) shouldBe "filename0"
        ordered(htmlSearch(host, repoId, text + (Api.Field.Search.SORT -> "filename0")).text(), cell(byName), cell(inAlbum))
        // No text, or text without a usable term, reads newest import first
        effectiveSort(Map()) shouldBe "created_at1"
        effectiveSort(Map(Api.Field.Search.QUERY_TEXT -> "- OR")) shouldBe "created_at1"

        // A Relevance page is continued by its cursor
        val grouped = text ++ Map("groupBy" -> "location", Api.Field.Search.RESULTS_PER_PAGE -> "1")
        val first = htmlSearch(host, repoId, grouped).text()
        first should include(cell(inAlbum))
        first.contains(cell(byName)) shouldBe false
        val next = htmlSearch(
          host,
          repoId,
          grouped ++ Map(Api.Field.Search.AFTER -> cursorOf(first).head, Api.Field.Search.IS_CONTINUOUS_SCROLL -> "true"))
        next.statusCode shouldBe 200
        next.text() should include(cell(byName))

        def rejected(params: Map[String, String]): String = {
          val response = htmlSearch(host, repoId, params)
          response.statusCode shouldBe 400
          response.headers("content-type").head should include("text/plain")
          response.text()
        }

        val byRelevance = Map(Api.Field.Search.SORT -> "relevance")
        rejected(byRelevance) should include("Search text")
        rejected(byRelevance + (Api.Field.Search.QUERY_TEXT -> "")) should include("Search text")
        rejected(byRelevance + (Api.Field.Search.QUERY_TEXT -> "- OR")) should include("Search text")
        rejected(byRelevance + ("groupBy" -> "dateTaken")) should include("Search text")
        rejected(byRelevance + (Api.Field.Search.LAYOUT -> "map")) should include("Search text")
        // Relevance is the whole value: it has no direction to append
        rejected(text + (Api.Field.Search.SORT -> "relevance0")) should include("sort")
    }
  }

  test("Results preserve Search text and offer Relevance only when text is present") {

    /**
     * Setup:
     *
     * One asset named beach.jpg, searched ungrouped, grouped by day and in map layout.
     *
     * Assertions:
     *
     * With Search text the fragment carries it and the Relevance option is selected, or offered unselected beside another named
     * sort. Without usable text the fragment's text is empty and Relevance is not offered.
     *
     * Edge cases:
     *
     * Text without a usable term ("- OR").
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        persistDated("2026-09-06T10:00:00", "beach.jpg")
        val relevanceOption = """data-app-search-sort="relevance""""
        val text = Map(Api.Field.Search.QUERY_TEXT -> "beach")

        for (shape <- List(Map.empty[String, String], Map("groupBy" -> "dateTaken"), Map(Api.Field.Search.LAYOUT -> "map")))
          withClue(s"$shape: ") {
            val withText = htmlSearch(host, repoId, text ++ shape).text()
            withText should include("""data-results-q="beach"""")
            withText should include(s"$relevanceOption aria-checked=\"true\"")

            // A sort the request names leaves Relevance on offer, not selected
            val byName = htmlSearch(host, repoId, text ++ shape + (Api.Field.Search.SORT -> "filename0")).text()
            byName should include(relevanceOption)
            byName.contains(s"$relevanceOption aria-checked=\"true\"") shouldBe false

            // No text, or text without a usable term, is no text: the server would refuse the Relevance sort
            for (noText <- List(Map.empty[String, String], Map(Api.Field.Search.QUERY_TEXT -> "- OR"))) {
              val page = htmlSearch(host, repoId, noText ++ shape).text()
              page should include("""data-results-q=""""")
              page.contains(relevanceOption) shouldBe false
            }
          }
    }
  }

  test("The Sort menu offers Date Updated in both directions and supports cursor pagination") {

    /**
     * Setup:
     *
     * Two assets, the one imported first updated last, searched with no sort, then by last update one to a page, in both
     * directions.
     *
     * Assertions:
     *
     * The menu offers Date Updated newest and oldest first, neither checked while the results are in another order. Sorted by it,
     * that option is checked, the first page holds the asset its direction puts first, and its cursor continues to the other.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val updatedLast = persistDated("2026-09-05T10:00:00", "a.jpg")
        val updatedFirst = persistDated("2026-09-06T10:00:00", "b.jpg")
        testContext.setAssetUpdatedAt(updatedLast.persistedId, OffsetDateTime.parse("2026-10-02T00:00:00Z"))
        testContext.setAssetUpdatedAt(updatedFirst.persistedId, OffsetDateTime.parse("2026-10-01T00:00:00Z"))
        def option(sort: String): String = s"""data-app-search-sort="$sort""""

        val unsorted = htmlSearch(host, repoId, Map()).text()
        for (
          (sort, order) <- List(
            ("updated_at1", List(updatedLast, updatedFirst)),
            ("updated_at0", List(updatedFirst, updatedLast)))
        )
          withClue(s"$sort: ") {
            unsorted should include(option(sort))
            unsorted.contains(s"""${option(sort)} aria-checked="true"""") shouldBe false

            val params = Map(Api.Field.Search.SORT -> sort, Api.Field.Search.RESULTS_PER_PAGE -> "1")
            val first = htmlSearch(host, repoId, params).text()
            first should include(s"""${option(sort)} aria-checked="true"""")
            first should include(cell(order.head))
            first.contains(cell(order.last)) shouldBe false

            val next = htmlSearch(
              host,
              repoId,
              params ++ Map(Api.Field.Search.AFTER -> cursorOf(first).head, Api.Field.Search.IS_CONTINUOUS_SCROLL -> "true"))
            next.statusCode shouldBe 200
            next.text() should include(cell(order.last))
          }
    }
  }

  test("The first page carries its search request and continuation pages omit it") {

    /**
     * Setup:
     *
     * Two assets, beach a.jpg and beach b.jpg, searched for "beach" one to a page: on the flat grid, grouped by Location, and in
     * map layout with a map area.
     *
     * Assertions:
     *
     * Each first page's fragment carries its request's query string, the map area in map layout included: read back, it names the
     * parameters as they were sent.
     *
     * Edge cases:
     *
     * Text with quotes, markup, an ampersand, a plus and a percent sign, which finds nothing: results with no cell carry their
     * request too. A continuation is the grid's next cells alone, with no request.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        persistUndated("beach a.jpg")
        persistUndated("beach b.jpg")

        /** The parameters a first page's fragment says it was asked with */
        def requestOf(page: String): Map[String, String] = {
          val query = "data-results-request=\"([^\"]*)\"".r.findFirstMatchIn(page).get.group(1).replace("&amp;", "&")
          query.split("&").map(_.split("=", 2).map(java.net.URLDecoder.decode(_, "UTF-8"))).map(pair => pair(0) -> pair(1)).toMap
        }

        val search = Map(
          Api.Field.Search.VIEW -> Const.Search.View.DEFAULT,
          Api.Field.Search.QUERY_TEXT -> "beach",
          Api.Field.Search.TRIAGED -> "true",
          Api.Field.Search.SORT -> "filename0",
          Api.Field.Search.RESULTS_PER_PAGE -> "1"
        )
        val unfound = search + (Api.Field.Search.QUERY_TEXT -> "\"harbor <dawn>\" & -dusk + 100%")
        val grouped = search + (Api.Field.Search.GROUP_BY -> "location")
        val map = search ++ Map(Api.Field.Search.LAYOUT -> Const.Search.Layout.MAP, Api.Field.Search.BBOX -> "-90,-180,90,180")
        for (params <- List(search, unfound, grouped, map)) withClue(s"$params: ") {
          val page = htmlSearch(host, repoId, params)
          page.statusCode shouldBe 200
          requestOf(page.text()) shouldBe params
        }

        for (params <- List(search, grouped)) withClue(s"$params: ") {
          val cursor = cursorOf(htmlSearch(host, repoId, params).text()).head
          val next = htmlSearch(
            host,
            repoId,
            params ++ Map(Api.Field.Search.AFTER -> cursor, Api.Field.Search.IS_CONTINUOUS_SCROLL -> "true"))
          next.statusCode shouldBe 200
          cursorOf(next.text()) shouldBe empty
          next.text() should include("beach b.jpg")
          (next.text() should not).include("data-results-request")
        }
    }
  }

  test("Search text with the trash view is a plain-text 400") {

    /**
     * Setup:
     *
     * An empty repository, searched in the trash view ungrouped, grouped by day and in map layout.
     *
     * Assertions:
     *
     * Search text in the trash is a plain-text 400 naming the trash. The trash alone, the trash with no usable term, and text in
     * another view are served.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val trash = Map(Api.Field.Search.VIEW -> "trashbin")
        val text = trash + (Api.Field.Search.QUERY_TEXT -> "beach")
        for (shape <- List(Map.empty[String, String], Map("groupBy" -> "dateTaken"), Map(Api.Field.Search.LAYOUT -> "map")))
          withClue(s"$shape: ") {
            val response = htmlSearch(host, repoId, text ++ shape)
            response.statusCode shouldBe 400
            response.headers("content-type").head should include("text/plain")
            response.text() should include("trash")
          }

        // The trash itself still opens, and text without a usable term is no text
        htmlSearch(host, repoId, trash).statusCode shouldBe 200
        htmlSearch(host, repoId, trash + (Api.Field.Search.QUERY_TEXT -> "- OR")).statusCode shouldBe 200
        // Every other view takes text
        htmlSearch(
          host,
          repoId,
          Map(Api.Field.Search.VIEW -> "triage", Api.Field.Search.QUERY_TEXT -> "beach")).statusCode shouldBe 200
    }
  }

  test("Browse excludes triaged assets unless requested, and Triage rejects triaged=false") {

    /**
     * Setup:
     *
     * A logged-in user's repository with a sorted asset and a triaged asset.
     *
     * Assertions:
     *
     * The repository view renders the sorted cell alone; with `triaged=true` both, and the replaced URL keeps the parameter. The
     * triage view with `triaged=false` is a plain-text 400 naming the view, in the map layout too.
     *
     * Edge cases:
     *
     * A `triaged` that is not a boolean is a 400.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val sorted = testContext.persistAsset()
        val triaged = testContext.persistAsset(isTriaged = true)

        val byDefault = htmlSearch(host, repoId, Map.empty).text()
        byDefault should include(cell(sorted))
        (byDefault should not).include(cell(triaged))

        val shown = htmlSearch(host, repoId, Map(Api.Field.Search.TRIAGED -> "true"))
        shown.statusCode shouldBe 200
        shown.text() should include(cell(sorted))
        shown.text() should include(cell(triaged))
        shown.headers("hx-replace-url").head should include("triaged=true")

        val contradiction = Map(Api.Field.Search.VIEW -> "triage", Api.Field.Search.TRIAGED -> "false")
        for (shape <- List(Map.empty[String, String], Map(Api.Field.Search.LAYOUT -> "map")))
          withClue(s"$shape: ") {
            val response = htmlSearch(host, repoId, contradiction ++ shape)
            response.statusCode shouldBe 400
            response.headers("content-type").head should include("text/plain")
            response.text() should include("triage")
          }

        htmlSearch(host, repoId, Map(Api.Field.Search.TRIAGED -> "maybe")).statusCode shouldBe 400
    }
  }

  test("The Triage view scoped to a folder shows the triaged assets of its subtree under the folder's path") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder Trips and its subfolder Italy: a triaged asset moved into each, a sorted
     * asset in Trips, a recycled triaged asset in Trips, and a triaged asset in no folder.
     *
     * Assertions:
     *
     * The Triage view scoped to Trips renders the two triaged assets of Trips and Italy and totals 2, titled by the folder as the
     * leaf, and carries the folder as the results' scope. Scoped to Italy it renders Italy's alone, with Trips as a crumb.
     *
     * Edge cases:
     *
     * The sorted, the recycled and the unfoldered triaged assets are left out.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val trips = testApp.service.folder.add("Trips")
        val italy = testApp.service.folder.add("Italy", parentId = trips.id)
        def triagedIn(folder: Option[Folder]) =
          testContext.insertAsset(testContext.makeAsset(folder = folder, isTriaged = true))
        val inTrips = triagedIn(Some(trips))
        val inItaly = triagedIn(Some(italy))
        val sorted = testContext.insertAsset(testContext.makeAsset(folder = Some(trips)))
        val recycled = triagedIn(Some(trips))
        testApp.service.library.recycleAssets(Set(recycled.persistedId))
        val unfoldered = triagedIn(None)

        def triage(folder: Folder) =
          htmlSearch(host, repoId, Map(Api.Field.Search.VIEW -> "triage", Api.Field.Search.FOLDER_ID -> folder.persistedId))

        val tripsResponse = triage(trips)
        tripsResponse.statusCode shouldBe 200
        val tripsPage = tripsResponse.text()
        cellIds(tripsPage).toSet shouldBe Set(inTrips.persistedId, inItaly.persistedId)
        for (other <- List(sorted, recycled, unfoldered)) (tripsPage should not).include(cell(other))
        tripsPage should include("""data-results-total="2"""")
        tripsPage should include("""<span class="leaf" title="Trips">Trips</span>""")
        tripsPage should include(s"""data-results-folder-id="${trips.persistedId}"""")

        val italyPage = triage(italy).text()
        cellIds(italyPage) shouldBe List(inItaly.persistedId)
        italyPage should include(s"""data-app-search-folder-id="${trips.persistedId}"""")
        italyPage should include("""<span class="leaf" title="Italy">Italy</span>""")
    }
  }

  test("Grouped requests require authentication and a repository the user can see") {

    /**
     * Setup:
     *
     * A logged-in user's repository, and a second user's repository holding one asset.
     *
     * Assertions:
     *
     * Without a login an HTML request is redirected and a JSON one is a 401. The other user's repository is a 404 showing none of
     * its assets, the same as for a repository that does not exist.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    val stranger = testContext.persistUser()
    val strangersRepo = testContext.persistRepository()
    testContext.grant(stranger, strangersRepo)
    testApp.service.repository.switchContextToRepository(strangersRepo)
    testApp.service.user.switchContextToUser(stranger)
    val foreign = testContext.persistAsset(repository = Some(strangersRepo), user = Some(stranger))

    withServer(App) {
      host =>
        val html = requests.get(
          s"$host/htmx/search/r/$repoId",
          params = Map(Api.Field.Search.GROUP_BY -> "dateTaken"),
          maxRedirects = 0,
          check = false)
        html.statusCode shouldBe 302

        val json = requests.get(
          s"$host/htmx/search/r/$repoId",
          params = Map(Api.Field.Search.GROUP_BY -> "dateTaken"),
          headers = jsonHeaders,
          check = false)
        json.statusCode shouldBe 401

        val foreignPage = htmlSearch(host, strangersRepo.persistedId, Map(Api.Field.Search.GROUP_BY -> "dateTaken"))
        foreignPage.statusCode shouldBe 404
        foreignPage.text().contains(cell(foreign)) shouldBe false

        // A repository that does not exist is answered the same way, so the two cannot be told apart
        htmlSearch(host, BaseDao.genId, Map(Api.Field.Search.GROUP_BY -> "dateTaken")).statusCode shouldBe 404
    }
  }

  test("Ungrouped pages carry a cursor until the last page, and the first page reports the total and whether it is capped") {

    /**
     * Setup:
     *
     * Three assets taken at the same moment, two to a page in filename order.
     *
     * Assertions:
     *
     * The first page carries the total, whether it is capped, and the next page's cursor on its last cell alone; the second page
     * holds the remaining asset with neither cursor nor total. A cursor without isContinuousScroll, a malformed one and one sent
     * with another sort are plain-text 400s.
     *
     * Edge cases:
     *
     * A continuation whose remaining assets have left the results is a 204 with nothing to append.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val List(a1, a2, a3) = List("a1.jpg", "a2.jpg", "a3.jpg").map(persistDated("2026-09-06T10:00:00", _)): @unchecked
        val params = Map(Api.Field.Search.RESULTS_PER_PAGE -> "2", Api.Field.Search.SORT -> "filename0")

        val page1 = htmlSearch(host, repoId, params).text()
        page1 should include("""data-results-total="3"""")
        page1 should include("""data-results-total-capped="false"""")
        ordered(page1, cell(a1), cell(a2))
        val cursors = cursorOf(page1)
        cursors.length shouldBe 1
        ordered(page1, cell(a2), "data-app-search-after")
        page1.contains(cell(a3)) shouldBe false

        val scroll = params + (Api.Field.Search.AFTER -> cursors.head) + (Api.Field.Search.IS_CONTINUOUS_SCROLL -> "true")
        val page2 = htmlSearch(host, repoId, scroll)
        page2.statusCode shouldBe 200
        page2.text() should include(cell(a3))
        page2.text().contains(cell(a2)) shouldBe false
        page2.text().contains("data-app-search-after") shouldBe false
        page2.text().contains("data-results-total") shouldBe false

        // A cursor continues the results of the search it was issued for
        for (
          refused <- List(
            params + (Api.Field.Search.AFTER -> cursors.head),
            scroll + (Api.Field.Search.AFTER -> "abc"),
            scroll + (Api.Field.Search.SORT -> "filename1"))
        ) {
          val response = htmlSearch(host, repoId, refused)
          response.statusCode shouldBe 400
          response.headers("content-type").head should include("text/plain")
        }

        // A continuation that finds no rows has nothing to append
        testApp.service.library.recycleAssets(Set(a3.persistedId))
        htmlSearch(host, repoId, scroll).statusCode shouldBe 204
    }
  }

  test("First-page thumbnails name both Previews to load at once, while subsequent pages leave them to the lazy loader") {

    /**
     * Setup:
     *
     * Two assets taken at the same moment, one to a page in filename order.
     *
     * Assertions:
     *
     * The first page's thumbnail names its Preview in src, and it and the Large Preview with their widths in srcset, so it paints
     * before any script runs. It names the same in data-src and data-srcset, so the lazy-image observer can release and reload
     * it. A continuation's names them in the last two alone.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val List(a1, a2) = List("a1.jpg", "a2.jpg").map(persistDated("2026-09-06T10:00:00", _)): @unchecked
        def sourcesOf(asset: Asset, prefix: String) = {
          val List(preview, large) =
            List("preview", "large-preview").map(kind => s"/content/r/$repoId/$kind/${asset.persistedId}"): @unchecked
          Map(s"${prefix}src" -> preview, s"${prefix}srcset" -> s"$preview 200w, $large 384w")
        }
        val params = Map(Api.Field.Search.RESULTS_PER_PAGE -> "1", Api.Field.Search.SORT -> "filename0")

        val page1 = htmlSearch(host, repoId, params).text()
        thumbnailSources(page1, a1) shouldBe sourcesOf(a1, "") ++ sourcesOf(a1, "data-")

        val page2 = htmlSearch(
          host,
          repoId,
          params + (Api.Field.Search.AFTER -> cursorOf(page1).head) + (Api.Field.Search.IS_CONTINUOUS_SCROLL -> "true")).text()
        thumbnailSources(page2, a2) shouldBe sourcesOf(a2, "data-")
    }
  }

  /** The attributes of the thumbnail in `asset`'s cell that name its images, by name */
  private def thumbnailSources(html: String, asset: Asset): Map[String, String] = {
    val img = "(?s)<img.*?>".r.findFirstIn(html.substring(html.indexOf(cell(asset)))).get
    """((?:data-)?src(?:set)?)="([^"]*)"""".r.findAllMatchIn(img).map(m => m.group(1) -> m.group(2)).toMap
  }

  test("Ungrouped results are an HTML grid, and a JSON request is a JSON 400") {

    /**
     * Setup:
     *
     * One dated asset.
     *
     * Assertions:
     *
     * Without an Accept header the ungrouped search is an HTML grid in grid layout, with no grouping, header or box scope. Asking
     * for JSON, by Accept or by Content-Type, is a 400 with a JSON error pointing to HTML.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val asset = persistDated("2026-09-06T10:00:00", "a1.jpg")

        val html = search(host, repoId, Map(), headers = Map())
        html.statusCode shouldBe 200
        html.headers("content-type").head should include("text/html")
        val page = html.text()
        page should include(cell(asset))
        page should include("""data-app-search-group-by="" data-app-search-group-direction="" aria-checked="true"""")
        page should include("""data-results-layout="grid"""")
        page should include("""data-results-group-by=""""")
        pressedLayout(page) shouldBe "grid"
        page.contains("""id="bboxScope"""") shouldBe false
        page.contains("""class="result-group"""") shouldBe false // the style block names it; no header is rendered

        // No client reads results as JSON: the detail modal walks the grid
        for (params <- Seq(Map[String, String](), Map(Api.Field.Search.GROUP_BY -> "dateTaken"))) {
          val json = search(host, repoId, params)
          json.statusCode shouldBe 400
          json.headers("content-type").head should include("application/json")
          ujson.read(json.text())("error").str should include("HTML")
        }

        val legacy = search(host, repoId, Map(), headers = Map("Content-Type" -> "application/json"))
        legacy.statusCode shouldBe 400
        legacy.headers("content-type").head should include("application/json")
        ujson.read(legacy.text())("error").str should include("HTML")
    }
  }

  test("Scoped results show a title block, and unscoped results show the total in the toolbar") {

    /**
     * Setup:
     *
     * A folder Iceland under Trips, holding an asset, an album, a Location Reykjavik under the category Countries, and an asset
     * named beach.jpg.
     *
     * Assertions:
     *
     * Unscoped results render no title block. A folder scope's block has the folder icon, the ancestors as search triggers, the
     * folder as the leaf and the way back to all results (a trigger clearing the person scope, which the search store widens to
     * every scope). An album's shows its name and creation day, a Location's its name and category, Search text the text and
     * where it searches. The folder's results keep the toolbar's total.
     *
     * Edge cases:
     *
     * The root folder is the whole repository and renders no title block. In the Triage view, Search text's title has another
     * subtitle, as it searches Triage.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        persistDated("2026-09-06T10:00:00", "beach.jpg")
        val trips = testApp.service.folder.add("Trips")
        val iceland = testApp.service.folder.add("Iceland", parentId = trips.id)
        testContext.insertAssetIn(iceland)
        val album = testApp.service.album.add("Best of Iceland")
        val countries = testApp.service.location.addCategory("Countries")
        val reykjavik = testApp.service.location.addLocation("Reykjavik", 64.1466, -21.9426, categoryId = countries.id)
        val total = """class="results-total""""
        val titleBlock = """class="results-title"""

        val unscoped = htmlSearch(host, repoId, Map.empty).text()
        unscoped should include(total)
        unscoped.contains(titleBlock) shouldBe false

        val folderPage = htmlSearch(host, repoId, Map(Api.Field.Search.FOLDER_ID -> iceland.persistedId)).text()
        folderPage should include(titleBlock)
        folderPage should include("fa-folder")
        folderPage should include(s"""data-app-search-folder-id="${trips.persistedId}"""")
        folderPage should include("""<span class="leaf" title="Iceland">Iceland</span>""")
        folderPage should include("""data-app-search-person-id=""""")
        folderPage should include(total)

        val rootPage = htmlSearch(host, repoId, Map(Api.Field.Search.FOLDER_ID -> testContext.repository.rootFolderId)).text()
        rootPage should include(total)
        rootPage.contains(titleBlock) shouldBe false

        val albumPage = htmlSearch(host, repoId, Map(Api.Field.Search.ALBUM_ID -> album.persistedId)).text()
        albumPage should include("fa-images")
        albumPage should include("Best of Iceland")
        val createdAt = testApp.service.album.getById(album.persistedId).createdAt.get
        // A moment the viewer's browser shows in its own zone
        albumPage should include(s"""<time datetime="${Util.instantOf(createdAt)}" x-data="localTime"""")

        val locationPage = htmlSearch(host, repoId, Map(Api.Field.Search.LOCATION_ID -> reykjavik.persistedId)).text()
        locationPage should include("fa-map-marker-alt")
        locationPage should include("Reykjavik")
        locationPage should include("""<div class="subtitle"><span title="Countries">Countries</span></div>""")

        val textPage = htmlSearch(host, repoId, Map(Api.Field.Search.QUERY_TEXT -> "beach")).text()
        textPage should include("fa-search")
        textPage should include("""<span class="query" title="beach">beach</span>""")

        val triageText = Map(Api.Field.Search.VIEW -> Const.Search.View.TRIAGE, Api.Field.Search.QUERY_TEXT -> "beach")
        val triageTextPage = htmlSearch(host, repoId, triageText).text()
        triageTextPage should include("""<span class="query" title="beach">beach</span>""")
        val subtitle = """<div class="subtitle">([^<]*)</div>""".r
        val List(inLibrary, inTriage) =
          List(textPage, triageTextPage).map(subtitle.findFirstMatchIn(_).get.group(1)): @unchecked
        (inTriage == inLibrary) shouldBe false
    }
  }

  private val toolbar = """<div id="searchControl""""

  private val selectAll = """<button id="selectAll""""

  private val selectVisible = """<button id="selectVisible""""
  private val selectStrong = """<button id="selectStrong""""

  test("The Select buttons follow the total when a Batch op is available in the view, with or without a description") {

    /**
     * Setup:
     *
     * A Library whose owner holds every Permission, with a User for each Permission holding that one alone, a User holding none
     * and a Guest. It holds two assets looking like "a cactus", one of them triaged, both taken on 6 September 2026, and one
     * asset in the Trash. The sorted one lies in the map area.
     *
     * Assertions:
     *
     * Browse's and Triage's results offer Select all to every account, a User with no Permission and a Guest included, and the
     * Trash's to a holder of Purge, Recycle or a Curate Permission alone: exactly those to whom the Batch ops bar of the same
     * results offers an op on everything. Outside the Trash the bar offers everyone Export, Organize the three moves of the
     * Actions menu and the two removals, Edit metadata the set date and the date shift, and Recycle or a Curate Permission, by
     * the view, Recycle. In the Trash it offers Purge or Restore. The button comes after the total and before the bar, on the
     * flat grid, on a grouped one, on the map and over a map area, where it also follows the chip. Visible is offered wherever
     * Select all is, except on the map.
     *
     * Edge cases:
     *
     * Curate selected, Stack and Unstack, which take picked assets alone, offer it to nobody. With a description Strong matches
     * only takes the place of Select all, in Browse or Triage, also where no result is a Weaker match.
     */
    testContext.persistRepository()
    val library = testContext.repository
    val repoId = library.persistedId
    login()
    val Seq(browse, triage, trash) =
      Seq(Const.Search.View.DEFAULT, Const.Search.View.TRIAGE, Const.Search.View.TRASHBIN): @unchecked
    val organizes = List(
      "batchMoveToFolderRequested",
      "batchAddToAlbumRequested",
      "batchSetLocationRequested",
      "batchAssetsRemovedFromAlbum",
      "batchAssetsRemovedFromLocation"
    )
    val ofPickedAlone = Set("batchCurateRequested", "batchStackRequested", "batchUnstackRequested")
    val (recycles, restores) = (List("batchAssetsRecycled"), List("batchAssetsRestored"))
    val dates = Permission.EditMetadata -> List("batchSetDateRequested", "batchShiftDateRequested")
    // Per view, the Permissions that bring an op on everything there, and the events the bar announces those ops by
    val holders = Map(
      browse -> Map(Permission.Organize -> organizes, dates, Permission.Recycle -> recycles),
      triage -> Map(Permission.Organize -> organizes, dates, Permission.CurateOwn -> recycles, Permission.CurateAll -> recycles),
      trash -> Map(
        Permission.Purge -> List("batchAssetsPurged"),
        Permission.Recycle -> restores,
        Permission.CurateOwn -> restores,
        Permission.CurateAll -> restores)
    )

    withServer(App) {
      host =>
        // The owner's, so made before the other accounts are
        val description = "a cactus"
        val taken = LocalDateTime.parse("2026-09-06T10:00:00")
        for (triaged <- List(false, true)) {
          val asset = lookingLike(description, 0.9, seed = 1, isTriaged = triaged)
          testContext.setAssetDates(asset.persistedId, Some(taken), OffsetDateTime.of(taken, ZoneOffset.UTC))
          if (!triaged) testContext.setAssetCoordinates(asset.persistedId, 5, 5)
        }
        testApp.service.library.recycleAssets(Set(testContext.insertAsset().persistedId))

        def results(cookies: Map[String, java.net.HttpCookie], view: String): String = {
          val response = requests
            .get(s"$host/htmx/search/r/$repoId", params = Map(Api.Field.Search.VIEW -> view), cookies = cookies, check = false)
          response.statusCode shouldBe 200
          response.text()
        }
        // The bar holds the Trash's ops after every other view's, and the page shows its view's
        def opsOnEverything(page: String, view: String): List[String] = {
          val Array(elsewhere, inTrash) =
            page.split(java.util.regex.Pattern.quote("""x-if="$store.currentView.isTrashBinView()"""")): @unchecked
          batchEventsIn(if (view == trash) inTrash else elsewhere).filterNot(ofPickedAlone.contains)
        }

        def offers(cookies: Map[String, java.net.HttpCookie], view: String, byPermission: List[String]) = {
          val ops = byPermission ++ Option.when(view != trash)("batchExportRequested")
          val page = results(cookies, view)
          page.contains(selectAll) shouldBe ops.nonEmpty
          page.contains(selectVisible) shouldBe ops.nonEmpty
          opsOnEverything(page, view).sorted shouldBe ops.sorted
        }

        for (permission <- Permission.values) {
          val cookies = sessionOf(host, library, AccountType.User, Permissions.of(permission))
          for ((view, ops) <- holders)
            withClue(s"[$permission in $view]: ")(offers(cookies, view, ops.getOrElse(permission, Nil)))
        }
        val bare = sessionOf(host, library, AccountType.User, Permissions.none)
        for (view <- holders.keys) withClue(s"[No Permission in $view]: ")(offers(bare, view, Nil))
        withClue("A Guest: ")(offers(sessionOf(host, library, AccountType.Guest, Permissions.none), browse, Nil))

        val total = """class="results-total""""
        val bar = """class="batch-ops""""
        val onMap = Map(Api.Field.Search.LAYOUT -> Const.Search.Layout.MAP)
        for (
          params <- List(
            Map.empty,
            Map(Api.Field.Search.GROUP_BY -> "dateTaken"),
            onMap,
            Map(Api.Field.Search.VIEW -> trash)
          )
        ) withClue(s"$params: ") {
          val page = htmlSearch(host, repoId, params).text()
          ordered(page, total, selectAll)
          ordered(page, selectAll, bar)
          page.contains(selectVisible) shouldBe params != onMap
        }
        for (layout <- List(Map.empty, onMap)) withClue(s"$layout: ") {
          ordered(
            htmlSearch(host, repoId, layout + (Api.Field.Search.BBOX -> "0,0,10,10")).text(),
            """id="bboxScope"""",
            selectAll)
        }

        val thatDay = Map(Api.Field.Search.TAKEN_FROM -> "2026-09-06", Api.Field.Search.TAKEN_TO -> "2026-09-06")
        for (view <- List(browse, triage)) withClue(s"[$view]: ") {
          val filtered = thatDay + (Api.Field.Search.VIEW -> view)
          for (
            (params, offered, absent) <- List(
              (filtered, selectAll, selectStrong),
              (filtered + ("describe" -> description), selectStrong, selectAll))
          ) withClue(s"$params: ") {
            val page = htmlSearch(host, repoId, params).text()
            page should include("""data-results-total="1"""")
            ordered(page, offered, selectVisible)
            ordered(page, selectVisible, bar)
            (page should not).include(absent)
          }
        }
    }
  }

  test("Browse and Trash show empty grid results, and Browse links to matching triaged items when hidden") {

    /**
     * Setup:
     *
     * A logged-in user's repository whose one live asset is triaged, in the folder "Trips", beside the empty folder "Empty"; and
     * a Guest of the same repository.
     *
     * Assertions:
     *
     * Browse with triaged items hidden, for Trips and for the whole of it, on the grid and grouped by date, shows the empty state
     * as a status under the folder's icon, or Browse's own for the whole of it, then a search trigger showing the triaged items
     * in place. Empty shows it with no link. The empty Trash shows it under the Trash's icon; once an asset of "Old" is recycled,
     * the Trash narrowed to Empty has another headline, under the folder's icon. None of these pages has the toolbar.
     *
     * Edge cases:
     *
     * With triaged items shown, Trips holds its cell and no empty state, and Empty offers no link, as they are shown already. The
     * empty map shows no empty state and keeps the toolbar, which leads back to the grid. A map area with nothing in it is named
     * in the empty state by the chip that clears it. The Guest, who never sees triaged items, is shown Browse's empty state with
     * no link. The whole Trash, holding an asset, shows none.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val owner = testContext.user
        val guest = testContext.persistUser(Some(testContext.makeUser().copy(accountType = AccountType.Guest)))
        testContext.grant(guest, testContext.repository, Permissions.none)
        val trips = testApp.service.folder.add("Trips")
        val empty = testApp.service.folder.add("Empty")
        val triaged = testContext.insertAsset(testContext.makeAsset(folder = Some(trips), user = Some(owner), isTriaged = true))

        val emptyStateStart = """<div id="emptyResults""""
        def emptyStateOf(page: String): String = {
          page should include(emptyStateStart)
          (page should not).include(toolbar)
          // The results title comes before it, so an icon found from here on is the empty state's
          page.substring(page.indexOf(emptyStateStart))
        }
        def headlineOf(emptyState: String): String =
          """<p class="headline">([^<]*)</p>""".r.findFirstMatchIn(emptyState).get.group(1)
        def icon(name: String): String = s"""<i class="fas $name" aria-hidden="true"></i>"""
        val showTriaged = """<a href="#" data-app-search="click" data-app-search-triaged="true">"""
        val triagedShown = Map(Api.Field.Search.TRIAGED -> "true")
        val byDate = Map(Api.Field.Search.GROUP_BY -> "dateTaken", Api.Field.Search.GROUP_DIRECTION -> "desc")
        val inTrash = Map(Api.Field.Search.VIEW -> Const.Search.View.TRASHBIN)

        val withTriaged = List(Map(Api.Field.Search.FOLDER_ID -> trips.persistedId) -> "fa-folder", Map.empty -> "fa-database")
        for ((params, scopeIcon) <- withTriaged; grouping <- List(Map.empty, byDate))
          withClue(params ++ grouping) {
            val emptyState = emptyStateOf(htmlSearch(host, repoId, params ++ grouping).text())
            emptyState should include("""role="status"""")
            emptyState should include(icon(scopeIcon))
            emptyState should include(showTriaged)
          }

        val tripsShown = htmlSearch(host, repoId, Map(Api.Field.Search.FOLDER_ID -> trips.persistedId) ++ triagedShown).text()
        tripsShown should include(cell(triaged))
        tripsShown should include(toolbar)
        (tripsShown should not).include("emptyResults")

        for (params <- List(Map.empty, triagedShown))
          withClue(params) {
            val emptyState =
              emptyStateOf(htmlSearch(host, repoId, Map(Api.Field.Search.FOLDER_ID -> empty.persistedId) ++ params).text())
            emptyState should include(icon("fa-folder"))
            (emptyState should not).include(showTriaged)
          }

        val onTheMap =
          htmlSearch(host, repoId, Map(Api.Field.Search.FOLDER_ID -> trips.persistedId, Api.Field.Search.LAYOUT -> "map")).text()
        onTheMap should include("""data-results-total="0"""")
        onTheMap should include(toolbar)
        (onTheMap should not).include("emptyResults")

        emptyStateOf(htmlSearch(host, repoId, Map(Api.Field.Search.BBOX -> "0,0,10,10")).text()) should include(
          """id="bboxScope"""")

        val asGuest = requests
          .get(s"$host/htmx/search/r/$repoId", cookies = cookiesOf(host, guest), headers = Map("Accept-Encoding" -> "identity"))
          .text()
        (emptyStateOf(asGuest) should not).include(showTriaged)

        val emptyTrash = emptyStateOf(htmlSearch(host, repoId, inTrash).text())
        emptyTrash should include("""role="status"""")
        emptyTrash should include(icon("fa-trash"))

        val old = testApp.service.folder.add("Old")
        testApp.service.library.recycleAssets(
          Set(testContext.insertAsset(testContext.makeAsset(folder = Some(old), user = Some(owner))).persistedId))

        val emptyInTrash =
          emptyStateOf(htmlSearch(host, repoId, inTrash ++ Map(Api.Field.Search.FOLDER_ID -> empty.persistedId)).text())
        emptyInTrash should include(icon("fa-folder"))
        (headlineOf(emptyInTrash) == headlineOf(emptyTrash)) shouldBe false

        (htmlSearch(host, repoId, inTrash).text() should not).include("emptyResults")
    }
  }

  test("Browse of an empty Library offers Import and a guide to those who can use them") {

    /**
     * Setup:
     *
     * A logged-in user's repository with no assets and one folder, and a Guest of the same repository who holds no Permission.
     * Later one asset is imported into Triage, recycled and marked for purging.
     *
     * Assertions:
     *
     * Browse, on the grid and grouped by date, marks its empty state as that of an empty Library, links to the Import page and
     * shows the first-use guide. The Guest gets the mark alone.
     *
     * Edge cases:
     *
     * The folder, a map area and the Trash show the ordinary empty state. So does Browse while the Library's one asset is in
     * Triage or in the Trash. Once that asset is marked for purging, the Library is empty again.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val owner = testContext.user
        val guest = testContext.persistUser(Some(testContext.makeUser().copy(accountType = AccountType.Guest)))
        testContext.grant(guest, testContext.repository, Permissions.none)
        val folder = testApp.service.folder.add("Trips")

        val emptyLibrary = """id="emptyLibrary""""
        val importLink = s"""href="${Urls.Page.imports(repoId)}""""
        val guide = """id="firstUseGuide""""

        for (params <- gridShapes)
          withClue(params) {
            val page = htmlSearch(host, repoId, params).text()
            page should include(emptyLibrary)
            page should include(importLink)
            page should include(guide)
          }

        val asGuest = requests
          .get(s"$host/htmx/search/r/$repoId", cookies = cookiesOf(host, guest), headers = Map("Accept-Encoding" -> "identity"))
          .text()
        asGuest should include(emptyLibrary)
        (asGuest should not).include(importLink)
        (asGuest should not).include(guide)

        def showsOrdinaryEmptyState(params: Map[String, String]): Unit =
          withClue(params) {
            val page = htmlSearch(host, repoId, params).text()
            page should include("""id="emptyResults"""")
            (page should not).include(emptyLibrary)
          }

        showsOrdinaryEmptyState(Map(Api.Field.Search.FOLDER_ID -> folder.persistedId))
        showsOrdinaryEmptyState(Map(Api.Field.Search.BBOX -> "0,0,10,10"))
        showsOrdinaryEmptyState(Map(Api.Field.Search.VIEW -> Const.Search.View.TRASHBIN))

        val asset = testContext.insertAsset(testContext.makeAsset(user = Some(owner), isTriaged = true))
        showsOrdinaryEmptyState(Map.empty)

        testApp.service.library.recycleAssets(Set(asset.persistedId))
        showsOrdinaryEmptyState(Map.empty)

        testApp.service.purge.purgeSelectedAssets(Set(asset.persistedId))
        htmlSearch(host, repoId, Map.empty).text() should include(emptyLibrary)
    }
  }

  test("A subset narrows the results in Triage and Browse, titles them and stays in the replaced URL") {

    /**
     * Setup:
     *
     * A logged-in user's repository with three triaged assets, one with a Face of an unnamed person, one with a Face of a named
     * person, one in the Location "Beach", and a sorted asset with a Face of the unnamed person.
     *
     * Assertions:
     *
     * In Triage, `subset=unknownPeople` renders the asset with the unknown person alone, under its title with the way back, and
     * `subset=noLocation` the two assets in no Location under theirs; both grid shapes and the map layout render the title, and
     * the replaced URL keeps the subset. In Browse, `subset=unknownPeople` renders the sorted asset with the unknown person.
     *
     * Edge cases:
     *
     * An unknown or empty subset is a plain-text 400, in the grid and in the map layout.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val unknown = testApp.service.person.addPerson(Person())
        val named = testApp.service.person.addPerson(Person(name = Some("Alice")))
        def withFaceOf(person: Person, isTriaged: Boolean): Asset = {
          val asset = testContext.persistAsset(isTriaged = isTriaged)
          testContext.addTestFace(person, asset, TestContext.unitVector(1))
          asset
        }
        val withUnknown = withFaceOf(unknown, isTriaged = true)
        val withNamed = withFaceOf(named, isTriaged = true)
        val inBeach = testContext.persistAsset(isTriaged = true)
        val beach = testApp.service.location.addLocation("Beach", 1, 2)
        testApp.service.location.setLocation(beach.persistedId, Set(inBeach.persistedId))
        val sortedWithUnknown = withFaceOf(unknown, isTriaged = false)
        val triage = Map(Api.Field.Search.VIEW -> Const.Search.View.TRIAGE)
        val unknownPeople = Map(Api.Field.Search.SUBSET -> TriageSubset.UnknownPeople.apiValue)
        val noLocation = Map(Api.Field.Search.SUBSET -> TriageSubset.NoLocation.apiValue)

        for (shape <- List(Map.empty[String, String], Map("groupBy" -> "dateTaken"))) withClue(s"$shape: ") {
          val response = htmlSearch(host, repoId, triage ++ unknownPeople ++ shape)
          response.statusCode shouldBe 200
          val page = response.text()
          page should include(cell(withUnknown))
          (page should not).include(cell(withNamed))
          (page should not).include(cell(inBeach))
          page should include("""class="results-title"""")
          page should include("fa-user-secret")
          page should include(s"""<span class="name">${TriageSubset.UnknownPeople.label}</span>""")
          page should include("""data-app-search-person-id=""""")
          java.net.URLDecoder.decode(response.headers("hx-replace-url").head, "UTF-8") should include(
            s"subset=${TriageSubset.UnknownPeople.apiValue}")
        }

        val noLocationResponse = htmlSearch(host, repoId, triage ++ noLocation)
        val noLocationPage = noLocationResponse.text()
        noLocationPage should include(cell(withUnknown))
        noLocationPage should include(cell(withNamed))
        (noLocationPage should not).include(cell(inBeach))
        noLocationPage should include("fa-map-marker-alt slashed")
        noLocationPage should include(s"""<span class="name">${TriageSubset.NoLocation.label}</span>""")
        noLocationResponse.headers("hx-replace-url").head should include(s"subset=${TriageSubset.NoLocation.apiValue}")

        val map = htmlSearch(host, repoId, triage ++ noLocation + (Api.Field.Search.LAYOUT -> Const.Search.Layout.MAP))
        map.statusCode shouldBe 200
        map.text() should include("""data-results-total="2"""")
        map.text() should include(s"""<span class="name">${TriageSubset.NoLocation.label}</span>""")
        map.headers("hx-replace-url").head should include(s"subset=${TriageSubset.NoLocation.apiValue}")

        val browse = htmlSearch(host, repoId, unknownPeople).text()
        browse should include(cell(sortedWithUnknown))
        (browse should not).include(cell(withUnknown))

        for (
          subset <- List("everyone", "");
          shape <- List(Map.empty[String, String], Map(Api.Field.Search.LAYOUT -> Const.Search.Layout.MAP))
        ) withClue(s"'$subset' $shape: ") {
          val response = htmlSearch(host, repoId, triage ++ shape + (Api.Field.Search.SUBSET -> subset))
          response.statusCode shouldBe 400
          response.headers("content-type").head should include("text/plain")
        }
    }
  }

  test("The No folder and No Date Taken subsets narrow the results under their own titles") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips" and three triaged assets: one in no folder with no Date Taken, one
     * moved onto the root folder with a Date Taken, and one in Trips with a Date Taken. A sorted asset in Trips with a Date
     * Taken.
     *
     * Assertions:
     *
     * In Triage, ungrouped and grouped by day, `subset=noFolder` renders the assets in no folder and in the root folder under the
     * Results title of the subset's label, its icon the folder struck through, and `subset=noDateTaken` the asset with no Date
     * Taken alone under its own, its icon the calendar's cross; each title has the way back, and the replaced URL keeps the
     * subset.
     *
     * Edge cases:
     *
     * In Browse, where the sorted asset has a folder and a Date Taken, each subset finds nothing, and the empty state shows the
     * subset's icon.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val trips = testApp.service.folder.add("Trips")
        val nowhere = testContext.insertAsset(testContext.makeAsset(isTriaged = true))
        val atRoot = testContext.insertAsset(testContext.makeAsset(isTriaged = true, originalCreatedAt = TestContext.DATE_TAKEN))
        testApp.service.library.moveAssetsToFolder(Set(atRoot.persistedId), testContext.repository.rootFolderId)
        val inTrips =
          testContext.insertAsset(
            testContext.makeAsset(isTriaged = true, folder = Some(trips), originalCreatedAt = TestContext.DATE_TAKEN))
        testContext.insertAsset(testContext.makeAsset(folder = Some(trips), originalCreatedAt = TestContext.DATE_TAKEN))
        val triage = Map(Api.Field.Search.VIEW -> Const.Search.View.TRIAGE)

        val subsets = List(
          (TriageSubset.NoFolder, "fa-folder slashed", List(nowhere, atRoot), List(inTrips)),
          (TriageSubset.NoDateTaken, "fa-calendar-times", List(nowhere), List(atRoot, inTrips))
        )
        for (
          (subset, icon, found, left) <- subsets;
          shape <- List(Map.empty[String, String], Map("groupBy" -> "dateTaken"))
        ) withClue(s"$subset $shape: ") {
          val response = htmlSearch(host, repoId, triage ++ shape + (Api.Field.Search.SUBSET -> subset.apiValue))
          response.statusCode shouldBe 200
          val page = response.text()
          found.foreach(asset => page should include(cell(asset)))
          left.foreach(asset => (page should not).include(cell(asset)))
          page should include("""class="results-title"""")
          page should include(s"""<i class="fas $icon kind-icon" aria-hidden="true"></i>""")
          page should include(s"""<span class="name">${subset.label}</span>""")
          page should include("""data-app-search-person-id=""""")
          java.net.URLDecoder.decode(response.headers("hx-replace-url").head, "UTF-8") should include(
            s"subset=${subset.apiValue}")
        }

        for ((subset, icon, _, _) <- subsets) withClue(s"$subset in Browse: ") {
          val page = htmlSearch(host, repoId, Map(Api.Field.Search.SUBSET -> subset.apiValue)).text()
          page should include("""<div id="emptyResults"""")
          val emptyState = page.substring(page.indexOf("""<div id="emptyResults""""))
          emptyState should include(s"""<i class="fas $icon" aria-hidden="true"></i>""")
        }
    }
  }

  test("A search scoped to an unknown Person, folder, album or Location or one in another Library returns 404") {

    /**
     * Setup:
     *
     * A logged-in user's repository with an asset, and a second repository of theirs with the Person "Eve", the folder "Eve's
     * folder", the album "Eve's album" and the Location "Eve's place".
     *
     * Assertions:
     *
     * Through the first repository, a search scoped to any of the four, or to an unknown ID of each kind, is a plain-text 404
     * naming none of them, in the grid and the map layout.
     */
    val repo = testContext.persistRepository()
    val repoId = repo.persistedId
    login()

    withServer(App) {
      host =>
        testContext.insertAsset(testContext.makeAsset(repository = Some(repo)))
        val otherRepo = testContext.persistRepository()
        testApp.service.repository.switchContextToRepository(otherRepo)
        val scopes = List(
          Api.Field.Search.PERSON_ID -> testApp.service.person.addPerson(Person(name = Some("Eve"))).persistedId,
          Api.Field.Search.FOLDER_ID -> testApp.service.folder.add("Eve's folder").persistedId,
          Api.Field.Search.ALBUM_ID -> testApp.service.album.add("Eve's album").persistedId,
          Api.Field.Search.LOCATION_ID -> testApp.service.location.addLocation("Eve's place", 1, 2).persistedId
        )
        testApp.service.repository.switchContextToRepository(repo)

        for (
          (param, foreignId) <- scopes;
          id <- List(java.util.UUID.randomUUID.toString, foreignId);
          layout <- List(Const.Search.Layout.GRID, Const.Search.Layout.MAP)
        ) withClue(s"$param=$id $layout: ") {
          val response = htmlSearch(host, repoId, Map(param -> id, Api.Field.Search.LAYOUT -> layout))
          response.statusCode shouldBe 404
          response.headers("content-type") shouldBe Seq("text/plain")
          (response.text() should not).include("Eve")
        }
    }
  }

  test("A search in a folder, an album or a Location no longer in the Library says so and names the parameter to drop") {

    /**
     * Setup:
     *
     * A logged-in user's repository with a folder, deleted and then swept for good, and an album and a Location, both deleted,
     * and a second repository of theirs with one of each.
     *
     * Assertions:
     *
     * A search in each of the three, in either layout and as a continued page, is a plain-text 404 saying that it is no longer in
     * the Library, with the `App-Not-Found` header naming its parameter. So is one in the other repository's, and one for an
     * unknown ID.
     *
     * Edge cases:
     *
     * A search for a missing Person is a 404 without the header, which the page reports unchanged.
     */
    val repo = testContext.persistRepository()
    val repoId = repo.persistedId
    login()

    withServer(App) {
      host =>
        val (folders, albums, locations) = (testApp.service.folder, testApp.service.album, testApp.service.location)
        def scopes(): List[(String, String)] = List(
          Api.Field.Search.FOLDER_ID -> folders.add("Trips").persistedId,
          Api.Field.Search.ALBUM_ID -> albums.add("Best").persistedId,
          Api.Field.Search.LOCATION_ID -> locations.addLocation("Lisbon", 38.7, -9.1).persistedId
        )

        val deleted @ List((_, folderId), (_, albumId), (_, locationId)) = scopes(): @unchecked
        testApp.service.library.deleteFolderById(folderId)
        folders.deleteSpent() shouldBe 1
        albums.delete(albumId)
        locations.delete(locationId)
        testApp.service.repository.switchContextToRepository(testContext.persistRepository())
        val foreign = scopes()
        testApp.service.repository.switchContextToRepository(repo)

        def unknown = java.util.UUID.randomUUID.toString
        val messages = Map(
          Api.Field.Search.FOLDER_ID -> Const.Msg.Err.FOLDER_GONE,
          Api.Field.Search.ALBUM_ID -> Const.Msg.Err.ALBUM_GONE,
          Api.Field.Search.LOCATION_ID -> Const.Msg.Err.LOCATION_GONE
        )
        val shapes = List(Map.empty[String, String], mapLayout, Map(Api.Field.Search.IS_CONTINUOUS_SCROLL -> "true"))
        for ((param, id) <- deleted ++ foreign ++ messages.keys.map(_ -> unknown); shape <- shapes)
          withClue(s"$param=$id $shape: ") {
            val response = htmlSearch(host, repoId, shape + (param -> id))
            response.statusCode shouldBe 404
            response.headers("content-type") shouldBe Seq("text/plain")
            response.text() shouldBe messages(param)
            response.headers(Api.Field.NOT_FOUND_HEADER.toLowerCase) shouldBe Seq(param)
          }

        val response = htmlSearch(host, repoId, Map(Api.Field.Search.PERSON_ID -> unknown))
        response.statusCode shouldBe 404
        response.headers.contains(Api.Field.NOT_FOUND_HEADER.toLowerCase) shouldBe false
    }
  }

  /** The URL a response replaces the browser's with, decoded */
  private def replacedUrl(response: requests.Response): String =
    java.net.URLDecoder.decode(response.headers("hx-replace-url").head, "UTF-8")

  /** The grid ungrouped and grouped by day: an advanced search's filters hold in both */
  private val gridShapes = List(Map.empty[String, String], Map("groupBy" -> "dateTaken"))

  private val mapLayout = Map(Api.Field.Search.LAYOUT -> Const.Search.Layout.MAP)

  test("Multiple people filters require all people by default and any of them with peopleMatch=any") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the people Alice and Bob and four assets: one with a Face of each, one with Alice alone,
     * one with Bob alone and one with nobody.
     *
     * Assertions:
     *
     * `personId` naming both renders only the asset with both, by default as with `peopleMatch=all`, and with `peopleMatch=any`
     * the three with either, in both grid shapes; the map layout counts the same. The replaced URL keeps the people and the
     * match. A page continues by its cursor.
     *
     * Edge cases:
     *
     * An unknown ID beside Alice's is not a 404: matching all of the two finds nothing, matching any finds Alice's assets. A
     * cursor of the search matching any does not continue the one matching all.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val alice = testApp.service.person.addPerson(Person(name = Some("Alice")))
        val bob = testApp.service.person.addPerson(Person(name = Some("Bob")))
        def withFacesOf(filename: String, people: Person*): Asset = {
          val asset = persistDated("2026-09-06T10:00:00", filename)
          people.zipWithIndex.foreach(
            (person, index) => testContext.addTestFace(person, asset, TestContext.unitVector(index + 1)))
          asset
        }
        val both = withFacesOf("a.jpg", alice, bob)
        val aliceOnly = withFacesOf("b.jpg", alice)
        val bobOnly = withFacesOf("c.jpg", bob)
        val neither = withFacesOf("d.jpg")
        val people = Map(Api.Field.Search.PERSON_ID -> s"${alice.persistedId},${bob.persistedId}", "sort" -> "filename0")
        val any = people + (Api.Field.Search.PEOPLE_MATCH -> "any")

        for (shape <- gridShapes; all <- List(people, people + (Api.Field.Search.PEOPLE_MATCH -> "all")))
          withClue(s"$shape $all: ") {
            val response = htmlSearch(host, repoId, all ++ shape)
            response.statusCode shouldBe 200
            val page = response.text()
            page should include(cell(both))
            for (other <- List(aliceOnly, bobOnly, neither)) (page should not).include(cell(other))
            replacedUrl(response) should include(s"personId=${alice.persistedId},${bob.persistedId}")
          }

        for (shape <- gridShapes) withClue(s"$shape any: ") {
          val response = htmlSearch(host, repoId, any ++ shape)
          val page = response.text()
          for (matching <- List(both, aliceOnly, bobOnly)) page should include(cell(matching))
          (page should not).include(cell(neither))
          replacedUrl(response) should include("peopleMatch=any")
        }

        htmlSearch(host, repoId, people ++ mapLayout).text() should include("""data-results-total="1"""")
        htmlSearch(host, repoId, any ++ mapLayout).text() should include("""data-results-total="3"""")

        // The cursor carries the people match, so it is refused for all
        val firstPage = htmlSearch(host, repoId, any + ("rpp" -> "2")).text()
        firstPage should include(cell(both))
        firstPage should include(cell(aliceOnly))
        (firstPage should not).include(cell(bobOnly))
        val continuation = Map("after" -> cursorOf(firstPage).head, "isContinuousScroll" -> "true", "rpp" -> "2")
        htmlSearch(host, repoId, any ++ continuation).text() should include(cell(bobOnly))
        htmlSearch(host, repoId, people ++ continuation).statusCode shouldBe 400

        val withNobody = Map(Api.Field.Search.PERSON_ID -> s"${alice.persistedId},${java.util.UUID.randomUUID}")
        val allOfThem = htmlSearch(host, repoId, withNobody)
        allOfThem.statusCode shouldBe 200
        allOfThem.text() should include("""data-results-total="0"""")
        val anyOfThem = htmlSearch(host, repoId, withNobody + (Api.Field.Search.PEOPLE_MATCH -> "any")).text()
        anyOfThem should include(cell(both))
        anyOfThem should include(cell(aliceOnly))
        (anyOfThem should not).include(cell(bobOnly))
    }
  }

  test("Only the first page of a filtered search shows the filter title") {

    /**
     * Setup:
     *
     * A logged-in user's repository with Alice on three assets captured in June 2026, searched by Alice within that month, two
     * assets a page.
     *
     * Assertions:
     *
     * The first page, which renders the results title, reads the names behind the search's IDs once; its continuation, cells
     * alone, reads none and still renders the third asset.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val alice = testApp.service.person.addPerson(Person(name = Some("Alice")))
        val assets = List("a.jpg", "b.jpg", "c.jpg").map {
          filename =>
            val asset = persistDated("2026-06-06T10:00:00", filename)
            testContext.addTestFace(alice, asset, TestContext.unitVector(1))
            asset
        }
        val filtered = Map(
          Api.Field.Search.PERSON_ID -> alice.persistedId,
          Api.Field.Search.TAKEN_FROM -> "2026-06-01",
          Api.Field.Search.TAKEN_TO -> "2026-06-30",
          "sort" -> "filename0",
          "rpp" -> "2"
        )

        var firstPage = ""
        filterNamesReadDuring { firstPage = htmlSearch(host, repoId, filtered).text() } shouldBe 1
        firstPage should include(editFilters)

        var continued = ""
        filterNamesReadDuring {
          continued =
            htmlSearch(host, repoId, filtered ++ Map("after" -> cursorOf(firstPage).head, "isContinuousScroll" -> "true")).text()
        } shouldBe 0
        continued should include(cell(assets.last))
    }
  }

  /** How many times the names behind a search's IDs are read while the block runs, by `SearchService.filterNames`' DEBUG line */
  private def filterNamesReadDuring(block: => Unit): Int =
    debugLinesDuring(classOf[SearchService], "Search filters named")(block)

  test("Several Locations match the assets in any of them") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the Locations Lisbon, Sintra and Porto, an asset in each, and an asset in none.
     *
     * Assertions:
     *
     * `locationId` naming Lisbon and Sintra renders the assets of the two in both grid shapes, the map layout counts them, and
     * the replaced URL keeps the Locations.
     *
     * Edge cases:
     *
     * An unknown ID beside Lisbon's is not a 404 and adds nothing to Lisbon's assets.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        def located(name: String, filename: String) = {
          val location = testApp.service.location.addLocation(name, 1, 2)
          val asset = persistDated("2026-09-06T10:00:00", filename)
          testApp.service.location.setLocation(location.persistedId, Set(asset.persistedId))
          (location, asset)
        }
        val (lisbon, inLisbon) = located("Lisbon", "a.jpg")
        val (sintra, inSintra) = located("Sintra", "b.jpg")
        val (_, inPorto) = located("Porto", "c.jpg")
        val unlocated = persistDated("2026-09-06T10:00:00", "d.jpg")
        val locations = Map(Api.Field.Search.LOCATION_ID -> s"${lisbon.persistedId},${sintra.persistedId}")

        for (shape <- gridShapes) withClue(s"$shape: ") {
          val response = htmlSearch(host, repoId, locations ++ shape)
          response.statusCode shouldBe 200
          val page = response.text()
          page should include(cell(inLisbon))
          page should include(cell(inSintra))
          for (other <- List(inPorto, unlocated)) (page should not).include(cell(other))
          replacedUrl(response) should include(s"locationId=${lisbon.persistedId},${sintra.persistedId}")
        }
        htmlSearch(host, repoId, locations ++ mapLayout).text() should include("""data-results-total="2"""")

        val withNowhere =
          htmlSearch(host, repoId, Map(Api.Field.Search.LOCATION_ID -> s"${lisbon.persistedId},${java.util.UUID.randomUUID}"))
        withNowhere.statusCode shouldBe 200
        withNowhere.text() should include(cell(inLisbon))
        withNowhere.text() should include("""data-results-total="1"""")
    }
  }

  test("A Date Taken range and a Date Imported range narrow the results to whole days, both ends included") {

    /**
     * Setup:
     *
     * A logged-in user's repository with assets taken at the first moment of June 1, on June 15, in the last second of June 30
     * and at the first moment of July 1, 2024, imported on four consecutive days at noon UTC; an asset with no capture time
     * imported on the fifth; and a triaged asset taken on June 15.
     *
     * Assertions:
     *
     * A Date Taken range of June renders the three June assets in both grid shapes, and the map layout counts them; a range with
     * one open end runs from, or up to, the other. A Date Imported range renders the assets imported on its days, in the server's
     * time zone. Both ranges together render the assets in both. The replaced URL keeps the four dates.
     *
     * Edge cases:
     *
     * The asset with no capture time is in no Date Taken range, not even an open one. The triaged asset joins the range's results
     * only with `triaged=true`.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        def imported(day: Int) = OffsetDateTime.of(2026, 9, day, 12, 0, 0, 0, ZoneOffset.UTC)
        // The day of the server's time zone an import of noon UTC falls on
        def importDay(day: Int): String = imported(day).atZoneSameInstant(java.time.ZoneId.systemDefault).toLocalDate.toString
        def dated(taken: String, filename: String, importedOn: Int): Asset = {
          val asset = persistDated(taken, filename)
          testContext.setAssetDates(asset.persistedId, Some(LocalDateTime.parse(taken)), imported(importedOn))
          asset
        }
        val juneFirst = dated("2024-06-01T00:00:00", "a.jpg", 1)
        val juneMid = dated("2024-06-15T12:00:00", "b.jpg", 2)
        val juneLast = dated("2024-06-30T23:59:59", "c.jpg", 3)
        val julyFirst = dated("2024-07-01T00:00:00", "d.jpg", 4)
        val undated = persistUndated("e.jpg")
        testContext.setAssetDates(undated.persistedId, None, imported(5))
        val triaged = persistFrame("2024-06-15T13:00:00", "f.jpg")
        val everyone = List(juneFirst, juneMid, juneLast, julyFirst, undated, triaged)

        def shows(page: String, expected: Asset*): Unit = {
          for (asset <- expected) page should include(cell(asset))
          for (asset <- everyone.diff(expected)) (page should not).include(cell(asset))
        }

        val june = Map(Api.Field.Search.TAKEN_FROM -> "2024-06-01", Api.Field.Search.TAKEN_TO -> "2024-06-30")
        for (shape <- gridShapes) withClue(s"$shape: ") {
          val response = htmlSearch(host, repoId, june ++ shape)
          response.statusCode shouldBe 200
          shows(response.text(), juneFirst, juneMid, juneLast)
          replacedUrl(response) should include("takenFrom=2024-06-01")
          replacedUrl(response) should include("takenTo=2024-06-30")
        }
        htmlSearch(host, repoId, june ++ mapLayout).text() should include("""data-results-total="3"""")

        shows(htmlSearch(host, repoId, Map(Api.Field.Search.TAKEN_FROM -> "2024-06-30")).text(), juneLast, julyFirst)
        shows(htmlSearch(host, repoId, Map(Api.Field.Search.TAKEN_TO -> "2024-06-01")).text(), juneFirst)
        shows(htmlSearch(host, repoId, june + (Api.Field.Search.TRIAGED -> "true")).text(), juneFirst, juneMid, juneLast, triaged)

        val importedRange =
          Map(Api.Field.Search.IMPORTED_FROM -> importDay(2), Api.Field.Search.IMPORTED_TO -> importDay(4))
        for (shape <- gridShapes) withClue(s"$shape imported: ") {
          val response = htmlSearch(host, repoId, importedRange ++ shape)
          shows(response.text(), juneMid, juneLast, julyFirst)
          replacedUrl(response) should include(s"importedFrom=${importDay(2)}")
          replacedUrl(response) should include(s"importedTo=${importDay(4)}")
        }
        shows(htmlSearch(host, repoId, Map(Api.Field.Search.IMPORTED_FROM -> importDay(5))).text(), undated)

        shows(htmlSearch(host, repoId, june ++ importedRange).text(), juneMid, juneLast)
    }
  }

  test("Text, a folder, people, Locations and date ranges narrow one search together") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder Trips, the people Alice and Bob, and the Locations Lisbon and Sintra. One
     * asset, beach.jpg in Trips, taken on June 15, 2024, has a Face of each and is in Lisbon; five more each differ from it in
     * one way: named forest.jpg, in the folder Elsewhere, without Bob, in Porto, and taken on July 15.
     *
     * Assertions:
     *
     * A search combining all those filters, with the import day, renders the one asset that passes every filter in both grid
     * shapes, and the map layout counts it.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val trips = testApp.service.folder.add("Trips")
        val elsewhere = testApp.service.folder.add("Elsewhere")
        val alice = testApp.service.person.addPerson(Person(name = Some("Alice")))
        val bob = testApp.service.person.addPerson(Person(name = Some("Bob")))
        val lisbon = testApp.service.location.addLocation("Lisbon", 1, 2)
        val sintra = testApp.service.location.addLocation("Sintra", 1, 2)
        val porto = testApp.service.location.addLocation("Porto", 1, 2)
        val importedAt = OffsetDateTime.of(2026, 9, 6, 12, 0, 0, 0, ZoneOffset.UTC)
        val importDay = importedAt.atZoneSameInstant(java.time.ZoneId.systemDefault).toLocalDate.toString

        def asset(
            filename: String = "beach.jpg",
            folderId: String = trips.persistedId,
            people: List[Person] = List(alice, bob),
            locationId: String = lisbon.persistedId,
            taken: String = "2024-06-15T10:00:00"): Asset = {
          val asset = testContext.persistAsset()
          testApp.service.asset.rename(asset.persistedId, filename)
          testApp.service.library.moveAssetsToFolder(Set(asset.persistedId), folderId)
          people.zipWithIndex.foreach(
            (person, index) => testContext.addTestFace(person, asset, TestContext.unitVector(index + 1)))
          testApp.service.location.setLocation(locationId, Set(asset.persistedId))
          testContext.setAssetDates(asset.persistedId, Some(LocalDateTime.parse(taken)), importedAt)
          asset
        }
        val matching = asset()
        val others = List(
          asset(filename = "forest.jpg"),
          asset(folderId = elsewhere.persistedId),
          asset(people = List(alice)),
          asset(locationId = porto.persistedId),
          asset(taken = "2024-07-15T10:00:00")
        )

        val filters = Map(
          Api.Field.Search.QUERY_TEXT -> "beach",
          Api.Field.Search.FOLDER_ID -> trips.persistedId,
          Api.Field.Search.PERSON_ID -> s"${alice.persistedId},${bob.persistedId}",
          Api.Field.Search.LOCATION_ID -> s"${lisbon.persistedId},${sintra.persistedId}",
          Api.Field.Search.TAKEN_FROM -> "2024-06-01",
          Api.Field.Search.TAKEN_TO -> "2024-06-30",
          Api.Field.Search.IMPORTED_FROM -> importDay,
          Api.Field.Search.IMPORTED_TO -> importDay
        )

        for (shape <- gridShapes) withClue(s"$shape: ") {
          val response = htmlSearch(host, repoId, filters ++ shape)
          response.statusCode shouldBe 200
          response.text() should include(cell(matching))
          for (other <- others) (response.text() should not).include(cell(other))
        }
        htmlSearch(host, repoId, filters ++ mapLayout).text() should include("""data-results-total="1"""")
    }
  }

  test("The grid and Detail panel show Date Imported in the server time zone, matching the day used in search") {

    /**
     * Setup:
     *
     * A logged-in user's repository with one asset imported at 03:30 UTC on 2 November 2026, served with the JVM's zone set to
     * America/New_York, where that is 22:30 on 1 November.
     *
     * Assertions:
     *
     * A Date Imported search of 1 November renders it, and its grid cell's and its Detail panel's Date Imported both read 1
     * November, 10:30PM; a search of 2 November renders nothing.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    val asset = testContext.persistAsset()
    testContext.setAssetDates(asset.persistedId, None, OffsetDateTime.of(2026, 11, 2, 3, 30, 0, 0, ZoneOffset.UTC))

    withJvmTimeZone("America/New_York") {
      withServer(App) {
        host =>
          def onDay(day: String) =
            htmlSearch(host, repoId, Map(Api.Field.Search.IMPORTED_FROM -> day, Api.Field.Search.IMPORTED_TO -> day)).text()

          val found = onDay("2026-11-01")
          found should include(cell(asset))
          found should include("""<div class="importedAt" title="Nov 1 2026, 10:30PM">""")
          (onDay("2026-11-02") should not).include(cell(asset))

          val panel = requests.get(s"$host/htmx/asset/r/$repoId/detail-panel/${asset.persistedId}", cookies = testContext.cookies)
          panel.text() should include("Nov 1 2026, 10:30PM")
      }
    }
  }

  test("The grid and Detail panel show a date-only Date Taken with no time, and a timed one at midnight with its time") {

    /**
     * Setup:
     *
     * A logged-in user's repository with four assets dated midnight on 4 July 2024: by an XMP date alone, by a manual date alone,
     * by a manual date and time, and by the camera.
     *
     * Assertions:
     *
     * The grid cell and the Details show the calendar date alone for the first two, and the date with 12:00AM for the others. The
     * Details credit the source.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    val dateOnly = "Jul 4 2024"
    val atMidnight = "Jul 4 2024, 12:00AM"
    val shownBySource = List(
      CaptureDateSource.XmpDateOnly -> dateOnly,
      CaptureDateSource.ManualDateOnly -> dateOnly,
      CaptureDateSource.Manual -> atMidnight,
      CaptureDateSource.ExifOriginal -> atMidnight
    ).map {
      (source, shown) =>
        val asset = testContext.insertAsset(
          testContext.makeAsset(
            originalCreatedAt = Some(LocalDateTime.parse("2024-07-04T00:00:00")),
            originalCreatedAtSource = Some(source)))
        (asset, source, shown)
    }

    withServer(App) {
      host =>
        val grid = htmlSearch(host, repoId, Map.empty).text()
        for ((asset, source, shown) <- shownBySource) withClue(s"$source: ") {
          divIn(grid, s"<div ${cell(asset)}") should include(s"""<div class="originalCreatedAt" title="$shown">""")

          val panel =
            requests.get(s"$host/htmx/asset/r/$repoId/detail-panel/${asset.persistedId}", cookies = testContext.cookies).text()
          panel should include(s"""$shown <button type="button" class="add-more" aria-label="Change date taken"""")
          panel should include(s"""<span class="under">from ${source.label}</span>""")
        }
    }
  }

  test("Malformed Advanced search parameters and filters used in Trash return plain-text 400") {

    /**
     * Setup:
     *
     * An empty repository, searched ungrouped, grouped by day and in map layout.
     *
     * Assertions:
     *
     * A date that is not an ISO day (a five-digit year included), a reversed range, an unknown `peopleMatch`, eleven people or
     * Locations, and an album or a Triage subset beside a date range or two people are each a plain-text 400. So is a date range,
     * two people or two Locations in the trash, naming the trash.
     *
     * Edge cases:
     *
     * Ten people in one parameter, and ten followed by a comma, which does not count as an eleventh, are served.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        def ids(count: Int): String = List.fill(count)(java.util.UUID.randomUUID.toString).mkString(",")
        val trash = Api.Field.Search.VIEW -> Const.Search.View.TRASHBIN
        val shapes = gridShapes :+ mapLayout

        val malformed = List(
          Map(Api.Field.Search.TAKEN_FROM -> "june"),
          Map(Api.Field.Search.IMPORTED_TO -> "2024-02-30"),
          Map(Api.Field.Search.TAKEN_FROM -> "2024-06-02", Api.Field.Search.TAKEN_TO -> "2024-06-01"),
          Map(Api.Field.Search.IMPORTED_FROM -> "2024-06-02", Api.Field.Search.IMPORTED_TO -> "2024-06-01"),
          Map(Api.Field.Search.PEOPLE_MATCH -> "some"),
          Map(Api.Field.Search.PERSON_ID -> ids(11)),
          Map(Api.Field.Search.LOCATION_ID -> ids(11)),
          Map(Api.Field.Search.TAKEN_TO -> "+10000-01-01"),
          Map(Api.Field.Search.TAKEN_FROM -> "2024-06-01", Api.Field.Search.ALBUM_ID -> ids(1)),
          Map(Api.Field.Search.PERSON_ID -> ids(2), Api.Field.Search.SUBSET -> TriageSubset.NoLocation.apiValue)
        )
        for (params <- malformed; shape <- shapes) withClue(s"$params $shape: ") {
          val response = htmlSearch(host, repoId, params ++ shape)
          response.statusCode shouldBe 400
          response.headers("content-type").head should include("text/plain")
        }

        val inTrash = List(
          Map(Api.Field.Search.TAKEN_FROM -> "2024-06-01"),
          Map(Api.Field.Search.IMPORTED_TO -> "2024-06-01"),
          Map(Api.Field.Search.PERSON_ID -> ids(2)),
          Map(Api.Field.Search.LOCATION_ID -> ids(2))
        )
        for (params <- inTrash; shape <- shapes) withClue(s"trash $params $shape: ") {
          val response = htmlSearch(host, repoId, params ++ shape + trash)
          response.statusCode shouldBe 400
          response.headers("content-type").head should include("text/plain")
          response.text() should include("trash")
        }

        htmlSearch(host, repoId, Map(Api.Field.Search.PERSON_ID -> ids(10))).statusCode shouldBe 200
        htmlSearch(host, repoId, Map(Api.Field.Search.PERSON_ID -> s"${ids(10)},")).statusCode shouldBe 200
    }
  }

  /**
   * A chip of a filtered search's title: the parameters its × removes, with the values it carries (`data-app-filter-<param>`,
   * kebab case), and its text
   */
  private case class FilterChip(filter: Map[String, String], text: String)

  /** The chips of the results title, in document order */
  private def filterChipsIn(html: String): List[FilterChip] =
    """(?s)<li\b[^>]*\bdata-app-filter=.*?</li>""".r.findAllIn(html).toList.map {
      element =>
        FilterChip(
          filter = """\bdata-app-filter-([a-z-]+)="([^"]*)"""".r.findAllMatchIn(element).map(m => m.group(1) -> m.group(2)).toMap,
          text = element.replaceAll("<[^>]*>", " ").replaceAll("\\s+", " ").trim
        )
    }

  /** The chip of a description, which comes first among a filtered search's */
  private def describeChip(description: String): FilterChip =
    FilterChip(Map("describe" -> description), s"Describe: “$description”")

  /** The opening tag of a choice menu's host, which says whether the menu is disabled */
  private def menuHost(html: String, id: String): String = s"""<div id="$id"[^>]*>""".r.findFirstIn(html).get

  private val menuDisabled = "data-choice-menu-disabled"

  private val mapSegment = s"""data-app-search-layout="${Const.Search.Layout.MAP}""""

  /** The one option of a described search's Sort menu, which is not a search trigger */
  private val similarityOption =
    s"""<button type="button" data-app-search="click" data-app-search-sort="${Const.Search.SORT_SIMILARITY}" aria-checked="true">"""

  /** What an empty described search says beside Edit, alone in the Library */
  private val nothingInLibrary = "Nothing in this Library looks like that."

  /** The notice of an empty described search beside Edit, whose words differ within other filters, in Triage and alone */
  private val emptyNotice = """<span class="empty">"""

  private def emptyNoticeOf(html: String): String = """<span class="empty">([^<]*)</span>""".r.findFirstMatchIn(html).get.group(1)

  /** The control of a filtered search's title that opens the advanced search panel */
  private val editFilters = "data-app-edit-filters"

  test("A filtered search shows the Search results title and one chip per filter in form order") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder Trips › 2024 › Lisbon, Alice with a Face and so a cover, Bob with none, the
     * Location Lisbon in the Category Portugal and the Location Sintra.
     *
     * Assertions:
     *
     * A search by text, the folder, Bob and Alice matching any, Sintra and Lisbon, and both date ranges has the filtered title
     * with Edit over one chip per filter in the order of the panel's fields: the folder by its path, the people and Locations in
     * the order given, a Location with its Category, the ranges as days. Each chip carries the parameters its × removes. The text
     * chip's remove control is labelled as the panel labels the field. Alice's chip leads with her cover Face, and the people
     * follow the people match, which is worded differently without `peopleMatch`.
     *
     * Edge cases:
     *
     * No single scope's title is rendered. With no description, the title says nothing of the empty result; and over results that
     * find Alice's asset, the Sort and Group menus are enabled with no Similarity option, and the layout toggle offers the map.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val trips = testApp.service.folder.add("Trips")
        val year = testApp.service.folder.add("2024", parentId = trips.id)
        val folder = testApp.service.folder.add("Lisbon", parentId = year.id)
        val alice = testApp.service.person.addPerson(Person(name = Some("Alice")))
        testContext.addTestFace(alice, testContext.persistAsset(), TestContext.unitVector(1))
        val bob = testApp.service.person.addPerson(Person(name = Some("Bob")))
        val portugal = testApp.service.location.addCategory("Portugal")
        val lisbon = testApp.service.location.addLocation("Lisbon", 38.72, -9.14, Some(portugal.persistedId))
        val sintra = testApp.service.location.addLocation("Sintra", 38.8, -9.39)
        val filters = Map(
          Api.Field.Search.QUERY_TEXT -> "beach",
          Api.Field.Search.FOLDER_ID -> folder.persistedId,
          Api.Field.Search.PERSON_ID -> s"${bob.persistedId},${alice.persistedId}",
          Api.Field.Search.PEOPLE_MATCH -> "any",
          Api.Field.Search.LOCATION_ID -> s"${sintra.persistedId},${lisbon.persistedId}",
          Api.Field.Search.TAKEN_FROM -> "2024-06-01",
          Api.Field.Search.TAKEN_TO -> "2024-06-30",
          Api.Field.Search.IMPORTED_FROM -> "2025-01-08",
          Api.Field.Search.IMPORTED_TO -> "2025-01-08"
        )

        val response = htmlSearch(host, repoId, filters)
        response.statusCode shouldBe 200
        val page = response.text()
        page should include(editFilters)
        (page should not).include("""id="person"""")
        (page should not).include("""class="crumbs"""")
        (page should not).include("""class="query"""")

        filterChipsIn(page) shouldBe List(
          FilterChip(Map("q" -> "beach"), "beach"),
          FilterChip(Map("folder-id" -> folder.persistedId), "Trips › 2024 › Lisbon"),
          FilterChip(Map("person-id" -> bob.persistedId), "Bob"),
          FilterChip(Map("person-id" -> alice.persistedId), "Alice"),
          FilterChip(Map("location-id" -> sintra.persistedId), "Sintra"),
          FilterChip(Map("location-id" -> lisbon.persistedId), "Portugal › Lisbon"),
          FilterChip(Map("taken-from" -> "2024-06-01", "taken-to" -> "2024-06-30"), "Taken 1 Jun – 30 Jun 2024"),
          FilterChip(Map("imported-from" -> "2025-01-08", "imported-to" -> "2025-01-08"), "Imported 8 Jan 2025")
        )
        page should include("""aria-label="Remove Keywords beach"""")
        val cover = testApp.service.person.getById(alice.persistedId).coverFaceId.get
        page should include(Urls.Content.item(Const.DataStore.FACE, cover))
        val peopleMatch = """<li class="match">"""
        def peopleMatchOf(html: String) = s"""$peopleMatch([^<]*)</li>""".r.findFirstMatchIn(html).get.group(1)
        ordered(page, peopleMatch, "Bob")

        page should include("""data-results-total="0"""")
        (page should not).include(emptyNotice)

        val people = List(Api.Field.Search.PERSON_ID, Api.Field.Search.PEOPLE_MATCH)
        val found = htmlSearch(host, repoId, filters.view.filterKeys(people.contains).toMap).text()
        found should include(editFilters)
        (menuHost(found, "sortMenuHost") should not).include(menuDisabled)
        (menuHost(found, "groupMenuHost") should not).include(menuDisabled)
        (found should not).include(s"""data-app-search-sort="${Const.Search.SORT_SIMILARITY}"""")
        found should include(mapSegment)

        val allOf = htmlSearch(host, repoId, filters - Api.Field.Search.PEOPLE_MATCH).text()
        ordered(allOf, peopleMatch, "Bob")
        (peopleMatchOf(allOf) == peopleMatchOf(page)) shouldBe false
    }
  }

  test("Date range chips show both dates and use from or until for an open end") {

    /**
     * Setup:
     *
     * An empty repository.
     *
     * Assertions:
     *
     * A date range alone is a filtered search with one chip. It names the year once within a year and both across two, a single
     * day once, an open end as "from" or "until", and carries the days the request gave.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val ranges = List(
          Map("takenFrom" -> "2024-06-01", "takenTo" -> "2024-06-30") -> "Taken 1 Jun – 30 Jun 2024",
          Map("importedFrom" -> "2023-12-28", "importedTo" -> "2024-01-03") -> "Imported 28 Dec 2023 – 3 Jan 2024",
          Map("takenFrom" -> "2024-06-08", "takenTo" -> "2024-06-08") -> "Taken 8 Jun 2024",
          Map("takenFrom" -> "2024-06-08") -> "Taken from 8 Jun 2024",
          Map("importedTo" -> "2024-06-21") -> "Imported until 21 Jun 2024"
        )
        def kebab(param: String): String = param.replaceAll("([A-Z])", "-$1").toLowerCase

        for ((range, label) <- ranges) withClue(s"$range: ") {
          val page = htmlSearch(host, repoId, range).text()
          page should include(editFilters)
          filterChipsIn(page) shouldBe List(FilterChip(range.map((param, day) => kebab(param) -> day), label))
        }
    }
  }

  test("Filtered searches show a filter-based title, and other results use their scope's title") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder Trips, the people Alice and Bob, Alice with Faces on two assets, and the
     * Locations Lisbon and Sintra.
     *
     * Assertions:
     *
     * Two people, two Locations, or any two of text, folder, person and Location make a filtered search, under the filtered title
     * over their chips. One person alone keeps the person's block with its Hide button, one folder its crumbs, one Location its
     * name and the text its quoted text, none with a chip or Edit.
     *
     * Edge cases:
     *
     * The root folder is not a filter: the text in the root folder keeps the text's title.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val trips = testApp.service.folder.add("Trips")
        val alice = testApp.service.person.addPerson(Person(name = Some("Alice")))
        testContext.addTestFace(alice, testContext.persistAsset(), TestContext.unitVector(1))
        testContext.addTestFace(alice, testContext.persistAsset(), TestContext.unitVector(2))
        val bob = testApp.service.person.addPerson(Person(name = Some("Bob")))
        val lisbon = testApp.service.location.addLocation("Lisbon", 38.72, -9.14)
        val sintra = testApp.service.location.addLocation("Sintra", 38.8, -9.39)
        val fields = Api.Field.Search
        val text = fields.QUERY_TEXT -> "beach"
        val folder = fields.FOLDER_ID -> trips.persistedId
        val person = fields.PERSON_ID -> alice.persistedId
        val location = fields.LOCATION_ID -> lisbon.persistedId

        val filtered = List(
          Map(fields.PERSON_ID -> s"${alice.persistedId},${bob.persistedId}"),
          Map(fields.LOCATION_ID -> s"${lisbon.persistedId},${sintra.persistedId}"),
          Map(text, folder),
          Map(text, person),
          Map(folder, location),
          Map(person, location)
        )
        for (params <- filtered) withClue(s"$params: ") {
          val response = htmlSearch(host, repoId, params)
          response.statusCode shouldBe 200
          val page = response.text()
          page should include(editFilters)
          filterChipsIn(page).size shouldBe params.values.map(_.split(",").length).sum
        }

        def unfiltered(params: Map[String, String]): String = {
          val page = htmlSearch(host, repoId, params).text()
          (page should not).include(editFilters)
          filterChipsIn(page) shouldBe empty
          page
        }
        val personPage = unfiltered(Map(person))
        personPage should include(s"""id="person" class="results-title dropzone" x-data data-person-id="${alice.persistedId}"""")
        personPage should include(s"""hx-put="/htmx/people/r/$repoId/p/${alice.persistedId}/hide"""")
        unfiltered(Map(folder)) should include("""<span class="leaf" title="Trips">Trips</span>""")
        unfiltered(Map(location)) should include("""<span class="name" title="Lisbon">Lisbon</span>""")
        unfiltered(Map(text)) should include("""<span class="query" title="beach">beach</span>""")
        unfiltered(Map(text, fields.FOLDER_ID -> testContext.repository.rootFolderId)) should include(
          """<span class="query" title="beach">beach</span>""")
    }
  }

  test("An unknown ID in a filtered search matches no assets and has no filter chip") {

    /**
     * Setup:
     *
     * A logged-in user's repository with Alice, who has a Face on an asset taken on June 15, 2024, and a second repository of
     * theirs with the person Eve, the folder "Eve's folder" and the Location "Eve's place".
     *
     * Assertions:
     *
     * A search of June 2024 scoped to the other repository's person, folder or Location, or an unknown one, answers 200 with no
     * result and the range's chip alone, naming nothing of the other repository, in the grid and the map layouts. Beside Alice,
     * an unknown person has no chip while Alice keeps hers, and matching all of the two finds nothing.
     *
     * Edge cases:
     *
     * June 2024 alone finds the asset.
     */
    val repo = testContext.persistRepository()
    val repoId = repo.persistedId
    login()

    withServer(App) {
      host =>
        val alice = testApp.service.person.addPerson(Person(name = Some("Alice")))
        val asset = persistDated("2024-06-15T10:00:00", "beach.jpg")
        testContext.addTestFace(alice, asset, TestContext.unitVector(1))
        val otherRepo = testContext.persistRepository()
        testApp.service.repository.switchContextToRepository(otherRepo)
        val scopes = List(
          Api.Field.Search.PERSON_ID -> testApp.service.person.addPerson(Person(name = Some("Eve"))).persistedId,
          Api.Field.Search.FOLDER_ID -> testApp.service.folder.add("Eve's folder").persistedId,
          Api.Field.Search.LOCATION_ID -> testApp.service.location.addLocation("Eve's place", 1, 2).persistedId
        )
        testApp.service.repository.switchContextToRepository(repo)
        val june = Map(Api.Field.Search.TAKEN_FROM -> "2024-06-01", Api.Field.Search.TAKEN_TO -> "2024-06-30")
        val juneChip = FilterChip(Map("taken-from" -> "2024-06-01", "taken-to" -> "2024-06-30"), "Taken 1 Jun – 30 Jun 2024")

        htmlSearch(host, repoId, june).text() should include(cell(asset))

        for (
          (param, foreignId) <- scopes;
          id <- List(java.util.UUID.randomUUID.toString, foreignId);
          layout <- List(Const.Search.Layout.GRID, Const.Search.Layout.MAP)
        ) withClue(s"$param=$id $layout: ") {
          val response = htmlSearch(host, repoId, june + (param -> id) + (Api.Field.Search.LAYOUT -> layout))
          response.statusCode shouldBe 200
          val page = response.text()
          page should include("""data-results-total="0"""")
          filterChipsIn(page) shouldBe List(juneChip)
          (page should not).include("Eve")
        }

        val withNobody = Map(Api.Field.Search.PERSON_ID -> s"${alice.persistedId},${java.util.UUID.randomUUID}")
        val response = htmlSearch(host, repoId, withNobody)
        response.statusCode shouldBe 200
        response.text() should include("""data-results-total="0"""")
        filterChipsIn(response.text()) shouldBe List(FilterChip(Map("person-id" -> alice.persistedId), "Alice"))
    }
  }

  test("A search by Field values has a chip for each value, and one for the album or Triage subset it is in") {

    /**
     * Setup:
     *
     * A logged-in user's repository with an asset that has no value, the album Best, the boolean field Printed and, added after
     * it, the keyword field Colour with the Presets "red" and "Black & <b>white</b>". The deleted field Mood had the Preset
     * "calm". A second repository of theirs has a field with the Preset "secret".
     *
     * Assertions:
     *
     * A search by values alone, in the album or in a Triage subset has the filtered title. Its chips name the album or the
     * subset, then each value with its field. The fields are in order of name and the values in order of their Presets,
     * regardless of their order in the request. Each chip carries the parameters its × removes. A Guest sees the same chips.
     *
     * Edge cases:
     *
     * Markup in a value is escaped. A value or a field that does not exist, or belongs to another repository, has no chip, while
     * the other filters keep theirs. The same goes for a deleted album. A search by such values alone finds nothing and keeps the
     * filtered title, with no chip. Without values the album and the subset keep their own titles, with no chip.
     */
    val repo = testContext.persistRepository()
    val repoId = repo.persistedId
    login()

    withServer(App) {
      host =>
        testContext.persistAsset()
        val (albums, fields) = (testApp.service.album, testApp.service.customField)
        val best = albums.add("Best").persistedId
        val gone = albums.add("Gone").persistedId
        albums.delete(gone)
        val printed = fields.add("Printed", CustomFieldType.Boolean).persistedId
        def fieldWith(name: String, presets: String*): (String, List[String]) = {
          val id = testContext.addFieldWithPresets(name, CustomFieldType.Keyword, isMultiple = true, presets*)
          id -> testContext.getPresets(id).map(preset => s"$id:${preset.persistedId}")
        }
        val (colour, List(red, blackAndWhite)) = fieldWith("Colour", "red", "Black & <b>white</b>"): @unchecked
        val (mood, List(calm)) = fieldWith("Mood", "calm"): @unchecked
        fields.delete(mood, confirmed = 0)
        testApp.service.repository.switchContextToRepository(testContext.persistRepository())
        val (_, List(secret)) = fieldWith("Theirs", "secret"): @unchecked
        testApp.service.repository.switchContextToRepository(repo)

        def picking(picks: String*): (String, String) = Api.Field.Search.FIELD_VALUES -> picks.mkString(",")
        val inBest = Api.Field.Search.ALBUM_ID -> best
        val noFolder = Api.Field.Search.SUBSET -> TriageSubset.NoFolder.apiValue
        def chipOf(pick: String, text: String) = FilterChip(Map("field-values" -> pick), text)
        val valueChips = List(
          chipOf(blackAndWhite, "Colour: Black &amp; &lt;b&gt;white&lt;/b&gt;"),
          chipOf(s"$printed:true", "Printed: Yes"),
          chipOf(s"$printed:false", "Printed: No")
        )
        val redChip = chipOf(red, "Colour: red")
        val bestChip = FilterChip(Map("album-id" -> best), "Best")
        val subsetChip = FilterChip(Map("subset" -> TriageSubset.NoFolder.apiValue), TriageSubset.NoFolder.label)
        val picks = picking(s"$printed:false", blackAndWhite, s"$printed:true", red)
        val unknown = java.util.UUID.randomUUID.toString
        val vanished = List(s"$colour:$unknown", s"$unknown:$unknown", s"$colour:true", s"$printed:$unknown", calm, secret)

        val guest = sessionOf(host, repo, AccountType.Guest, Permissions.none)
        val allChips = redChip :: valueChips
        for (
          (params, chips) <- List(
            Map(picks) -> allChips,
            Map(picks, inBest) -> (bestChip :: allChips),
            Map(picks, noFolder) -> (subsetChip :: allChips),
            Map(picks, Api.Field.Search.ALBUM_ID -> gone) -> allChips,
            Map(picking(red :: vanished*), inBest) -> List(bestChip, redChip),
            Map(picking(vanished*)) -> Nil
          );
          (who, cookies) <- List("member" -> testContext.cookies, "Guest" -> guest)
        ) withClue(s"$who $params: ") {
          val response =
            requests.get(s"$host/htmx/search/r/$repoId", params = params, cookies = cookies, check = false)
          response.statusCode shouldBe 200
          val page = response.text()
          page should include(editFilters)
          page should include("""data-results-total="0"""")
          filterChipsIn(page) shouldBe chips
        }

        val titles = List(
          inBest -> """<span class="name" title="Best">Best</span>""",
          noFolder -> s"""<span class="name">${TriageSubset.NoFolder.label}</span>""")
        for ((scope, title) <- titles)
          withClue(s"$scope: ") {
            val page = htmlSearch(host, repoId, Map(scope)).text()
            page should include(title)
            (page should not).include(editFilters)
            filterChipsIn(page) shouldBe Nil
          }
    }
  }

  test("The first page of a Describe search ranks still images by similarity and shows their total") {

    /**
     * Setup:
     *
     * A logged-in user's repository with five sorted assets whose Scene embeddings are at cosines of 0.9, 0.5, 0.3, 0.2 and 0.1
     * to the embedding of "a cactus"; a sixth at 0.01, under the default Describe match threshold; one in triage at 0.8; one at
     * 0.95 that is recycled; and one with no embedding. The description is searched two to a page with spaces around it, then on
     * one page, then with the triaged assets.
     *
     * Assertions:
     *
     * The first page holds the two nearest in order and the total of 5, not capped. It names no Search text and has the filtered
     * title with Edit over the description's chip, the one place the fragment holds the description, trimmed. Its last cell
     * carries the cursor, and the replaced URL carries the description and the similarity sort. The Sort menu offers Similarity
     * first, checked, and no Relevance; the Group menu is enabled; the layout toggle has no Map. On one page the five are in
     * cosine order with no cursor. With the triaged assets the total is 6, the triaged one second, and the URL keeps the flag.
     *
     * Edge cases:
     *
     * The asset under the threshold, the recycled one and the one with no embedding are in no page. A search that found something
     * says nothing of an empty result.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val description = "a cactus"
        val nearest = List(0.9, 0.5, 0.3, 0.2, 0.1).zipWithIndex.map((cosine, seed) => lookingLike(description, cosine, seed))
        lookingLike(description, 0.01, seed = 10)
        val inTriage = lookingLike(description, 0.8, seed = 11, isTriaged = true)
        val recycled = lookingLike(description, 0.95, seed = 12)
        testApp.service.library.recycleAssets(Set(recycled.persistedId))
        testContext.insertAsset()

        val first = htmlSearch(host, repoId, Map("describe" -> s"  $description ", "rpp" -> "2"))
        first.statusCode shouldBe 200
        val page = first.text()
        page should include("""data-app-fragment="search-results"""")
        cellIds(page) shouldBe nearest.take(2).map(_.persistedId)
        page should include("""data-results-total="5"""")
        page should include("""data-results-total-capped="false"""")
        (page should not).include("data-results-describe")
        page should include("""data-results-q=""""")
        page should include(editFilters)
        filterChipsIn(page) shouldBe List(describeChip(description))
        (page should not).include(emptyNotice)
        (menuHost(page, "sortMenuHost") should not).include(menuDisabled)
        page should include(similarityOption)
        ordered(page, similarityOption, """data-app-search-sort="original_created_at1"""")
        (page should not).include(s"""data-app-search-sort="${Const.Search.SORT_RELEVANCE}"""")
        (menuHost(page, "groupMenuHost") should not).include(menuDisabled)
        (page should not).include(mapSegment)
        cursorOf(page).size shouldBe 1
        ordered(page, cell(nearest(1)), "data-app-search-after")
        val url = first.headers("hx-replace-url").head
        url should include("describe=a+cactus")
        url should include(s"sort=${Const.Search.SORT_SIMILARITY}")

        val whole = htmlSearch(host, repoId, Map("describe" -> description)).text()
        cellIds(whole) shouldBe nearest.map(_.persistedId)
        cursorOf(whole) shouldBe empty

        val withTriaged = htmlSearch(host, repoId, Map("describe" -> description, "triaged" -> "true"))
        withTriaged.text() should include("""data-results-total="6"""")
        cellIds(withTriaged.text()) shouldBe
          (nearest.head :: inTriage :: nearest.tail).map(_.persistedId)
        withTriaged.headers("hx-replace-url").head should include("triaged=true")
    }
  }

  test("Describe in Triage ranks triaged images by similarity and shows a notice when none match") {

    /**
     * Setup:
     *
     * A logged-in user's repository with three triaged assets whose Scene embeddings are at cosines of 0.8, 0.4 and 0.2 to the
     * embedding of "a cactus", the middle one named beach.jpg; a triaged one at 0.01, under the default Describe match threshold;
     * a sorted one at 0.9; and a triaged one at 0.95 that is recycled. The description is searched in the Triage view alone, one
     * to a page and beside the Search text "beach", and before the three exist, alone and beside "beach".
     *
     * Assertions:
     *
     * Alone, the results are the three triaged assets in cosine order, total 3, under the filtered title over the description's
     * chip with Edit, and the replaced URL keeps the view and the description. The Sort menu offers Similarity, checked, the
     * Group menu is enabled and the layout toggle has no Map. One to a page, the cursor continues to the second asset. Beside
     * "beach" the one triaged asset of that name shows, under both chips.
     *
     * Edge cases:
     *
     * The sorted asset, though nearest, the one under the threshold and the recycled one are in no page. With no triaged match,
     * the title has a notice after Edit that differs from the Library's, and is worded differently beside the Search text.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val description = "a cactus"
        val triage = Map(Api.Field.Search.VIEW -> Const.Search.View.TRIAGE)
        lookingLike(description, 0.01, seed = 4, isTriaged = true)
        lookingLike(description, 0.9, seed = 5)
        val recycled = lookingLike(description, 0.95, seed = 6, isTriaged = true)
        testApp.service.library.recycleAssets(Set(recycled.persistedId))

        val nothing = htmlSearch(host, repoId, triage + ("describe" -> description)).text()
        nothing should include("""data-results-total="0"""")
        cellIds(nothing) shouldBe empty
        ordered(nothing, editFilters, emptyNotice)
        (nothing should not).include(nothingInLibrary)

        val nothingWithin =
          htmlSearch(host, repoId, triage ++ Map("describe" -> description, Api.Field.Search.QUERY_TEXT -> "beach")).text()
        ordered(nothingWithin, editFilters, emptyNotice)
        (emptyNoticeOf(nothingWithin) == emptyNoticeOf(nothing)) shouldBe false

        val nearest = lookingLike(description, 0.8, seed = 1, isTriaged = true)
        val beach = testContext.insertAsset(
          testContext
            .makeAsset(filename = "beach.jpg", isTriaged = true)
            .copy(sceneEmbeddings = SceneEmbeddings(siglip2 = Some(TestContext.atCosine(embeddingOf(description), 0.4, 2)))))
        val farthest = lookingLike(description, 0.2, seed = 3, isTriaged = true)

        val described = htmlSearch(host, repoId, triage + ("describe" -> description))
        described.statusCode shouldBe 200
        val page = described.text()
        cellIds(page) shouldBe List(nearest, beach, farthest).map(_.persistedId)
        page should include("""data-results-total="3"""")
        page should include(s"""data-results-view="${Const.Search.View.TRIAGE}"""")
        page should include(editFilters)
        filterChipsIn(page) shouldBe List(describeChip(description))
        (page should not).include(emptyNotice)
        (menuHost(page, "sortMenuHost") should not).include(menuDisabled)
        page should include(similarityOption)
        (menuHost(page, "groupMenuHost") should not).include(menuDisabled)
        (page should not).include(mapSegment)
        val url = described.headers("hx-replace-url").head
        url should include(s"view=${Const.Search.View.TRIAGE}")
        url should include("describe=a+cactus")
        url should include(s"sort=${Const.Search.SORT_SIMILARITY}")

        val firstPage = htmlSearch(host, repoId, triage ++ Map("describe" -> description, "rpp" -> "1")).text()
        cellIds(firstPage) shouldBe List(nearest.persistedId)
        val continued = htmlSearch(
          host,
          repoId,
          triage ++ Map(
            "describe" -> description,
            "rpp" -> "1",
            Api.Field.Search.AFTER -> cursorOf(firstPage).head,
            Api.Field.Search.IS_CONTINUOUS_SCROLL -> "true")
        )
        cellIds(continued.text()) shouldBe List(beach.persistedId)

        val beside = triage ++ Map("describe" -> description, Api.Field.Search.QUERY_TEXT -> "beach")
        val narrowed = htmlSearch(host, repoId, beside).text()
        cellIds(narrowed) shouldBe List(beach.persistedId)
        filterChipsIn(narrowed) shouldBe List(describeChip(description), FilterChip(Map("q" -> "beach"), "beach"))
    }
  }

  test("A Describe search with no matching images returns an empty grid") {

    /**
     * Setup:
     *
     * A logged-in user's repository with sorted assets at cosines of 0.9 and 0.5 to the embedding of "a cactus", recycled once a
     * first page's cursor is taken; one at 0.01, under the default Describe match threshold; and one with no embedding.
     *
     * Assertions:
     *
     * "a cactus" answers the results fragment with a total of 0 and no cell, and the replaced URL keeps the description. Its
     * title keeps the description's chip and Edit, and has a notice after Edit. Within a date range or Search text that match
     * nothing, the notice, after both chips, is worded differently.
     *
     * Edge cases:
     *
     * The continuation from the old cursor, whose rows are gone, is a 204. The same filters without the description also find
     * nothing and show no notice.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val description = "a cactus"
        val near = lookingLike(description, 0.5, seed = 1)
        lookingLike(description, 0.01, seed = 2)
        val nearer = lookingLike(description, 0.9, seed = 3)
        testContext.insertAsset()

        val cursor = cursorOf(htmlSearch(host, repoId, Map("describe" -> description, "rpp" -> "1")).text()).head
        testApp.service.library.recycleAssets(Set(near.persistedId, nearer.persistedId))

        val nothing = htmlSearch(host, repoId, Map("describe" -> description))
        nothing.statusCode shouldBe 200
        nothing.text() should include("""data-app-fragment="search-results"""")
        nothing.text() should include("""data-results-total="0"""")
        cellIds(nothing.text()) shouldBe empty
        nothing.headers("hx-replace-url").head should include("describe=a+cactus")
        filterChipsIn(nothing.text()) shouldBe List(describeChip(description))
        ordered(nothing.text(), editFilters, emptyNotice)

        val filters = List(
          Map(Api.Field.Search.TAKEN_FROM -> "2031-01-01") -> FilterChip(
            Map("taken-from" -> "2031-01-01"),
            "Taken from 1 Jan 2031"),
          Map(Api.Field.Search.QUERY_TEXT -> "beach") -> FilterChip(Map("q" -> "beach"), "beach")
        )
        for ((filter, chip) <- filters) withClue(s"$filter: ") {
          val within = htmlSearch(host, repoId, filter + ("describe" -> description)).text()
          within should include("""data-results-total="0"""")
          filterChipsIn(within) shouldBe List(describeChip(description), chip)
          ordered(within, editFilters, emptyNotice)
          (emptyNoticeOf(within) == emptyNoticeOf(nothing.text())) shouldBe false
        }
        val undescribed = htmlSearch(host, repoId, filters.head._1).text()
        undescribed should include("""data-results-total="0"""")
        (undescribed should not).include(emptyNotice)

        val dry =
          htmlSearch(host, repoId, Map("describe" -> description, "after" -> cursor, "isContinuousScroll" -> "true"))
        dry.statusCode shouldBe 204
    }
  }

  test("A description with markup, quotes, an ampersand and a line break is escaped wherever it is shown") {

    /**
     * Setup:
     *
     * A logged-in user's repository with a sorted asset near a two-line description whose first line is markup around a quoted
     * word and an ampersand: `<b>"a" & b</b>`.
     *
     * Assertions:
     *
     * The results find the asset and never hold the markup as markup. The chip's attribute, text and remove label hold the
     * description with the brackets, quotes and ampersand as character references and the line break kept. The replaced URL
     * percent-encodes it, line break included, so no header holds one.
     *
     * Edge cases:
     *
     * The advanced search panel's Describe textarea holds it escaped the same way, with its line break.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val description = "<b>\"a\" & b</b>\nsecond line"
        val escaped = "&lt;b&gt;&quot;a&quot; &amp; b&lt;/b&gt;\nsecond line"
        val found = lookingLike(description, 0.9, seed = 1)

        val results = htmlSearch(host, repoId, Map("describe" -> description))
        results.statusCode shouldBe 200
        val page = results.text()
        cellIds(page) shouldBe List(found.persistedId)
        (page should not).include("<b>\"a\"")
        (page should not).include("b</b>")

        // `filterChipsIn` reads the line break as a space, as it does every run of whitespace
        filterChipsIn(page) shouldBe
          List(FilterChip(Map("describe" -> escaped), s"Describe: “${escaped.replace('\n', ' ')}”"))
        page should include(s"""data-app-filter-describe="$escaped"""")
        """<span class="name" data-option-name>([^<]*)</span>""".r.findFirstMatchIn(page).get.group(1) should include(escaped)
        page should include(s"""aria-label="Remove Describe: “$escaped”"""")

        val url = results.headers("hx-replace-url").head
        url should include("describe=%3Cb%3E%22a%22+%26+b%3C%2Fb%3E%0Asecond+line")
        (url should not).include("\n")

        val panel = requests.get(
          s"$host/htmx/search/r/$repoId/panel",
          params = Map("describe" -> description),
          headers = Map("Accept-Encoding" -> "identity"),
          cookies = testContext.cookies,
          check = false
        )
        panel.statusCode shouldBe 200
        val field = """(?s)<textarea\b[^>]*\bname="describe"[^>]*>(.*?)</textarea>""".r.findFirstMatchIn(panel.text()).get
        field.group(1) shouldBe escaped
        (panel.text() should not).include("<b>\"a\"")
    }
  }

  test("Describe continuation pages contain only the grid and paginate by cursor") {

    /**
     * Setup:
     *
     * A logged-in user's repository with five sorted assets whose Scene embeddings are at cosines of 0.9, 0.5, 0.3, 0.2 and 0.1
     * to the embedding of "a cactus", searched two to a page and continued from each page's cursor.
     *
     * Assertions:
     *
     * The second page is cells alone, with no fragment or total, its last cell carrying the next cursor; the third has no cursor.
     * The pages hold the five once each, in cosine order.
     *
     * Edge cases:
     *
     * A continuation may ask for another page size. A cursor without the continuation flag is a 400.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val description = "a cactus"
        val nearest = List(0.9, 0.5, 0.3, 0.2, 0.1).zipWithIndex.map((cosine, seed) => lookingLike(description, cosine, seed))
        val params = Map("describe" -> description, "rpp" -> "2")
        def continued(cursor: String, rpp: String = "2") =
          htmlSearch(host, repoId, params + ("rpp" -> rpp) + ("after" -> cursor) + ("isContinuousScroll" -> "true"))

        val page1 = htmlSearch(host, repoId, params).text()
        val page2 = continued(cursorOf(page1).head)
        page2.statusCode shouldBe 200
        (page2.text() should not).include("data-app-fragment")
        (page2.text() should not).include("data-results-total")
        cursorOf(page2.text()).size shouldBe 1
        val page3 = continued(cursorOf(page2.text()).head).text()
        cursorOf(page3) shouldBe empty

        List(page1, page2.text(), page3).map(cellIds) shouldBe nearest.map(_.persistedId).grouped(2).toList

        cellIds(continued(cursorOf(page1).head, rpp = "1").text()) shouldBe List(nearest(2).persistedId)

        val withoutFlag = htmlSearch(host, repoId, params + ("after" -> cursorOf(page1).head))
        withoutFlag.statusCode shouldBe 400
    }
  }

  test("Describe shows a header and count for weaker matches on the page where they begin") {

    /**
     * Setup:
     *
     * A logged-in user's repository with five sorted assets at cosines of 0.9, 0.8, 0.7, 0.5 and 0.3 to the embedding of "a
     * cactus", and a Describe weaker matches ratio of 0.75: the line is at a cosine of 0.675, so the last two are weaker matches.
     * The description is searched on one page, then two to a page.
     *
     * Assertions:
     *
     * On one page the weaker matches' header stands between the third cell and the fourth, with their count of 2 for the client
     * to count down and no checkbox. Two to a page, it is on the second page alone, between its two cells.
     *
     * Edge cases:
     *
     * With a ratio of 0 the page has no header.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val description = "a cactus"
        val nearest = List(0.9, 0.8, 0.7, 0.5, 0.3).zipWithIndex.map((cosine, seed) => lookingLike(description, cosine, seed))
        val header = """class="result-group weaker-matches""""
        val weakerCount = """<span class="count" data-count="2">(2 items)</span>"""
        def search(params: (String, String)*): String = htmlSearch(host, repoId, Map("describe" -> description) ++ params).text()
        App.altitude.settings.save(Map(Settings.SEARCH_DESCRIBE_WEAKER_MATCH_RATIO -> "0.75"))

        val whole = search()
        cellIds(whole) shouldBe nearest.map(_.persistedId)
        header.r.findAllIn(whole).size shouldBe 1
        ordered(whole, cell(nearest(2)), header)
        ordered(whole, header, weakerCount)
        ordered(whole, weakerCount, cell(nearest(3)))
        (whole should not).include("group-checkmark")

        val page1 = search("rpp" -> "2")
        (page1 should not).include(header)
        val page2 = search("rpp" -> "2", "after" -> cursorOf(page1).head, "isContinuousScroll" -> "true")
        ordered(page2, cell(nearest(2)), header)
        ordered(page2, weakerCount, cell(nearest(3)))
        val page3 = search("rpp" -> "2", "after" -> cursorOf(page2).head, "isContinuousScroll" -> "true")
        cellIds(page3) shouldBe List(nearest(4).persistedId)
        (page3 should not).include(header)

        App.altitude.settings.save(Map(Settings.SEARCH_DESCRIBE_WEAKER_MATCH_RATIO -> "0"))
        (search() should not).include(header)
    }
  }

  test("Sorting or grouping a Describe search keeps weaker matches in a separate group with its own header") {

    /**
     * Setup:
     *
     * A logged-in user's repository with five sorted assets at cosines of 0.9, 0.8, 0.7, 0.5 and 0.3 to the embedding of "a
     * cactus", named c, a, e, d and b, the first, third and fifth taken on January 2, 2026 and the others on January 1; a
     * Describe weaker matches ratio of 0.75, so d and b are weaker matches. The description is searched sorted by file name, then
     * grouped by Date Taken.
     *
     * Assertions:
     *
     * By file name the cells are a, c, e, then the weaker matches' header with their count, then b, d; the Sort menu checks the
     * file name sort with Similarity offered unchecked, and the replaced URL keeps the sort. Two to a page, the second page holds
     * e, the header and b. Grouped by Date Taken, January 2 (c, e) and January 1 (a) come before the weaker matches' header, and
     * January 2 (b) and January 1 (d) after it; the Group menu checks the grouping, and the replaced URL keeps it.
     *
     * Edge cases:
     *
     * The weaker matches' header has no checkbox, while every day header has one. A cursor of the sorted search is refused for
     * the search in its own order.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val description = "a cactus"
        val second = LocalDateTime.of(2026, 1, 2, 10, 0)
        val first = LocalDateTime.of(2026, 1, 1, 10, 0)
        val assets = List(
          (0.9, "c", second),
          (0.8, "a", first),
          (0.7, "e", second),
          (0.5, "d", first),
          (0.3, "b", second)).zipWithIndex.map {
          case ((cosine, name, taken), seed) =>
            name -> testContext.insertAsset(
              testContext
                .makeAsset(filename = s"$name.jpg", originalCreatedAt = Some(taken))
                .copy(sceneEmbeddings =
                  SceneEmbeddings(siglip2 = Some(TestContext.atCosine(embeddingOf(description), cosine, seed)))))
        }.toMap
        def named(names: String): List[String] = names.map(name => assets(name.toString).persistedId).toList
        val weakerHeader = """class="result-group weaker-matches""""
        val weakerCount = """<span class="count" data-count="2">(2 items)</span>"""
        def search(params: (String, String)*) = htmlSearch(host, repoId, Map("describe" -> description) ++ params)
        App.altitude.settings.save(Map(Settings.SEARCH_DESCRIBE_WEAKER_MATCH_RATIO -> "0.75"))

        val sorted = search("sort" -> "filename0")
        sorted.statusCode shouldBe 200
        val byName = sorted.text()
        cellIds(byName) shouldBe named("acebd")
        weakerHeader.r.findAllIn(byName).size shouldBe 1
        ordered(byName, cell(assets("e")), weakerHeader)
        ordered(byName, weakerHeader, weakerCount)
        ordered(byName, weakerCount, cell(assets("b")))
        byName should include("""data-app-search-sort="filename0" aria-checked="true">""")
        byName should include(s"""data-app-search-sort="${Const.Search.SORT_SIMILARITY}" >""")
        (menuHost(byName, "sortMenuHost") should not).include(menuDisabled)
        replacedUrl(sorted) should include("sort=filename0")

        val page1 = search("sort" -> "filename0", "rpp" -> "2").text()
        cellIds(page1) shouldBe named("ac")
        (page1 should not).include(weakerHeader)
        val page2 =
          search("sort" -> "filename0", "rpp" -> "2", "after" -> cursorOf(page1).head, "isContinuousScroll" -> "true").text()
        cellIds(page2) shouldBe named("eb")
        ordered(page2, cell(assets("e")), weakerHeader)
        ordered(page2, weakerHeader, cell(assets("b")))
        val page3 =
          search("sort" -> "filename0", "rpp" -> "2", "after" -> cursorOf(page2).head, "isContinuousScroll" -> "true").text()
        cellIds(page3) shouldBe named("d")
        (page3 should not).include(weakerHeader)
        search("after" -> cursorOf(page1).head, "isContinuousScroll" -> "true").statusCode shouldBe 400

        val grouped = search("groupBy" -> "dateTaken")
        grouped.statusCode shouldBe 200
        val byDay = grouped.text()
        cellIds(byDay) shouldBe named("ceabd")
        val headers =
          """class="result-group[^"]*"( data-group-key="([^"]*)")?""".r.findAllMatchIn(byDay).map(m => Option(m.group(2))).toList
        headers shouldBe List(Some("2026-01-02"), Some("2026-01-01"), None, Some("2026-01-02"), Some("2026-01-01"))
        ordered(byDay, cell(assets("a")), weakerHeader)
        // A day's header counts two as well: the weaker matches' count is the one after their header
        ordered(byDay.substring(byDay.indexOf(weakerHeader)), weakerCount, cell(assets("b")))
        "group-checkmark".r.findAllIn(byDay).size shouldBe 4
        byDay should include(
          """data-app-search-group-by="dateTaken" data-app-search-group-direction="desc" aria-checked="true">""")
        byDay should include(similarityOption)
        replacedUrl(grouped) should include("groupBy=dateTaken")
    }
  }

  test("A cursor can continue only the search that created it, including its description and filters") {

    /**
     * Setup:
     *
     * A logged-in user's repository with three sorted assets near the embedding of "a cactus", two of them named for a cactus,
     * and a fourth in triage. Three searches, one asset to a page, each with its first page's cursor: the Search text "cactus",
     * the description "a cactus", and the description within that Search text.
     *
     * Assertions:
     *
     * Each cursor continues its own search and is refused for the other two with a 400 saying it does not belong to the search.
     *
     * Edge cases:
     *
     * A Describe search's cursor is refused for another description, another Search text, and with the triaged assets. The
     * description within the Search text continues to the second asset named for a cactus, not to the nearer one that is not.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val description = "a cactus"
        val assets = List(0.9, 0.5, 0.3).zipWithIndex.map((cosine, seed) => lookingLike(description, cosine, seed))
        lookingLike(description, 0.8, seed = 11, isTriaged = true)
        List(assets(0), assets(2)).zip(List("cactus one.jpg", "cactus two.jpg")).foreach {
          (asset, name) => testApp.service.asset.rename(asset.persistedId, name)
        }

        val byText = Map("q" -> "cactus", "rpp" -> "1")
        val byDescription = Map("describe" -> description, "rpp" -> "1")
        val within = byText ++ byDescription
        val searches = List(byText, byDescription, within)
        val cursors = searches.map(search => cursorOf(htmlSearch(host, repoId, search).text()).head)
        def continued(search: Map[String, String], cursor: String) =
          htmlSearch(host, repoId, search + ("after" -> cursor) + ("isContinuousScroll" -> "true"))

        for ((search, n) <- searches.zipWithIndex; (cursor, m) <- cursors.zipWithIndex) withClue(s"$search, cursor $m: ") {
          val response = continued(search, cursor)
          if (n == m) response.statusCode shouldBe 200
          else {
            response.statusCode shouldBe 400
            response.text() shouldBe "The cursor does not belong to this search"
          }
        }

        val refusals = List(
          continued(within + ("describe" -> "a man in a suit"), cursors(2)),
          continued(within + ("q" -> "one"), cursors(2)),
          continued(within + ("triaged" -> "true"), cursors(2)),
          continued(byDescription + ("triaged" -> "true"), cursors(1))
        )
        refusals.foreach {
          refused =>
            refused.statusCode shouldBe 400
            refused.text() shouldBe "The cursor does not belong to this search"
        }

        cellIds(continued(byDescription, cursors(1)).text()) shouldBe List(assets(1).persistedId)
        cellIds(continued(within, cursors(2)).text()) shouldBe List(assets(2).persistedId)
    }
  }

  test("Describe ranks images within the filtered matches and titles results by their filters") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder Trips, the person Alice and the Location Lisbon. Six sorted assets near the
     * embedding of "a cactus", at cosines of 0.9, 0.8, 0.7, 0.6, 0.5 and 0.4, all named for a beach and taken in June 2024: the
     * first is outside the folder, the second has no Face of Alice, the fourth is outside the Location, and the other three match
     * every filter.
     *
     * Assertions:
     *
     * The description within the Search text "beach", the folder, Alice, the Location and June 2024, two to a page, shows the two
     * nearest of the three matching assets in cosine order, total 3. The fragment names the Search text and has the filtered
     * title with Edit over the description's chip, then a chip per filter in the order of the panel's fields. The replaced URL
     * keeps every filter, the description and the similarity sort. The next page is the third asset, cells alone.
     *
     * Edge cases:
     *
     * The description within the folder or the person alone has the filtered title over the two chips, not the folder's path or
     * the person's block. An unknown person beside the description is not a 404: it matches nothing and has no chip, and the
     * notice is the Library's.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val description = "a cactus"
        val trips = testApp.service.folder.add("Trips")
        val alice = testApp.service.person.addPerson(Person(name = Some("Alice")))
        val lisbon = testApp.service.location.addLocation("Lisbon", 38.72, -9.14)
        val near = List(0.9, 0.8, 0.7, 0.6, 0.5, 0.4).zipWithIndex.map((cosine, seed) => lookingLike(description, cosine, seed))
        near.zipWithIndex.foreach {
          (asset, n) =>
            testApp.service.asset.rename(asset.persistedId, s"beach $n.jpg")
            val takenAt = LocalDateTime.parse("2024-06-15T10:00:00")
            testContext.setAssetDates(asset.persistedId, Some(takenAt), OffsetDateTime.of(takenAt, ZoneOffset.UTC))
        }
        testApp.service.library.moveAssetsToFolder(near.tail.map(_.persistedId).toSet, trips.persistedId)
        (near.head :: near.drop(2)).zipWithIndex.foreach {
          (asset, seed) => testContext.addTestFace(alice, asset, TestContext.unitVector(seed))
        }
        testApp.service.location.setLocation(lisbon.persistedId, (near.take(3) ++ near.drop(4)).map(_.persistedId).toSet)
        val matching = List(near(2), near(4), near(5))

        val filters = Map(
          Api.Field.Search.QUERY_TEXT -> "beach",
          Api.Field.Search.FOLDER_ID -> trips.persistedId,
          Api.Field.Search.PERSON_ID -> alice.persistedId,
          Api.Field.Search.LOCATION_ID -> lisbon.persistedId,
          Api.Field.Search.TAKEN_FROM -> "2024-06-01",
          Api.Field.Search.TAKEN_TO -> "2024-06-30"
        )
        val described = filters + ("describe" -> description) + ("rpp" -> "2")

        val first = htmlSearch(host, repoId, described)
        first.statusCode shouldBe 200
        val page = first.text()
        page should include("""data-app-fragment="search-results"""")
        cellIds(page) shouldBe matching.take(2).map(_.persistedId)
        page should include("""data-results-total="3"""")
        (page should not).include("data-results-describe")
        page should include("""data-results-q="beach"""")
        page should include(editFilters)
        (page should not).include("""id="person"""")
        (page should not).include("""class="crumbs"""")
        filterChipsIn(page) shouldBe List(
          describeChip(description),
          FilterChip(Map("q" -> "beach"), "beach"),
          FilterChip(Map("folder-id" -> trips.persistedId), "Trips"),
          FilterChip(Map("person-id" -> alice.persistedId), "Alice"),
          FilterChip(Map("location-id" -> lisbon.persistedId), "Lisbon"),
          FilterChip(Map("taken-from" -> "2024-06-01", "taken-to" -> "2024-06-30"), "Taken 1 Jun – 30 Jun 2024")
        )
        val url = replacedUrl(first)
        (filters.values.toList :+ "describe=a cactus" :+ s"sort=${Const.Search.SORT_SIMILARITY}").foreach(url should include(_))

        val second = htmlSearch(host, repoId, described + ("after" -> cursorOf(page).head) + ("isContinuousScroll" -> "true"))
        second.statusCode shouldBe 200
        cellIds(second.text()) shouldBe List(matching(2).persistedId)
        (second.text() should not).include(editFilters)
        cursorOf(second.text()) shouldBe empty

        for (filter <- List(Api.Field.Search.FOLDER_ID, Api.Field.Search.PERSON_ID)) withClue(s"$filter: ") {
          val one = htmlSearch(host, repoId, Map("describe" -> description, filter -> filters(filter))).text()
          one should include(editFilters)
          (one should not).include("""id="person"""")
          (one should not).include("""class="crumbs"""")
          filterChipsIn(one).map(_.text) shouldBe
            List(describeChip(description).text, if (filter == Api.Field.Search.FOLDER_ID) "Trips" else "Alice")
        }

        val unknown = java.util.UUID.randomUUID.toString
        val nobody = htmlSearch(host, repoId, Map("describe" -> description, Api.Field.Search.PERSON_ID -> unknown))
        nobody.statusCode shouldBe 200
        nobody.text() should include("""data-results-total="0"""")
        filterChipsIn(nobody.text()) shouldBe List(describeChip(description))
        nobody.text() should include(nothingInLibrary)
    }
  }

  test("Blank or oversized descriptions and incompatible filters return 400 with an explanation") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder Trips, and requests with a description that is empty, blank or of 301
     * characters; beside an album, a Triage subset, a map area or the map layout; in the trash; beside a filter refused on its
     * own; and beside a sort or a grouping no search takes.
     *
     * Assertions:
     *
     * Each is a plain-text 400 whose message says what is wrong: the description's length, the parameter or view a description
     * does not take, or why the filter, sort or grouping is refused without a description.
     *
     * Edge cases:
     *
     * A description of 300 characters, with the grid layout and the triage filter named, beside each Search filter, or beside a
     * sort or grouping a search takes is answered. An out-of-bounds page size is refused as for any search, as is the similarity
     * sort without a description.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val folder = testApp.service.folder.add("Trips")
        val elevenPeople = List.fill(11)(java.util.UUID.randomUUID.toString).mkString(",")
        val takesNo = "A description takes no"
        val refused = List(
          Map("describe" -> "") -> "A description cannot be blank",
          Map("describe" -> "  \n ") -> "A description cannot be blank",
          Map("describe" -> "a" * 301) -> "A description has at most 300 characters",
          Map("albumId" -> "best") -> s"$takesNo albumId",
          Map("subset" -> TriageSubset.NoLocation.apiValue) -> s"$takesNo subset",
          Map("bbox" -> "1,2,3,4") -> s"$takesNo bbox",
          Map("layout" -> Const.Search.Layout.MAP) -> s"$takesNo layout=map",
          Map("folderId" -> folder.persistedId, "albumId" -> "best", "subset" -> TriageSubset.NoLocation.apiValue) ->
            s"$takesNo albumId, subset",
          Map("sort" -> Const.Search.SORT_RELEVANCE) -> "sort=relevance needs Search text (q)",
          Map("sort" -> "likeness") -> "Unknown sort",
          Map("groupBy" -> "album") -> "Unknown groupBy value",
          Map("view" -> Const.Search.View.TRASHBIN) -> "A description does not search the trash",
          Map("personId" -> elevenPeople) -> "A search names at most 10 people",
          Map("takenFrom" -> "june") -> "takenFrom must be a date, as 2024-06-01",
          Map("personId" -> "alice,bob", "peopleMatch" -> "some") -> "Unknown peopleMatch value",
          Map("rpp" -> "0") -> s"rpp must be between 1 and ${Const.Search.MAX_RPP}"
        )

        for ((params, message) <- refused) withClue(s"$params: ") {
          val response = htmlSearch(host, repoId, Map("describe" -> "a cactus") ++ params)
          response.statusCode shouldBe 400
          response.text() shouldBe message
        }

        val taken = List(
          Map("describe" -> "a" * 300),
          Map("describe" -> "a cactus", "layout" -> Const.Search.Layout.GRID, "triaged" -> "false"),
          Map("describe" -> "a cactus", "view" -> Const.Search.View.DEFAULT),
          Map("describe" -> "a cactus", "q" -> "beach"),
          Map("describe" -> "a cactus", "folderId" -> folder.persistedId),
          Map("describe" -> "a cactus", "personId" -> "alice"),
          Map("describe" -> "a cactus", "personId" -> "alice,bob", "peopleMatch" -> "any"),
          Map("describe" -> "a cactus", "locationId" -> "lisbon"),
          Map("describe" -> "a cactus", "takenFrom" -> "2024-06-01"),
          Map("describe" -> "a cactus", "takenTo" -> "2024-06-30"),
          Map("describe" -> "a cactus", "importedFrom" -> "2024-06-01"),
          Map("describe" -> "a cactus", "importedTo" -> "2024-06-30"),
          Map("describe" -> "a cactus", "sort" -> "created_at1"),
          Map("describe" -> "a cactus", "sort" -> Const.Search.SORT_SIMILARITY),
          Map("describe" -> "a cactus", "q" -> "beach", "sort" -> Const.Search.SORT_RELEVANCE),
          Map("describe" -> "a cactus", "groupBy" -> "dateTaken", "groupDirection" -> "asc"),
          Map("describe" -> "a cactus", "groupBy" -> "location")
        )
        for (params <- taken) withClue(s"$params: ")(htmlSearch(host, repoId, params).statusCode shouldBe 200)

        val undescribed = htmlSearch(host, repoId, Map("sort" -> Const.Search.SORT_SIMILARITY))
        undescribed.statusCode shouldBe 400
        undescribed.text() shouldBe "sort=similarity needs a description (describe)"
    }
  }
}
