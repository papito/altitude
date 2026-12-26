package altitude.core.service

import org.slf4j.Logger
import org.slf4j.LoggerFactory

import altitude.core.Api
import altitude.core.Const
import altitude.core.ForbiddenException
import altitude.core.IllegalOperationException
import altitude.core.RequestContext
import altitude.core.Validators
import altitude.core.dao.AssetDao
import altitude.core.dao.CustomFieldDao
import altitude.core.dao.CustomFieldValueDao
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.AssetField
import altitude.core.models.CustomField
import altitude.core.models.CustomFieldType
import altitude.core.models.CustomFieldValue
import altitude.core.models.FieldValue
import altitude.core.models.FieldValues
import altitude.core.models.Permission
import altitude.core.transactions.TransactionManager

/**
 * The values that the assets of the context Library have in its Custom fields. A change takes any set of assets, is made whole or
 * not at all, and answers how many it changed. It writes the live ones, with those that their Stacks hide. One in the Trash is
 * left as it is, and an ID that is no asset's fails the change as not found. A change of one asset alone (`addToOne`,
 * `removeFromOne`, `clearOne`) leaves those that its Stack hides as they are, and is refused for an asset in the Trash.
 */
class CustomFieldValueService(
    txManager: TransactionManager,
    assetDao: AssetDao,
    assetService: AssetService,
    customFieldService: CustomFieldService,
    customFieldDao: CustomFieldDao,
    valueDao: CustomFieldValueDao,
    searchService: SearchService):
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  // More would not fit in one row of the Detail panel
  private val MAX_PRESET_BUTTONS = 5

  /**
   * What each of the assets has, by field in the order of the fields' names. The values of a field are in the order of its
   * Presets, or in natural order. An asset with no value has no entry.
   */
  def getValues(assetIds: Set[String]): Map[String, List[FieldValues]] =
    txManager.asReadOnly {
      val fields = customFieldDao.getAll
      valueDao
        .getOf(assetIds)
        .groupBy(_.assetId)
        .view
        .mapValues {
          ofAsset =>
            val byField = ofAsset.groupBy(_.fieldId)
            fields.flatMap(field => byField.get(field.persistedId).map(values => FieldValues(field, inOrder(field, values))))
        }
        .toMap
    }

  /**
   * Every field in the order of the fields' names, with the values that the asset has in it, ordered as in [[getValues]]. Yes and
   * No are the buttons of a boolean field, and so are the Presets of a number field that takes one value, if they are few.
   */
  def getFieldsOf(assetId: String): List[AssetField] =
    txManager.asReadOnly {
      val byField = valueDao.getOf(Set(assetId)).groupBy(_.fieldId)
      customFieldDao.getAll.map {
        field =>
          val values = inOrder(field, byField.getOrElse(field.persistedId, Nil))
          AssetField(field, values.map(_.value), buttonsOf(field))
      }
    }

  /**
   * Reads each text as a value and gives it to the assets: beside the values that they have, or, in a field of one value, in
   * place of the old one. An asset that has the value, even in another spelling, keeps it as it is. A field that uses Presets
   * takes no other value, unless `addsPresets`: each new value then becomes the field's last Preset, which needs Manage metadata.
   */
  def add(assetIds: Set[String], fieldId: String, texts: Seq[String], addsPresets: Boolean = false): Int =
    txManager.withTransaction {
      addTo(lockStacks(assetIds), fieldId, texts, addsPresets)
    }

  /** [[add]] of one value to one asset alone, which never makes a Preset */
  def addToOne(assetId: String, fieldId: String, text: String): Int =
    txManager.withTransaction {
      addTo(lockOne(assetId), fieldId, Seq(text), addsPresets = false)
    }

  /** Reads the text as a value and removes it from the assets that have it, even in another spelling */
  def remove(assetIds: Set[String], fieldId: String, text: String): Int =
    txManager.withTransaction {
      removeFrom(lockStacks(assetIds), fieldId, text)
    }

  /** [[remove]] from one asset alone */
  def removeFromOne(assetId: String, fieldId: String, text: String): Int =
    txManager.withTransaction {
      removeFrom(lockOne(assetId), fieldId, text)
    }

  /** Takes all the values that the assets have in the field */
  def clear(assetIds: Set[String], fieldId: String): Int =
    txManager.withTransaction {
      clearOf(lockStacks(assetIds), fieldId)
    }

  /** [[clear]] of one asset alone */
  def clearOne(assetId: String, fieldId: String): Int =
    txManager.withTransaction {
      clearOf(lockOne(assetId), fieldId)
    }

  // `lockAssets` is by name, so that a bad value is refused before any row is locked

  private def addTo(lockAssets: => Set[String], fieldId: String, texts: Seq[String], addsPresets: Boolean): Int =
    val fieldType = typeOf(fieldId)
    // Two spellings of one value are one. A text has no key
    val values = texts.map(FieldValue.read(fieldType, _)).distinctBy(value => value.key.getOrElse(value.plain))
    val (live, field) = locked(lockAssets, fieldId, addsPresets)
    if values.size > 1 && !field.isMultiple then throw IllegalOperationException("This Custom field takes only one value")

    val known = presetIdsOf(field)
    val unknown = if field.hasPresets then values.filterNot(value => known.contains(value.key)) else Nil
    if unknown.nonEmpty then requireNewPresets(addsPresets)
    // No Preset is made for a value that no asset gets
    val added = if live.isEmpty then Nil else unknown.map(value => customFieldService.addPreset(fieldId, value.plain))
    val presetIds = known ++ added.map(preset => preset.value.key -> preset.persistedId)

    val changed = values.flatMap {
      value =>
        val presetId = presetIds.get(value.key)
        val replaced = if field.isMultiple then Set.empty else valueDao.removeOthers(live, fieldId, value, presetId)
        replaced ++ valueDao.add(live, fieldId, value, presetId)
    }.toSet
    recorded("Added", changed, field)

  private def removeFrom(lockAssets: => Set[String], fieldId: String, text: String): Int =
    val value = FieldValue.read(typeOf(fieldId), text)
    val (live, field) = locked(lockAssets, fieldId)
    recorded("Removed", valueDao.remove(live, fieldId, value, presetIdsOf(field).get(value.key)), field)

  private def clearOf(lockAssets: => Set[String], fieldId: String): Int =
    val (live, field) = locked(lockAssets, fieldId)
    recorded("Cleared", valueDao.clear(live, fieldId), field)

  private def requireNewPresets(addsPresets: Boolean): Unit =
    if !addsPresets then throw Validators.refusal(Api.Field.CustomField.VALUE, Const.Msg.Err.CHOICE_UNKNOWN)
    if !RequestContext.holds(Permission.ManageMetadata) then
      throw ForbiddenException(Const.Msg.Err.FORBIDDEN_PERMISSION.format(Permission.ManageMetadata.label))

  private def buttonsOf(field: CustomField): List[FieldValue] =
    field.fieldType match
      case CustomFieldType.Boolean => List(FieldValue.Boolean(true), FieldValue.Boolean(false))
      case CustomFieldType.Number if field.hasPresets && !field.isMultiple =>
        val presets = customFieldDao.getPresets(field).map(_.value)
        if presets.size <= MAX_PRESET_BUTTONS then presets else Nil
      case _ => Nil

  private def inOrder(field: CustomField, values: List[CustomFieldValue]): List[CustomFieldValue] =
    if field.hasPresets then values else values.sortBy(_.value)

  // Read with no lock, as a field's type never changes
  private def typeOf(fieldId: String): CustomFieldType = customFieldDao.getById(fieldId).fieldType

  /** The live assets among the IDs with those they hide, locked */
  private def lockStacks(assetIds: Set[String]): Set[String] =
    val live = assetService.lockLiveStacks(assetIds).map(_.persistedId).toSet
    assetService.requireAssets(assetIds -- live)
    live

  /** The asset alone, locked, without those it hides */
  private def lockOne(assetId: String): Set[String] =
    val asset = assetDao.lockCompleted(Set(assetId)).headOption.getOrElse(throw BaseDao.notFound(assetDao.tableName, assetId))
    if asset.isRecycled then throw IllegalOperationException(Const.Msg.Err.FIELDS_OF_RECYCLED_ASSET)
    Set(assetId)

  /** The assets that `lockAssets` locks, and then the field, as it is until the transaction ends */
  private def locked(lockAssets: => Set[String], fieldId: String, addsPresets: Boolean = false): (Set[String], CustomField) =
    val live = lockAssets
    // Under a share lock two adds of one new value would both find no Preset, and the second would fail as a duplicate
    val field = if addsPresets then customFieldDao.lockById(fieldId) else customFieldDao.shareLock(fieldId)
    (live, field.getOrElse(throw BaseDao.notFound(customFieldDao.tableName, fieldId)))

  /** The IDs of the field's Presets by the keys of their values; none for a field that does not use Presets */
  private def presetIdsOf(field: CustomField): Map[Option[String], String] =
    if field.hasPresets then customFieldDao.getPresets(field).map(preset => preset.value.key -> preset.persistedId).toMap
    else Map.empty

  /** Stamps the Date Updated of the assets that changed, writes their Search documents, and answers how many they are */
  private def recorded(what: String, changed: Set[String], field: CustomField): Int =
    assetDao.stampUpdated(changed)
    if field.isInSearchDocuments then searchService.indexAssets(changed)
    txManager.afterCommit(logger.info(s"$what values of ${changed.size} asset(s) in Custom field [${field.persistedId}]"))
    changed.size
