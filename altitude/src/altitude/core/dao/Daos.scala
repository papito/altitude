package altitude.core.dao

/** The DAOs of one database engine */
trait Daos:
  val systemMetadata: jdbc.SystemMetadataDao
  val backup: BackupDao
  val user: UserDao
  val repository: RepositoryDao
  val repositoryGrant: RepositoryGrantDao
  val accountSession: AccountSessionDao
  val auditEvent: AuditEventDao
  val asset: AssetDao
  val assetEdit: AssetEditDao
  val folder: FolderDao
  val album: AlbumDao
  val location: LocationDao
  val metadataField: UserMetadataFieldDao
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
  val setting: SettingDao
  val settingOverride: SettingOverrideDao
