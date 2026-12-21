package altitude.core.dao.jdbc

import com.typesafe.config.Config
import scalasql.Sc
import scalasql.Table

import altitude.core.FieldConst
import altitude.core.RequestContext
import altitude.core.dao.sql.tables.SettingOverrideRow
import altitude.core.models.SettingOverride
import altitude.core.util.Query

abstract class SettingOverrideDao(override val config: Config)
  extends BaseDao[SettingOverride]
  with altitude.core.dao.SettingOverrideDao:

  final override val tableName = "setting_override"

  final override type Row[T[_]] = SettingOverrideRow[T]
  final override protected def table: Table[Row] = SettingOverrideRow

  override protected def toModel(row: SettingOverrideRow[Sc]): SettingOverride = SettingOverride(row.name, row.value)

  override protected def makeModel(rec: Map[String, AnyRef]): SettingOverride = SettingOverride(
    name = rec(FieldConst.Setting.NAME).asInstanceOf[String],
    value = rec(FieldConst.VALUE).asInstanceOf[String]
  )

  override def getAll: Map[String, String] =
    query(new Query()).records.map(o => o.name -> o.value).toMap

  override def setValues(values: Map[String, String]): Unit =
    val sql = s"""
        INSERT INTO $tableName (${FieldConst.REPO_ID}, ${FieldConst.Setting.NAME}, ${FieldConst.VALUE})
             VALUES (?, ?, ?)
        ON CONFLICT (${FieldConst.REPO_ID}, ${FieldConst.Setting.NAME})
        DO UPDATE SET ${FieldConst.VALUE} = excluded.${FieldConst.VALUE}
    """
    val repositoryId = RequestContext.getRepository.persistedId
    batchBySql(sql, values.toList.map((name, value) => List(repositoryId, name, value))): Unit

  override def deleteByNames(names: Set[String]): Unit =
    deleteByQuery(new Query().add(FieldConst.Setting.NAME -> Query.IN(names.toSet[Any]))): Unit
