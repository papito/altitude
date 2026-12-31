package altitude.core.dao.postgres

import com.typesafe.config.Config

import altitude.core.dao

class PostgresDaos(config: Config) extends dao.Daos:
  val systemMetadata: dao.jdbc.SystemMetadataDao = new dao.jdbc.SystemMetadataDao(config) with PostgresOverrides
  val migrationStep: dao.MigrationStepDao = new dao.jdbc.MigrationStepDao(config) with PostgresOverrides
  val sqlDebug: dao.SqlDebugDao = new dao.jdbc.SqlDebugDao(config) with PostgresOverrides
  val backup: dao.BackupDao = new dao.jdbc.BackupDao(config) with PostgresOverrides
  val user: dao.UserDao = new dao.jdbc.UserDao(config) with PostgresOverrides
  val repository: dao.RepositoryDao = new RepositoryDao(config)
  val repositoryGrant: dao.RepositoryGrantDao = new dao.jdbc.RepositoryGrantDao(config) with PostgresOverrides
  val accountSession: dao.AccountSessionDao = new dao.jdbc.AccountSessionDao(config) with PostgresOverrides
  val auditEvent: dao.AuditEventDao = new dao.jdbc.AuditEventDao(config) with PostgresOverrides
  val asset: dao.AssetDao = new dao.jdbc.AssetDao(config) with PostgresOverrides
  val assetVersion: dao.AssetVersionDao = new dao.jdbc.AssetVersionDao(config) with PostgresOverrides
  val nearDuplicate: dao.NearDuplicateDao = new dao.jdbc.NearDuplicateDao(config) with PostgresOverrides
  val folder: dao.FolderDao = new dao.jdbc.FolderDao(config) with PostgresOverrides
  val album: dao.AlbumDao = new dao.jdbc.AlbumDao(config) with PostgresOverrides
  val location: dao.LocationDao = new dao.jdbc.LocationDao(config) with PostgresOverrides
  val customField: dao.CustomFieldDao = new dao.jdbc.CustomFieldDao(config) with PostgresOverrides
  val customFieldValue: dao.CustomFieldValueDao = new dao.jdbc.CustomFieldValueDao(config) with PostgresOverrides
  val search: dao.SearchDao = new SearchDao(config)
  val person: dao.PersonDao = new dao.jdbc.PersonDao(config) with PostgresOverrides
  val face: dao.FaceDao = new FaceDao(config)
  val stats: dao.StatDao = new dao.jdbc.StatDao(config) with PostgresOverrides
  val imports: dao.ImportDao = new dao.jdbc.ImportDao(config) with PostgresOverrides
  val importFile: dao.ImportFileDao = new dao.jdbc.ImportFileDao(config) with PostgresOverrides
  val watchFolder: dao.WatchFolderDao = new dao.jdbc.WatchFolderDao(config) with PostgresOverrides
  val watchFolderFile: dao.WatchFolderFileDao = new dao.jdbc.WatchFolderFileDao(config) with PostgresOverrides
  val externalFolder: dao.ExternalFolderDao = new dao.jdbc.ExternalFolderDao(config) with PostgresOverrides
  val externalFile: dao.ExternalFileDao = new dao.jdbc.ExternalFileDao(config) with PostgresOverrides
  val externalHistory: dao.ExternalHistoryDao = new dao.jdbc.ExternalHistoryDao(config) with PostgresOverrides
  val libraryHistory: dao.LibraryHistoryDao = new dao.jdbc.LibraryHistoryDao(config) with PostgresOverrides
  val setting: dao.SettingDao = new dao.jdbc.SettingDao(config) with PostgresOverrides
  val settingOverride: dao.SettingOverrideDao = new dao.jdbc.SettingOverrideDao(config) with PostgresOverrides
