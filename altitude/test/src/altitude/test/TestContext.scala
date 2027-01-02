package altitude.test

import altitude.test.IntegrationTestUtil.generateRandomImagBytesBgr
import java.lang.Thread.sleep
import java.net.HttpCookie
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.HexFormat
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import org.apache.commons.dbutils.QueryRunner
import org.apache.commons.dbutils.handlers.MapListHandler
import org.apache.commons.io.FileUtils
import org.apache.pekko.stream.scaladsl.Source

import scala.collection.mutable
import scala.concurrent.Await
import scala.concurrent.duration.Duration
import scala.jdk.CollectionConverters.*
import scala.util.Random
import scala.util.Using

import altitude.core.Altitude
import altitude.core.Const as C
import altitude.core.FieldConst
import altitude.core.IllegalOperationException
import altitude.core.RequestContext
import altitude.core.dao.jdbc.BaseDao
import altitude.core.dao.sqlite.SqliteOverrides
import altitude.core.models.AccountSnapshot
import altitude.core.models.AccountType
import altitude.core.models.Asset
import altitude.core.models.AssetImage
import altitude.core.models.AssetType
import altitude.core.models.AssetVersion
import altitude.core.models.AssetWithData
import altitude.core.models.CaptureDateSource
import altitude.core.models.CustomField
import altitude.core.models.CustomFieldForm
import altitude.core.models.CustomFieldType
import altitude.core.models.EditRecipe
import altitude.core.models.ExternalFile
import altitude.core.models.ExternalFolder
import altitude.core.models.Face
import altitude.core.models.Folder
import altitude.core.models.Histogram
import altitude.core.models.ImageQuality
import altitude.core.models.Import
import altitude.core.models.ImportAsset
import altitude.core.models.ImportFile
import altitude.core.models.ImportOrigin
import altitude.core.models.ImportOutcome
import altitude.core.models.LibraryHistoryEntry
import altitude.core.models.Location
import altitude.core.models.Permissions
import altitude.core.models.Person
import altitude.core.models.Preset
import altitude.core.models.Repository
import altitude.core.models.SceneEmbedding
import altitude.core.models.SeenVersion
import altitude.core.models.Storage
import altitude.core.models.User
import altitude.core.models.WatchFolderFile
import altitude.core.pipeline.PipelineTypes.PipelineContext
import altitude.core.pipeline.PipelineTypes.TAssetOrInvalid
import altitude.core.pipeline.PipelineTypes.TDataAssetWithContext
import altitude.core.pipeline.PipelineUtils
import altitude.core.pipeline.sinks.AssetSeqOutputSink
import altitude.core.service.ExternalFolderService
import altitude.core.service.FaceDetectionService
import altitude.core.service.FaceRecognitionService
import altitude.core.service.WatchFolderService
import altitude.core.service.scan.DirectoryWalk.Found
import altitude.core.service.scan.ScanRounds
import altitude.core.util.Query
import altitude.core.util.Sha256
import altitude.core.util.Util

object TestContext {
  val ASSET_SIZE = 652084

  /** What the name of a stored original ends in, by media type. Written out, so that a wrong name in the app fails a test. */
  private val ORIGINAL_SUFFIXES = Map(
    "image/jpeg" -> ".jpg",
    "image/png" -> ".png",
    "image/x-raw-nikon" -> ".nef",
    "video/mp4" -> ".mp4"
  )

  /** What [[TestContext.storedImages]] has of the Preview and the Large Preview of a version, given its [[TestContext.keyed]] */
  def previewNames(key: String = ""): Set[String] = Set(s"preview$key.webp", s"large-preview$key.webp")

  /** A Date Taken, for an asset that has one: `makeAsset` gives an asset none */
  val DATE_TAKEN: Option[LocalDateTime] = Some(LocalDateTime.parse("2024-06-15T12:00:00"))

  /**
   * Numbers the test JVM's fixture Libraries: a Library name is unique instance-wide (`repository_01`), and an integration
   * bundle's database keeps every test's Libraries
   */
  private val repositoryNumber = new AtomicInteger(0)

  def nextRepositoryName(): String = s"Test Repository ${repositoryNumber.incrementAndGet()}"
  val USER_PASSWORD = "password123"

  /** A hash of [[USER_PASSWORD]] that jBCrypt made, as accounts older than Argon2id hold */
  val USER_PASSWORD_BCRYPT = "$2a$10$vnOnD7fBhvxonYSdi9bQt.pNVcIfe/67mRWfjeb/h1Jx0NvSSDCbi"

  /** A checksum of the stored form, 64 lowercase hex characters of random bytes, distinct for every call */
  def randomChecksum: String = HexFormat.of().formatHex(Random.nextBytes(32))

  /**
   * A file name no Search text of a test finds by chance. A search matches the start of each word of a name, and letters and
   * digits in random order hold words: `x7oneK` has "one". This is one word, in one case, that starts as no word does.
   */
  def randomFileName: String = "qzx" + Util.randomStr(47).toLowerCase.filter(_.isLetter)

  /** A reproducible unit vector; two seeds give vectors about a cosine distance of 1 apart */
  def unitVector(seed: Int): Array[Float] = {
    val random = new Random(seed)
    FaceRecognitionService.meanNormalized(
      Seq(Array.fill(FaceDetectionService.EMBEDDING_DIMENSIONS)(random.nextGaussian().toFloat)))
  }

