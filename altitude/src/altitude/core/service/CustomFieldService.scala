package altitude.core.service

import java.sql.SQLException
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import altitude.core.Api
import altitude.core.Const
import altitude.core.DuplicateException
import altitude.core.FieldConst
import altitude.core.IllegalOperationException
import altitude.core.Validators
import altitude.core.dao.CustomFieldDao
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.CustomField
import altitude.core.models.CustomFieldType
import altitude.core.models.FieldColor
import altitude.core.models.FieldValue
import altitude.core.models.Preset
import altitude.core.transactions.TransactionManager

/**
 * The Custom fields of the context Library, and their Presets. Every change of a field or of its Presets locks the field first,
 * so two changes of one field take turns.
 */
class CustomFieldService(txManager: TransactionManager, customFieldDao: CustomFieldDao):
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  /** `isMultiple` is the type's default where it is not given */
  def add(
      name: String,
      fieldType: CustomFieldType,
      color: Option[String] = None,
      isMultiple: Option[Boolean] = None,
      hasPresets: Boolean = false): CustomField =
    txManager.withTransaction {
      val field = CustomField(
        name = validName(name),
        fieldType = fieldType,
        color = color.map(validColor),
        isMultiple = isMultiple.getOrElse(fieldType.isMultipleByDefault),
        hasPresets = hasPresets
      )
      val added = refusingDuplicates(CustomFieldDao.NAME_KEY_INDEX)(customFieldDao.add(field))
      txManager.afterCommit(logger.info(s"Added Custom field [${added.persistedId}] of type ${fieldType.dbValue}"))
      added
    }

  def getAll: List[CustomField] =
    txManager.asReadOnly {
      customFieldDao.getAll
    }

  def rename(id: String, newName: String): CustomField =
    txManager.withTransaction {
      val renamed = found(id, customFieldDao.lockWithKey(id)).copy(name = validName(newName))
      logger.debug(s"Renaming Custom field [$id]")
      refusingDuplicates(CustomFieldDao.NAME_KEY_INDEX) {
        val data = Map(FieldConst.CustomField.NAME -> renamed.name, FieldConst.CustomField.NAME_KEY -> renamed.nameKey)
        customFieldDao.updateById(id, data): Unit
      }
      renamed
    }

  def recolor(id: String, color: Option[String]): CustomField =
    txManager.withTransaction {
      val recolored = locked(id).copy(color = color.map(validColor))
      logger.debug(s"Recoloring Custom field [$id]")
      customFieldDao.updateById(id, Map(FieldConst.CustomField.COLOR -> recolored.color.map(_.dbValue))): Unit
      recolored
    }

  def getPresets(fieldId: String): List[Preset] =
    txManager.asReadOnly {
      customFieldDao.getPresets(customFieldDao.getById(fieldId))
    }

  /** Reads the text as a value and adds it after the field's other Presets */
  def addPreset(fieldId: String, text: String): Preset =
    txManager.withTransaction {
      val field = locked(fieldId)
      if !field.hasPresets then throw IllegalOperationException("This Custom field does not use Presets")

      val value = FieldValue.read(field.fieldType, text)
      val preset = refusingDuplicates(CustomFieldDao.PRESET_KEY_INDEX)(customFieldDao.addPreset(field, value))
      txManager.afterCommit(logger.info(s"Added Preset [${preset.persistedId}] to Custom field [$fieldId]"))
      preset
    }

  /** The new value can be another spelling of the one that the Preset has */
  def changePreset(fieldId: String, presetId: String, text: String): Preset =
    txManager.withTransaction {
      val field = locked(fieldId)
      val value = FieldValue.read(field.fieldType, text)
      logger.debug(s"Changing Preset [$presetId] of Custom field [$fieldId]")
      refusingDuplicates(CustomFieldDao.PRESET_KEY_INDEX)(customFieldDao.setPresetValue(field, presetId, value))
        .getOrElse(throw BaseDao.notFound("custom_field_preset", presetId))
    }

  /** Puts the field's Presets in the order of the IDs, which has to name each of them once */
  def reorderPresets(fieldId: String, presetIds: Seq[String]): Unit =
    txManager.withTransaction {
      val current = customFieldDao.getPresets(locked(fieldId)).map(_.persistedId)
      if presetIds.sorted != current.sorted then
        throw IllegalOperationException("The order must name each Preset of the Custom field once")

      logger.debug(s"Reordering the ${current.size} Preset(s) of Custom field [$fieldId]")
      customFieldDao.setPresetOrder(fieldId, presetIds)
    }

  private def locked(id: String): CustomField = found(id, customFieldDao.lockById(id))

  private def found(id: String, field: Option[CustomField]): CustomField =
    field.getOrElse(throw BaseDao.notFound(customFieldDao.tableName, id))

  private def validName(name: String): String =
    Validators.validName(name.trim, Api.Field.CustomField.NAME, Api.Constraints.MAX_CUSTOM_FIELD_NAME_LENGTH)

  private def validColor(color: String): FieldColor =
    FieldColor
      .fromDbValue(color)
      .getOrElse(throw Validators.refusal(Api.Field.CustomField.COLOR, Const.Msg.Err.CHOICE_UNKNOWN))

  private def refusingDuplicates[T](index: BaseDao.UniqueIndex)(write: => T): T =
    try write
    catch case e: SQLException if BaseDao.violates(e, index) => throw DuplicateException()
