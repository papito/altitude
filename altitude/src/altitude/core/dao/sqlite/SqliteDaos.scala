package altitude.core.dao.sqlite

import com.typesafe.config.Config

import altitude.core.dao

class SqliteDaos(config: Config) extends dao.Daos:
  val systemMetadata: dao.jdbc.SystemMetadataDao = new dao.jdbc.SystemMetadataDao(config) with SqliteOverrides
  val migrationStep: dao.MigrationStepDao = new dao.jdbc.MigrationStepDao(config) with SqliteOverrides
  val sqlDebug: dao.SqlDebugDao = new dao.jdbc.SqlDebugDao(config) with SqliteOverrides
  val backup: dao.BackupDao = new dao.jdbc.BackupDao(config) with SqliteOverrides
  val user: dao.UserDao = new dao.jdbc.UserDao(config) with SqliteOverrides
  val repository: dao.RepositoryDao = new dao.jdbc.RepositoryDao(config) with SqliteOverrides
  val repositoryGrant: dao.RepositoryGrantDao = new dao.jdbc.RepositoryGrantDao(config) with SqliteOverrides
  val accountSession: dao.AccountSessionDao = new dao.jdbc.AccountSessionDao(config) with SqliteOverrides
  val auditEvent: dao.AuditEventDao = new dao.jdbc.AuditEventDao(config) with SqliteOverrides
  val asset: dao.AssetDao = new dao.jdbc.AssetDao(config) with SqliteOverrides
  val assetVersion: dao.AssetVersionDao = new dao.jdbc.AssetVersionDao(config) with SqliteOverrides
  val nearDuplicate: dao.NearDuplicateDao = new dao.jdbc.NearDuplicateDao(config) with SqliteOverrides
  val folder: dao.FolderDao = new dao.jdbc.FolderDao(config) with SqliteOverrides
  val album: dao.AlbumDao = new dao.jdbc.AlbumDao(config) with SqliteOverrides
  val location: dao.LocationDao = new dao.jdbc.LocationDao(config) with SqliteOverrides
  val customField: dao.CustomFieldDao = new dao.jdbc.CustomFieldDao(config) with SqliteOverrides
  val customFieldValue: dao.CustomFieldValueDao = new dao.jdbc.CustomFieldValueDao(config) with SqliteOverrides
  val search: dao.SearchDao = new SearchDao(config)
  val person: dao.PersonDao = new dao.jdbc.PersonDao(config) with SqliteOverrides
  val face: dao.FaceDao = new FaceDao(config)
  val stats: dao.StatDao = new dao.jdbc.StatDao(config) with SqliteOverrides
  val imports: dao.ImportDao = new dao.jdbc.ImportDao(config) with SqliteOverrides
  val importFile: dao.ImportFileDao = new dao.jdbc.ImportFileDao(config) with SqliteOverrides
  val watchFolder: dao.WatchFolderDao = new dao.jdbc.WatchFolderDao(config) with SqliteOverrides
  val watchFolderFile: dao.WatchFolderFileDao = new dao.jdbc.WatchFolderFileDao(config) with SqliteOverrides
  val externalFolder: dao.ExternalFolderDao = new dao.jdbc.ExternalFolderDao(config) with SqliteOverrides
  val externalFile: dao.ExternalFileDao = new dao.jdbc.ExternalFileDao(config) with SqliteOverrides
  val externalHistory: dao.ExternalHistoryDao = new dao.jdbc.ExternalHistoryDao(config) with SqliteOverrides
  val libraryHistory: dao.LibraryHistoryDao = new dao.jdbc.LibraryHistoryDao(config) with SqliteOverrides
  val setting: dao.SettingDao = new dao.jdbc.SettingDao(config) with SqliteOverrides
  val settingOverride: dao.SettingOverrideDao = new dao.jdbc.SettingOverrideDao(config) with SqliteOverrides