  /**
   * A unit vector between two, `parts` of the first to one of the second. For two vectors a cosine distance of 1 apart, the
   * result is about 0.29 from the first at one part, 0.11 at two, 0.05 at three, 0.03 at four and 0.02 at five, so the mixes of
   * one pair keep their order by `parts` whatever the pair's own distance
   */
  def between(vector: Array[Float], other: Array[Float], parts: Int): Array[Float] =
    FaceRecognitionService.meanNormalized(Seq.fill(parts)(vector) :+ other)

  /** A detection's Face with the given embedding, as detection hands it to recognition, before any Person has it */
  def detectedFace(features: Array[Float], isEnrolled: Boolean = true): Face =
    Face(
      x1 = 0,
      y1 = 0,
      width = 10,
      height = 10,
      detectionScore = 0.9,
      checksum = randomChecksum,
      features = features,
      quality = 20.0,
      isEnrolled = isEnrolled)

  /** A detection with the given embedding and a random display crop, as detection hands it to recognition */
  def detection(features: Array[Float], isEnrolled: Boolean = true): (Face, Array[Byte]) =
    (detectedFace(features, isEnrolled).copy(id = Some(BaseDao.genId)), generateRandomImagBytesBgr())

  /** A Scene embedding at `cosine` to the unit vector `embedding`, the rest along a random orthogonal direction by `seed` */
  def atCosine(embedding: SceneEmbedding, cosine: Double, seed: Int): SceneEmbedding = {
    val along = embedding.values.map(_.toDouble)
    val random = new Random(seed)
    val noise = Array.fill(along.length)(random.nextGaussian())
    val overlap = noise.indices.map(i => noise(i) * along(i)).sum
    val across = noise.indices.map(i => noise(i) - overlap * along(i))
    val length = math.sqrt(across.map(v => v * v).sum)
    SceneEmbedding(
      IArray.from(across.indices.map(i => (cosine * along(i) + math.sqrt(1 - cosine * cosine) * across(i) / length).toFloat)))
  }

  /**
   * Names in the order a person reads them (the natural order, `SortKey.of`), mixing what orders apart: a symbol, a leading
   * number, a space before a parenthesis, digit runs of one and two digits, an accent and case, so a test of a list's order
   * checks it against this.
   */
  val NATURAL_NAMES: List[String] = List(
    "\uD83D\uDE42.jpg",
    "2020.jpg",
    "a (2).jpg",
    "A (10).jpg",
    "a.jpg",
    "beach.jpg",
    "emile.jpg",
    "\u00C9mile.jpg",
    "IMG_9.jpg",
    "img_10.jpg",
    "Zebra.jpg",
    "zoo.jpg"
  )

  /** The tables that carry `repository_id`, whose rows only their own repository's context reaches */
  val SCOPED_TABLES: List[String] = List(
    "asset",
    "folder",
    "album",
    "album_asset",
    "location",
    "location_asset",
    "person",
    "person_distinct",
    "face",
    "stats",
    "search_document",
    "import",
    "import_file",
    "import_watch_folder",
    "watch_folder_file",
    "external_folder",
    "external_file",
    "external_closed_directory",
    "external_removal",
    "recoverable_asset",
    "recoverable_membership",
    "recoverable_cover",
    "external_history",
    "external_history_file",
    "library_history",
    "asset_version",
    "near_duplicate_pair",
    "setting_override",
    "custom_field",
    "custom_field_preset",
    "custom_field_value"
  )
}

class TestContext(val testApp: Altitude) {
  var users: List[User] = List()
  var repositories: List[Repository] = List()
  var assets: List[Asset] = List()
  var cookies: Map[String, HttpCookie] = Map.empty

  // An email address holds an "@", or a login with it is looked up as a username
  def makeUser(): User = User(
    email = s"${Util.randomStr()}@example.com",
    username = Util.randomStr(),
    name = Util.randomStr(),
    accountType = AccountType.User
  )

  def makeAdminUser(): User = makeUser().copy(accountType = AccountType.Admin)

  /** An Admin account of random names, stored */
  def persistAdmin(): User = persistUser(Some(makeAdminUser()))

  /** The account `user` describes (a User of random names when None), under `username` when one is given */
  def persistUser(
      user: Option[User] = None,
      password: String = TestContext.USER_PASSWORD,
      username: Option[String] = None): User = {
    val model = user.getOrElse(makeUser())
    val userModel = username.fold(model)(name => model.copy(username = name))

    val persistedUser: User = testApp.service.user.add(userModel, password = password)
    users = users ::: persistedUser :: Nil

    if (users.length == 1) {
      testApp.service.user.switchContextToUser(persistedUser)
    }

    persistedUser
  }

  /**
   * A Library, which has no owner and grants nobody access (see [[grant]]). The context gets an account first when it has none,
   * since every asset has an owner; the first Library becomes the context repository. It is recorded as no account's last active
   * one, so a test of where a login lands records that itself.
   */
  def persistRepository(storage: Storage = Storage.ThisServer): Repository = {
    if (users.isEmpty) {
      persistUser(None)
    }

    val persistedRepo: Repository =
      testApp.service.repository.addRepository(name = TestContext.nextRepositoryName(), storage = storage)
    repositories = repositories ::: persistedRepo :: Nil

    if (repositories.length == 1) {
      testApp.service.repository.switchContextToRepository(persistedRepo)
    }

    persistedRepo
  }

