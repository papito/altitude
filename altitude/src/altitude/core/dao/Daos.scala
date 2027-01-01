package altitude.core.dao

import com.typesafe.config.Config

import altitude.core.Const

object Daos:
  def apply(config: Config): Daos = config.getString(Const.Conf.DB_ENGINE) match
    case Const.DbEngineName.POSTGRES => postgres.PostgresDaos(config)
    case Const.DbEngineName.SQLITE => sqlite.SqliteDaos(config)
    case other => throw IllegalArgumentException(s"Unknown datasource [$other]")

trait Daos:
  val systemMetadata: jdbc.SystemMetadataDao
  val migrationStep: MigrationStepDao
  val sqlDebug: SqlDebugDao
  val backup: BackupDao
  val user: UserDao
  val repository: RepositoryDao
  val repositoryGrant: RepositoryGrantDao
  val accountSession: AccountSessionDao
  val auditEvent: AuditEventDao
  val asset: AssetDao
  val assetVersion: AssetVersionDao
  val nearDuplicate: NearDuplicateDao
  val folder: FolderDao
  val album: AlbumDao
  val location: LocationDao
  val customField: CustomFieldDao
  val customFieldValue: CustomFieldValueDao
  val search: SearchDao
  val person: PersonDao
  val face: FaceDao
  val stats: StatDao
  val imports: ImportDao
  val importFile: ImportFileDao
  val watchFolder: WatchFolderDao
  val watchFolderFile: WatchFolderFileDao
  val externalFolder: ExternalFolderDao
  val externalFile: ExternalFileDao
  val externalHistory: ExternalHistoryDao
  val libraryHistory: LibraryHistoryDao
  val setting: SettingDao
  val settingOverride: SettingOverrideDao