  /**
   * Rewrites where the Library keeps its files, as nothing in the app does, and answers the Library as it is then, for the test
   * to switch to. `config` is the JSON of its `file_store_config`. Files that it has already stay where they are.
   */
  def setStorage(repository: Repository, storeType: String, config: String): Repository = {
    val json = if (testApp.dataSourceType == C.DbEngineName.POSTGRES) "CAST(? AS jsonb)" else "?"
    testApp.txManager.withTransaction {
      new QueryRunner().update(
        RequestContext.getConn,
        s"UPDATE repository SET file_store_type = ?, file_store_config = $json WHERE id = ?",
        storeType,
        config,
        repository.persistedId): Unit
    }
    testApp.clearState()
    val changed = testApp.service.repository.getById(repository.persistedId)
    repositories = repositories.map(library => if (library.id == changed.id) changed else library)
    changed
  }

  /**
   * [[setStorage]] to the test instance's Object store, which gets the marker of the Library, unless `isMarked` is false, as for
   * one that cannot be reached
   */
  def keepOnObjectStore(repository: Repository, isMarked: Boolean = true): Repository = {
    val config = ujson.write(ujson.Obj(FieldConst.Repository.OBJECT_STORE -> TestObjectStore.NAME))
    val library = setStorage(repository, C.StorageEngineName.S3, config)
    if (isMarked) testApp.service.fileStores.prepare(library)
    library
  }

  /** Gives a User or a Guest access to the Library with `permissions` (none for a Guest, who holds none) */
  def grant(account: User, repository: Repository, permissions: Permissions = Permissions.all): Unit =
    testApp.service.repository.setGrant(account.persistedId, repository.persistedId, permissions)

  /** The account's Permissions in the Library as stored, None when it holds no grant there: the grant table read through its DAO */
  def grantOf(account: User, repositoryId: String): Option[Permissions] =
    testApp.txManager.asReadOnly(testApp.DAO.repositoryGrant.getGrant(account.persistedId, repositoryId)).map(_.permissions)

  def makeAsset(
      repository: Option[Repository] = None,
      filename: String = TestContext.randomFileName,
      user: Option[User] = None,
      folder: Option[Folder] = None,
      isTriaged: Boolean = false,
      isRecycled: Boolean = false,
      originalCreatedAt: Option[LocalDateTime] = None,
      originalCreatedAtSource: Option[CaptureDateSource] = None): Asset = {
    if (repository.isEmpty && repositories.isEmpty) {
      throw new RuntimeException("Cannot make an asset without a repository previously created")
    }

    if (repository.isEmpty && repositories.length > 1) {
      throw new RuntimeException("Cannot make an asset when there are multiple test context repositories. Specify one explicitly")
    }

    val currentRepo = repository.getOrElse(repositories.headOption.get)
    val folderId =
      if (folder.isDefined) folder.get.persistedId
      else if (isTriaged) ""
      else currentRepo.rootFolderId

    val currentUser = user.getOrElse(this.user)

    Asset(
      ownerUserId = currentUser.persistedId,
      originalOwner = AccountSnapshot.of(currentUser),
      folderId = folderId,
      assetType = new AssetType(mediaType = "image", mediaSubtype = "png", mime = "image/png"),
      fileName = filename,
      checksum = TestContext.randomChecksum,
      sizeBytes = TestContext.ASSET_SIZE,
      isTriaged = isTriaged,
      isRecycled = isRecycled,
      originalCreatedAt = originalCreatedAt,
      originalCreatedAtSource = originalCreatedAtSource
    )
  }

  /** An asset over a staged random image, the way an upload hands one to the pipeline */
  def makeAssetWithData(asset: Option[Asset] = None): AssetWithData = AssetWithData(
    asset = asset.getOrElse(makeAsset()),
    path = testApp.service.staging.stage(generateRandomImagBytesBgr(dimensions = 150))
  )

  def persistAsset(
      repository: Option[Repository] = None,
      user: Option[User] = None,
      folder: Option[Folder] = None,
      isTriaged: Boolean = false,
      isRecycled: Boolean = false): Asset = {

    if (repository.isEmpty && repositories.length > 1) {
      throw new RuntimeException(
        "Cannot use existing repository when there are  multiple test context repositories - must supply a repository explicitly")
    }

    val persistedRepository = repository.getOrElse(repositories.headOption.getOrElse(persistRepository()))

    val asset = makeAsset(
      repository = Some(persistedRepository),
      user = user,
      folder = folder,
      isTriaged = isTriaged,
      isRecycled = isRecycled
    )

    val dataAsset = makeAssetWithData(Some(asset))

    val imported: Asset = addAsset(dataAsset)

    // With the Scene models on, the import may pair this undated random image with an earlier one by likeness (random hashes
    // never pair). A fixture stays plain, so the Sequence it got is cleared from every member. That would wipe a stamped
    // Sequence (`setAssetSequence`), so pairing with one fails the test instead
    val persistedAsset = imported.sequenceId.fold(imported) {
      sequenceId =>
        if (stampedSequences.contains(sequenceId)) {
          throw new IllegalStateException(
            s"Fixture [${imported.persistedId}] paired with the stamped Sequence [$sequenceId]: persist the fixture before " +
              "the stamp, or give it a shape the import cannot pair")
        }
        testApp.txManager.withTransaction {
          new QueryRunner().update(
            RequestContext.getConn,
            "UPDATE asset SET sequence_id = NULL WHERE sequence_id = ?",
            sequenceId)
        }
        imported.copy(sequenceId = None)
    }

    assets = assets ::: persistedAsset :: Nil

    persistedAsset
  }

  /**
   * A fixture without the import pipeline: persisted, indexed, completed and counted as the import's database stages leave it,
   * but with no file, Preview, faces, Image quality, hash or Scene embeddings (`persistAsset` has those). With no hash it is no
   * frame, so it joins no Sequence unless stamped (`setAssetSequence`).
   */
  def insertAsset(asset: Asset = makeAsset()): Asset = {
    val completed = testApp.service.intake.completeImport(testApp.service.intake.persistAndIndex(asset))
    assets = assets ::: completed :: Nil
    completed
  }

  def insertAssetIn(folder: Folder, isTriaged: Boolean = false, repository: Option[Repository] = None): Asset =
    insertAsset(makeAsset(repository = repository, folder = Some(folder), isTriaged = isTriaged))

  /** [[insertAsset]] into the Location, and into no folder that is listed: the root folder, or none when triaged */
  def insertAssetAt(location: Location, isTriaged: Boolean = false, repository: Option[Repository] = None): Asset = {
    val asset = insertAsset(makeAsset(repository = repository, isTriaged = isTriaged))
    testApp.service.location.setLocation(location.persistedId, Set(asset.persistedId))
    asset
  }

  /** An External folder of the context Library, written through the DAO: its path is on no disk, so nothing can scan it */
  def insertExternalFolder(name: String): ExternalFolder =
    testApp.txManager.withTransaction {
      val path = s"/nonexistent/external-folder-${UUID.randomUUID}"
      val externalFolder =
        testApp.DAO.externalFolder.add(ExternalFolder(folderId = BaseDao.genId, path = path, accountId = user.persistedId))
      testApp.service.folder.addExternal(externalFolder, name)
      externalFolder
    }

  /** The ID of a new Custom field of the context Library that uses Presets, with these */
  def addFieldWithPresets(name: String, fieldType: CustomFieldType, isMultiple: Boolean, presets: String*): String = {
    val fields = testApp.service.customField
    val id = fields.add(name, fieldType, isMultiple = Some(isMultiple), hasPresets = true).persistedId
    presets.foreach(fields.addPreset(id, _))
    id
  }

  /** The Custom field's Presets, in their order */
  def getPresets(fieldId: String): List[Preset] = testApp.service.customField.openForEdit(fieldId).presets.map(_._1)

  /** The Custom field's form as it opens, with the state it was opened over */
  def openedForm(fieldId: String): (CustomFieldForm, String) = {
    val opened = testApp.service.customField.openForEdit(fieldId)
    val field = opened.field
    val rows = opened.presets.map((preset, _) => CustomFieldForm.Row(preset.value.plain, presetId = preset.id))
    (CustomFieldForm(field.name, field.color.map(_.dbValue), field.isMultiple, field.hasPresets, rows), opened.state)
  }

  /** Opens the Custom field's form and saves it with `change` made in it */
  def saveField(fieldId: String)(change: CustomFieldForm => CustomFieldForm): CustomField = {
    val (form, state) = openedForm(fieldId)
    testApp.service.customField.saveForm(fieldId, state, change(form))
  }

  /** Rewrites an asset's capture time (camera wall-clock) and import time (an instant) in each engine's storage form */
  def setAssetDates(assetId: String, taken: Option[LocalDateTime], imported: OffsetDateTime): Unit = {
    val takenValue: Any = testApp.dataSourceType match {
      case C.DbEngineName.SQLITE => taken.map(_.format(SqliteOverrides.DATETIME_FORMATTER)).orNull
      case _ => taken.orNull
    }

    testApp.txManager.withTransaction {
      new QueryRunner().update(
        RequestContext.getConn,
        "UPDATE asset SET original_created_at = ?, created_at = ?, original_created_at_source = ? WHERE id = ?",
        takenValue.asInstanceOf[Object],
        storedInstant(imported),
        taken.map(_ => "exif_original").orNull,
        assetId
      )
    }
  }

  /** Whether faces were looked for in the asset's file as it is now, whatever was found */
  def isFaceScanned(assetId: String): Boolean =
    testApp.txManager.asReadOnly {
      testApp.DAO.asset
        .manyBySqlQuery("SELECT id FROM asset WHERE id = ? AND is_face_scanned = TRUE", List(assetId))
        .nonEmpty
    }

  /**
   * Rewrites when an asset was last updated, in each engine's storage form. The table's trigger leaves the value, since it stamps
   * only a write of the columns it names.
   */
  def setAssetUpdatedAt(assetId: String, updated: OffsetDateTime): Unit =
    testApp.txManager.withTransaction {
      new QueryRunner().update(
        RequestContext.getConn,
        "UPDATE asset SET updated_at = ? WHERE id = ?",
        storedInstant(updated),
        assetId): Unit
    }

  /** An instant as a column of the engine stores it: UTC text on SQLite */
  private def storedInstant(instant: OffsetDateTime): Object = testApp.dataSourceType match {
    case C.DbEngineName.SQLITE =>
      instant.withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime.format(SqliteOverrides.DATETIME_FORMATTER)
    case C.DbEngineName.POSTGRES => instant
    case _ => throw new IllegalArgumentException("Unsupported data source type")
  }

  /** The context repository's Imports as the Import history lists them: the ones in progress first, then the newest first */
  def imports: List[Import] = testApp.service.imports.history(shown = Int.MaxValue).entries.map(_.anImport)

  /** The files of an Import of the context repository in path order, only those of `outcome` when given */
  def importFiles(importId: String, outcome: Option[ImportOutcome] = None): List[ImportFile] =
    testApp.service.imports.filesShown(importId, outcome, shown = Int.MaxValue).files

  /** The asset as its row has it, also while it is marked for purging, when no read by ID finds it; none once the row is gone */
  def storedAsset(assetId: String): Option[Asset] =
    testApp.service.asset.queryAll(new Query().add(FieldConst.ID -> assetId)).records.headOption

  /** The asset's rows in `asset_version`, by number */
  def storedVersions(assetId: String): List[AssetVersion] =
    testApp.txManager
      .asReadOnly(testApp.DAO.assetVersion.query(new Query().add(FieldConst.AssetVersion.ASSET_ID -> assetId)))
      .records
      .sortBy(_.version)

  /** Where the server's disk has the original that the context repository keeps of an asset; it need not exist */
  def storedFile(asset: Asset): Path = onDisk(storedOriginal(asset))

  /** [[storedFile]] of a version of the asset's images */
  def storedImage(assetId: String, image: AssetImage): Path = onDisk(storedName(image.kind, assetId, image.suffix))

  /** [[storedFile]] of the image of a Face */
  def storedFaceImage(faceId: String): Path = onDisk(storedName(C.DataStore.FACES, faceId, "-display.png"))

  def hasFaceImage(faceId: String): Boolean = Files.exists(storedFaceImage(faceId))

  /** [[storedName]] of the asset's original */
  def storedOriginal(asset: Asset): String =
    storedName(C.DataStore.FILES, asset.persistedId, keyed(asset) + TestContext.ORIGINAL_SUFFIXES(asset.assetType.mime))

  /** What the names of the files that the asset shows have after its ID: nothing for the imported file's */
  def keyed(asset: Asset): String = if (asset.fileKey.isEmpty) "" else s"-c${asset.fileKey}"

  /** What a file of the context repository is called in every kind of store */
  def storedName(kind: String, id: String, suffix: String = ""): String =
    s"${RequestContext.getRepository.persistedId}/$kind/${id.take(2)}/$id$suffix"

  private def onDisk(name: String): Path = Path.of(testApp.dataPath, C.DataStore.REPOSITORIES, name)

  /**
   * Every version of the asset's images that the store of the context repository has, and what a write has left: each as its kind
   * and what its name has after the asset's ID, such as `preview.webp`, or the `display-r2.webp` of a saved Edit from before
   * schema version 8
   */
  def storedImages(assetId: String): Set[String] =
    Set(C.DataStore.PREVIEW, C.DataStore.LARGE_PREVIEW, "display", C.DataStore.CAMERA).flatMap {
      kind => testApp.service.fileStore.namesOf(assetId, kind).map(name => kind + name.stripPrefix(assetId))
    }

  /** The checksum of the asset's original as the app reads it,wherever it is, or none while there is none to read */
  def originalChecksum(asset: Asset): Option[String] =
    try Some(testApp.service.asset.readOriginal(asset)(Sha256.hex(_)))
    catch { case _: IllegalOperationException => None }

  /** Puts a directory in the file's place, so that on every system it is there and cannot be read, whoever asks */
  def makeUnreadable(file: Path): Unit = {
    Files.delete(file)
    Files.createDirectory(file): Unit
  }

  /**
   * Runs `test` with a directory that is not empty in the place of each file, so that on every system it is there and cannot be
   * deleted, whoever asks. The files are then put back.
   */
  def whileUndeletable[A](files: Path*)(test: => A): A = {
    val contents = files.map(file => file -> Files.readAllBytes(file))
    files.foreach {
      file =>
        Files.delete(file)
        Files.createFile(Files.createDirectory(file).resolve("in the way"))
    }
    try test
    finally
      contents.foreach {
        (file, bytes) =>
          FileUtils.deleteDirectory(file.toFile)
          Files.write(file, bytes)
      }
  }

  /** Every file that the store has of the Faces of the context repository */
  def faceFiles: List[Path] = {
    val faces = onDisk(s"${RequestContext.getRepository.persistedId}/${C.DataStore.FACES}")
    if (!Files.exists(faces)) Nil
    else Using.resource(Files.walk(faces))(_.iterator.asScala.filter(Files.isRegularFile(_)).toList.sorted)
  }

  /** What a Watch folder of the context repository remembers of the files of its directory */
  def watchFolderMemory(watchFolderId: String): List[WatchFolderFile] =
    testApp.txManager.asReadOnly(testApp.DAO.watchFolderFile.memoryOf(watchFolderId).values.toList)

  /** What an External folder of the context repository remembers of the files of its directory, by path */
  def externalMemory(externalFolder: ExternalFolder): List[ExternalFile] =
    testApp.txManager.asReadOnly(testApp.DAO.externalFile.memoryOf(externalFolder.persistedId)).values.toList.sortBy(_.relPath)

  /**
   * Files of an External folder of the context repository, by their paths below its directory, as a scan of it offers them to the
   * import pipeline: each remembered as it is on the disk now and not read yet, and described where it is, as a file of one
   * Import, which is marked complete. All of it as the External folder's owner.
   */
  def offeredExternal(externalFolder: ExternalFolder, relPaths: String*): (Import, List[TDataAssetWithContext]) = {
    val owner = testApp.service.user.getById(externalFolder.accountId)
    val root = Path.of(externalFolder.path).toRealPath()
    PipelineUtils.withContext(PipelineContext(RequestContext.getRepository, Some(owner), Permissions.all)) {
      val opened = testApp.service.imports.openExternal(externalFolder.persistedId, expectedFiles = Some(relPaths.size))
      val elements = relPaths.toList.map {
        relPath =>
          val path = root.resolve(relPath)
          val attributes = Files.readAttributes(path, classOf[BasicFileAttributes])
          val found = Found(relPath, path, attributes.size, attributes.lastModifiedTime)
          rememberExternal(externalFolder, found)
          val described = testApp.service.externalFolder.describe(externalFolder, found)
          val file = testApp.service.imports.addFile(opened.persistedId, relPath, found.sizeBytes)
          val dataAsset = testApp.service.externalFolder.toImport(externalFolder, found, described, file.persistedId)
          (dataAsset, PipelineContext(RequestContext.getRepository, Some(owner), Permissions.all))
      }
      testApp.service.imports.close(opened.persistedId)
      (opened, elements)
    }
  }

  // A file found for the first time, or found changed: not read yet either way
  private def rememberExternal(externalFolder: ExternalFolder, found: Found): Unit = {
    val id = externalFolder.persistedId
    val dao = testApp.DAO.externalFile
    val file =
      ExternalFile(
        externalFolderId = id,
        relPath = found.relPath,
        sizeBytes = found.sizeBytes,
        modifiedAt = found.modifiedAt.toMillis)
    testApp.txManager.withTransaction {
      if (dao.memoryOf(id).contains(found.relPath)) dao.changed(id, Seq(file), Util.utcNow)
      else dao.addAll(Seq(file), Util.utcNow)
    }
  }

  /** Imports files of an External folder, as [[offeredExternal]] offers them; what the pipeline made of each, in their order */
  def importExternal(externalFolder: ExternalFolder, relPaths: String*): List[TAssetOrInvalid] =
    runImport(offeredExternal(externalFolder, relPaths*)._2)

  /** Imports a copy of the file, as [[addAsset]] does */
  def addImportAsset(importAsset: ImportAsset): Asset = addAsset(convImportAsset2dataAsset(importAsset))

  /** Imports a file with this name and content, as [[addAsset]] does */
  def addFile(fileName: String, content: Array[Byte]): Asset =
    addAsset(testApp.service.intake.fileToAsset(fileName, testApp.service.staging.stage(content)))

  /** Uploads a new version of the asset with this content, on top of its latest one; the asset as it is then */
  def addVersion(asset: Asset, content: Array[Byte], comment: Option[String] = None): Asset = {
    val seen = SeenVersion.of(testApp.service.asset.getById(asset.persistedId))
    testApp.service.version
      .addUpload(asset.persistedId, seen, testApp.service.staging.stage(content), comment)
  }

  /** Saves an Edit of the asset's latest version as a new one on top; the asset as it is then */
  def addEdit(asset: Asset, recipe: EditRecipe): Asset =
    testApp.service.version.addEdit(asset.persistedId, SeenVersion.of(storedAsset(asset.persistedId).get), recipe)

  /** The names of all files that the store has of the asset's versions: `files.nef`, `preview-c1a2b3.webp` */
  def storedFiles(assetId: String): Set[String] = {
    val originals = testApp.service.fileStore.namesOf(assetId, C.DataStore.FILES)
    originals.map(name => C.DataStore.FILES + name.stripPrefix(assetId)).toSet ++ storedImages(assetId)
  }

  /** Stages a copy of the file to import and describes it */
  def convImportAsset2dataAsset(importAsset: ImportAsset): AssetWithData =
    testApp.service.intake.fileToAsset(importAsset.fileName, testApp.service.staging.stageCopy(importAsset.path))

  /** Imports one staged asset under the context's Library, account and Permissions. A dropped one throws its cause. */
  def addAsset(dataAsset: AssetWithData): Asset = {
    val context =
      PipelineContext(RequestContext.getRepository, Some(RequestContext.getAccount), RequestContext.permissions.value)
    runImport(List((dataAsset, context))).head match {
      case Left(asset) => asset
      case Right(invalid) => throw invalid.cause.failure
    }
  }

  /** Runs elements through the import pipeline, apart from its queue; what it made of each, in their order */
  def runImport(elements: List[TDataAssetWithContext]): List[TAssetOrInvalid] =
    Await.result(testApp.service.importPipeline.run(Source(elements), AssetSeqOutputSink()), Duration.Inf).map(_._1).toList

  /**
   * Whether `service` is scanning the Watch folder or still has a file of it in the import pipeline, not yet settled. Both live
   * only in the service's memory, so they are read off its private fields, whatever Library the Watch folder is in.
   */
  def isWatchFolderWorking(watchFolderId: String, service: WatchFolderService = testApp.service.watchFolder): Boolean = {
    val scanning = fieldOf(classOf[WatchFolderService], service, "scanning").asInstanceOf[java.util.Set[String]]
    scanning.contains(watchFolderId) || filesInFlight(watchFolderId, service) > 0
  }

  /** How many files of the Watch folder `service` has in the import pipeline, or imported and about to be deleted */
  def filesInFlight(watchFolderId: String, service: WatchFolderService): Int =
    fieldOf(classOf[WatchFolderService], service, "inFlight").asInstanceOf[java.util.Map[String, AnyRef]].values.asScala.count {
      file =>
        val watchFolder = file.getClass.getDeclaredMethod("watchFolderId")
        watchFolder.setAccessible(true)
        watchFolder.invoke(file) == watchFolderId
    }

  /** [[isWatchFolderWorking]], of an External folder */
  def isExternalFolderWorking(
      externalFolderId: String,
      service: ExternalFolderService = testApp.service.externalFolder): Boolean = {
    val rounds = fieldOf(classOf[ExternalFolderService], service, "rounds").asInstanceOf[ScanRounds]
    rounds.scanning.contains(externalFolderId) ||
    externalInFlight(service).values.asScala.exists(_.externalFolderId == externalFolderId)
  }

  /**
   * The files of External folders that `service` has in a pipeline, not yet settled: by their Import file's ID where they are
   * imported, and by their asset's where that is refreshed
   */
  def externalInFlight(
      service: ExternalFolderService = testApp.service.externalFolder): java.util.Map[String, ImportOrigin.Source.External] =
    fieldOf(classOf[ExternalFolderService], service, "inFlight")
      .asInstanceOf[java.util.Map[String, ImportOrigin.Source.External]]

  // A private field of the service by its name in the source; the compiler prefixes the name of one a closure reads
  private def fieldOf[Service <: AnyRef](kind: Class[Service], service: Service, name: String): AnyRef = {
    val field = kind.getDeclaredFields.find(f => f.getName == name || f.getName.endsWith("$$" + name)).get
    field.setAccessible(true)
    field.get(service)
  }

  /**
   * Has every file of every Watch folder that is not read yet, or imported and to be deleted, remembered as first seen so `ago`.
   * By default that is as long as a file rests that is to be deleted beside an External folder, to the moment: the next scan may
   * read it, and a directory listed from now on is evidence for it, one listed before is not.
   */
  def letWatchedFilesRest(ago: java.time.Duration = java.time.Duration.ofSeconds(C.WatchFolder.REST_TO_DELETE_SECONDS)): Unit =
    stampUnread("watch_folder_file", "last_seen_at", OffsetDateTime.now(ZoneOffset.UTC).minus(ago))

  /**
   * Has `time` pass for every External folder: all that its scans have stamped is that much longer ago, the removal of each
   * Recoverable asset included, but not the entries of the history, which nothing can update. By default it is past the rest of a
   * file that was found new, changed or gone, so the next scan may read it or take it for gone. Where `time` is negative it is as
   * if the clock was set back by so much.
   */
  def letExternalFilesRest(time: java.time.Duration = java.time.Duration.ofMinutes(2)): Unit =
    testApp.txManager.withTransaction {
      val seconds = -time.toMillis / 1000.0
      def earlier(column: String): String = testApp.dataSourceType match {
        case C.DbEngineName.SQLITE =>
          s"$column = rtrim(rtrim(strftime('%Y-%m-%d %H:%M:%f', $column, '$seconds seconds'), '0'), '.')"
        case _ => s"$column = $column + INTERVAL '$seconds seconds'"
      }
      new QueryRunner()
        .update(RequestContext.getConn, s"UPDATE asset SET ${earlier("recycled_at")} WHERE is_recoverable = TRUE"): Unit
      for (
        (table, columns) <- List(
          "external_file" -> List("created_at", "found_at", "gone_at", "maybe_seen_at", "changed_at"),
          "external_folder" -> List("held_up_to"),
          "external_closed_directory" -> List("found_at"),
          "external_removal" -> List("removed_at", "lost_at")
        )
      ) new QueryRunner().update(RequestContext.getConn, s"UPDATE $table SET ${columns.map(earlier).mkString(", ")}"): Unit
    }

  /**
   * Remembers the files of an External folder that are in `directory` as ones on a volume of their own that is mounted there, as
   * its scans note it of one that is. A test that mounts none moves `directory` away to have the volume gone.
   */
  def noteVolume(externalFolder: ExternalFolder, directory: String): Unit =
    testApp.txManager.withTransaction {
      new QueryRunner().update(
        RequestContext.getConn,
        "UPDATE external_file SET volume = ? WHERE external_folder_id = ? AND rel_path LIKE ?",
        directory,
        externalFolder.persistedId,
        s"$directory/%"
      ): Unit
    }

  // The states of a Watch folder's file that a scan is to read, or to delete
  private def stampUnread(table: String, column: String, at: OffsetDateTime): Unit =
    testApp.txManager.withTransaction {
      new QueryRunner().update(
        RequestContext.getConn,
        s"UPDATE $table SET $column = ? WHERE state IN ('seen', 'imported')",
        storedInstant(at)): Unit
    }

  /** The type of an asset, so a persisted image fixture can stand for a Video without a file to decode */
  def setAssetType(assetId: String, assetType: AssetType): Unit = {
    testApp.txManager.withTransaction {
      new QueryRunner().update(
        RequestContext.getConn,
        "UPDATE asset SET media_type = ?, media_subtype = ?, mime_type = ? WHERE id = ?",
        assetType.mediaType,
        assetType.mediaSubtype,
        assetType.mime,
        assetId
      )
    }
  }

  /** Coordinates are parsed on import only, so a fixture writes them directly, as an import of a geotagged file would have */
  def setAssetCoordinates(assetId: String, latitude: Double, longitude: Double): Unit = {
    testApp.txManager.withTransaction {
      new QueryRunner().update(
        RequestContext.getConn,
        "UPDATE asset SET latitude = ?, longitude = ? WHERE id = ?",
        latitude.asInstanceOf[Object],
        longitude.asInstanceOf[Object],
        assetId
      )
    }
  }

  /** The Sequences `setAssetSequence` stamped, which a fixture persisted afterwards must not pair with */
  private val stampedSequences = mutable.Set.empty[String]

  /**
   * Puts assets still in triage in a Sequence, whatever their files look like. Stamp after persisting the fixtures: a later one
   * the import pairs with the Sequence fails
   */
  def setAssetSequence(assets: List[Asset], sequenceId: String): Unit = {
    stampedSequences += sequenceId
    testApp.txManager.withTransaction {
      testApp.DAO.asset.setSequence(assets.map(_.persistedId).toSet, sequenceId): Unit
    }
  }

  /** The metrics of an asset, or none, so a fixture decides what the measurement of its file would have found */
  def setAssetImageQuality(assetId: String, quality: Option[ImageQuality]): Unit = {
    testApp.txManager.withTransaction {
      new QueryRunner().update(
        RequestContext.getConn,
        "UPDATE asset SET sharpness = ?, luminance = ?, clipped_highlights = ?, crushed_shadows = ?, image_quality = ? " +
          "WHERE id = ?",
        quality.map(_.sharpness.asInstanceOf[Object]).orNull,
        quality.map(_.luminance.asInstanceOf[Object]).orNull,
        quality.map(_.clippedHighlights.asInstanceOf[Object]).orNull,
        quality.map(_.crushedShadows.asInstanceOf[Object]).orNull,
        quality.map(_.score.asInstanceOf[Object]).orNull,
        assetId
      )
    }
  }

  /** The Histogram of an asset, or none, as the measurement of its file would have stored it */
  def setAssetHistogram(assetId: String, histogram: Option[Histogram]): Unit = {
    testApp.txManager.withTransaction {
      new QueryRunner().update(
        RequestContext.getConn,
        "UPDATE asset SET histogram = ? WHERE id = ?",
        histogram.map(_.toBytes).orNull,
        assetId)
    }
  }

  /**
   * A Face of the person in the asset with a known embedding, for recognition tests; `withFiles` also writes its image to the
   * file store, as an import would
   */
  def addTestFace(
      person: Person,
      asset: Asset,
      features: Array[Float],
      isEnrolled: Boolean = true,
      sharpness: Option[Double] = None,
      detectionScore: Double = 0.9,
      quality: Double = 20.0,
      x1: Int = 1,
      frameTimeMs: Option[Long] = None,
      withFiles: Boolean = false): Face = {
    val face = testApp.service.person.addFace(
      Face(
        x1 = x1,
        y1 = 1,
        width = 10,
        height = 10,
        detectionScore = detectionScore,
        checksum = TestContext.randomChecksum,
        features = features,
        quality = quality,
        isEnrolled = isEnrolled,
        frameTimeMs = frameTimeMs,
        sharpness = sharpness
      ),
      asset,
      person
    )
    if (withFiles) testApp.service.fileStore.addFaces(List((face, generateRandomImagBytesBgr())))
    face
  }

  def addTestFacesAndAssets(people: List[Person], assetCount: Int): Unit =
    addFacesOnNewAssets(people, assetCount, isTriaged = false)

  private def addFacesOnNewAssets(people: List[Person], assetCount: Int, isTriaged: Boolean): Unit = {
    require(people.count(_.id.isEmpty) == 0, "Person must have an ID for a mock face to be added")

    for (idx <- 1 to assetCount) {
      val asset: Asset = persistAsset(isTriaged = isTriaged)

      people.foreach {
        person =>
          val face = Face(
            x1 = Random.nextInt(100) + 1,
            y1 = Random.nextInt(100) + 1,
            width = Random.nextInt(100) + 1,
            height = Random.nextInt(100) + 1,
            assetId = Some(asset.persistedId),
            personId = Some(person.persistedId),
            personLabel = Some(idx),
            detectionScore = Random.nextDouble(),
            features = Array.fill(FaceDetectionService.EMBEDDING_DIMENSIONS)(Random.nextFloat()),
            quality = 20.0,
            isEnrolled = true,
            checksum = TestContext.randomChecksum
          )

          val persistedFace = testApp.service.person.addFace(face, asset, person)
          testApp.service.fileStore.addFaces(List((persistedFace, generateRandomImagBytesBgr())))
      }
    }
  }

  def addTestFacesAndAssets(person: Person, assetCount: Int = 1, isTriaged: Boolean = false): Unit = {
    addFacesOnNewAssets(List(person), assetCount, isTriaged)
  }

  /** The entries of the context repository's Library history, in no order */
  def historyEntries: List[LibraryHistoryEntry] =
    testApp.txManager.asReadOnly(testApp.DAO.libraryHistory.query(new Query()).records)

  /**
   * Every row of every scoped table in the repository as text, read by hand-written SQL that no scoping touches: two equal reads
   * saw no row of the repository change in between
   */
  def rowsOf(repository: Repository): Map[String, List[String]] =
    testApp.txManager.asReadOnly {
      TestContext.SCOPED_TABLES.map {
        table =>
          val read = new QueryRunner()
            .query(
              RequestContext.getConn,
              s"SELECT * FROM $table WHERE repository_id = ?",
              new MapListHandler(),
              repository.persistedId)
            .asScala
            .toList
          table -> read.map(row => asText(row.asScala.toMap)).sorted
      }.toMap
    }

  private def asText(row: Map[String, AnyRef]): String =
    row.toList
      .sortBy(_._1)
      .map {
        case (column, bytes: Array[Byte]) => s"$column=${bytes.toSeq}"
        case (column, value) => s"$column=$value"
      }
      .mkString(", ")

  def user: User = {
    if (users.length > 1) {
      throw new RuntimeException("Cannot get a single user when there are multiple test context users")
    }
    users.head
  }

  def repository: Repository = {
    if (repositories.length > 1) {
      throw new RuntimeException("Cannot get a single repository when there are multiple test context repositories")
    }
    repositories.head
  }

}
