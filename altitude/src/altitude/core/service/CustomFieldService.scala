package altitude.core.service

import java.nio.charset.StandardCharsets
import java.sql.SQLException
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import altitude.core.Api
import altitude.core.Const
import altitude.core.DuplicateException
import altitude.core.FieldAssetsChangedException
import altitude.core.FieldConst
import altitude.core.FieldLossException
import altitude.core.IllegalOperationException
import altitude.core.NotFoundException
import altitude.core.UnusedPresetsChangedException
import altitude.core.ValidationException
import altitude.core.Validators
import altitude.core.dao.AssetDao
import altitude.core.dao.CustomFieldDao
import altitude.core.dao.CustomFieldValueDao
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.CustomField
import altitude.core.models.CustomFieldForm
import altitude.core.models.CustomFieldType
import altitude.core.models.FieldColor
import altitude.core.models.FieldValue
import altitude.core.models.Preset
import altitude.core.transactions.TransactionManager
import altitude.core.util.SearchText
import altitude.core.util.Sha256
import altitude.core.util.Util

object CustomFieldService:

  final case class FieldOverview(field: CustomField, presets: List[Preset], assetCount: Int)

  /**
   * A field as its form opens, each Preset with how many assets have it (`countAssets`), and the state that the save has to send
   * back
   */
  final case class EditForm(field: CustomField, presets: List[(Preset, Int)], state: String)

/**
 * The Custom fields of the context Library, and their Presets. Every change of a field or of its Presets locks the field, so two
 * changes of one field take turns. One that writes the values that assets have in it locks those assets before the field, and
 * writes their Search documents where these hold the values.
 */
class CustomFieldService(
    txManager: TransactionManager,
    assetDao: AssetDao,
    customFieldDao: CustomFieldDao,
    valueDao: CustomFieldValueDao,
    searchService: SearchService):
  import CustomFieldService.*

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

  /** Every field with its Presets and how many assets have a value in it, as [[countAssets]] counts them */
  def getOverview: List[FieldOverview] =
    txManager.asReadOnly {
      val fields = customFieldDao.getAll
      val presets = customFieldDao.getPresetsOf(fields)
      val counts = valueDao.countAssetsByField
      fields.map(field => FieldOverview(field, presets(field.persistedId), counts.getOrElse(field.persistedId, 0)))
    }

  def addForm(fieldType: CustomFieldType, form: CustomFieldForm): CustomField =
    txManager.withTransaction {
      val parts = readForm(fieldType, form)
      val added = add(parts.name, fieldType, form.color, Some(form.isMultiple), form.hasPresets)
      customFieldDao.addPresets(added.persistedId, parts.values.toList.sortBy(_._1).map(_._2))
      added
    }

  def openForEdit(id: String): EditForm =
    txManager.asReadOnly {
      val field = customFieldDao.getById(id)
      val presets = customFieldDao.getPresets(field)
      val counts = valueDao.countAssetsByPreset(id)
      EditForm(field, presets.map(preset => preset -> counts.getOrElse(preset.persistedId, 0)), stateOf(field, presets))
    }

  /**
   * Saves the whole form of a field, or changes nothing. It is refused if the field or its Presets have changed since
   * `openedState` ([[EditForm]]), and if it would lose something that the form does not confirm ([[FieldLossException]]). A
   * Preset that the form does not list stays, after the others, unless a new row equals it. As Presets are turned on, that is a
   * value that an asset got since the form showed the ones in use, or each of them if it only counted them.
   */
  def saveForm(id: String, openedState: String, form: CustomFieldForm): CustomField =
    txManager.withTransaction {
      val opened = customFieldDao.getById(id)
      requireOpened(opened, openedState)
      val parts = readForm(opened.fieldType, form)
      val isSwitched = opened.hasPresets != form.hasPresets
      val rows = if form.hasPresets then form.presets else Nil
      val deleted = rows.filter(_.isDeleted).flatMap(_.presetId).toSet

      val (field, assetIds) = lockedWithAssets(id, Option.unless(isSwitched)(deleted))
      requireOpened(field, openedState)
      val saved = field.copy(
        name = parts.name,
        color = parts.color,
        isMultiple = form.isMultiple,
        hasPresets = form.hasPresets
      )
      refusingDuplicates(CustomFieldDao.NAME_KEY_INDEX) {
        val F = FieldConst.CustomField
        val data = Map(
          F.NAME -> saved.name,
          F.NAME_KEY -> saved.nameKey,
          F.COLOR -> saved.color.map(_.dbValue),
          F.IS_MULTIPLE -> saved.isMultiple,
          F.HAS_PRESETS -> saved.hasPresets
        )
        customFieldDao.updateById(id, data): Unit
      }

      if isSwitched then
        if saved.hasPresets then valuesToPresets(field): Unit
        else
          val unused = countUnused(field, assetIds)
          if unused > 0 && unused != form.confirmedUnused then throw FieldLossException(Map.empty, unused)
          presetsToValues(id): Unit
      if saved.hasPresets then writePresets(field, rows, parts.values)
      if field.isMultiple && !saved.isMultiple then
        whyNotOneValue(id).foreach(why => throw Validators.refusal(Api.Field.CustomField.IS_MULTIPLE, why))
      if isSwitched && field.fieldType.isSearched then searchService.indexAssets(assetIds)

      txManager.afterCommit(
        logger.info(
          s"Saved the form of Custom field [$id]: ${rows.count(!_.isDeleted)} Preset(s) listed, ${deleted.size} deleted" +
            (if isSwitched then s", Presets turned ${if saved.hasPresets then "on" else "off"}" else "")))
      saved
    }

  def rename(id: String, newName: String): CustomField =
    txManager.withTransaction {
      val renamed = lockedWithKey(id).copy(name = validName(newName))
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

  /**
   * The first `Const.Search.MAX_FILTER_OPTIONS` values to pick from in the field that match the typed text: its Presets in their
   * order or, in a keyword field without Presets, the values that assets have, in natural order. A field of another type without
   * Presets has none. A value matches if it starts with the text or, unless it is a number, as a name matches a Search text.
   */
  def getOptions(fieldId: String, typed: String): List[FieldValue] =
    txManager.asReadOnly {
      val field = customFieldDao.getById(fieldId)
      val values =
        if field.hasPresets then customFieldDao.getPresets(field).map(_.value)
        else if field.fieldType == CustomFieldType.Keyword then
          commonestSpellings(valueDao.getSpellings(field, withPurged = false))
        else Nil
      val start = Util.withoutBlanksAround(typed)
      // A Search text would read the minus of a number as an exclusion
      val expression = if field.fieldType == CustomFieldType.Number then None else SearchText.parse(typed)
      values
        .filter(value => value.plain.startsWith(start) || expression.exists(_.isIn(value.shown)))
        .take(Const.Search.MAX_FILTER_OPTIONS)
    }

  /**
   * The values that would become the field's Presets if Presets were turned on, in the order they would have ([[turnPresetsOn]]).
   * None for a field that has Presets on.
   */
  def getValuesInUse(fieldId: String): List[FieldValue] =
    txManager.asReadOnly {
      commonestSpellings(valueDao.getSpellings(customFieldDao.getById(fieldId), withPurged = true))
    }

  /** Reads the text as a value and adds it after the field's other Presets */
  def addPreset(fieldId: String, text: String): Preset =
    txManager.withTransaction {
      val field = locked(fieldId)
      requirePresets(field)
      val value = FieldValue.read(field.fieldType, text)
      val preset = refusingDuplicates(CustomFieldDao.PRESET_KEY_INDEX)(customFieldDao.addPreset(field, value))
      txManager.afterCommit(logger.info(s"Added Preset [${preset.persistedId}] to Custom field [$fieldId]"))
      preset
    }

  /** The new value can be another spelling of the one that the Preset has */
  def changePreset(fieldId: String, presetId: String, text: String): Preset =
    txManager.withTransaction {
      val field = locked(fieldId)
      requirePresets(field)
      val value = FieldValue.read(field.fieldType, text)
      logger.debug(s"Changing Preset [$presetId] of Custom field [$fieldId]")
      refusingDuplicates(CustomFieldDao.PRESET_KEY_INDEX)(customFieldDao.setPresetValue(field, presetId, value))
        .getOrElse(throw presetNotFound(presetId))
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

  /**
   * How many assets have a value in the field, or have the Preset. A delete of either takes it from them, and has to be given
   * this number as confirmed. Assets in the Trash and Recoverable assets count, as they would come back without it. Those waiting
   * to be purged do not.
   */
  def countAssets(fieldId: String, presetId: Option[String] = None): Int =
    txManager.asReadOnly {
      val field = customFieldDao.getById(fieldId)
      presetId.foreach(requirePreset(field, _))
      countOf(valueDao.getAssetIds(fieldId, presetId.map(Set(_))))
    }

  /**
   * Deletes the field with its Presets and every value in it, which nothing brings back. `confirmed` is the number of assets that
   * the caller was shown ([[countAssets]]). If it is no longer right, the delete is refused ([[FieldAssetsChangedException]]).
   */
  def delete(id: String, confirmed: Int): Unit =
    txManager.withTransaction {
      val (field, assetIds) = lockedWithAssets(id)
      requireConfirmed(id, assetIds, confirmed)
      customFieldDao.deleteById(id): Unit
      if field.isInSearchDocuments then searchService.indexAssets(assetIds)
      txManager.afterCommit(logger.info(s"Deleted Custom field [$id], in which $confirmed asset(s) had a value"))
    }

  /** Deletes the Preset and takes it from every asset that has it, confirmed as a [[delete]] of the field is */
  def deletePreset(fieldId: String, presetId: String, confirmed: Int): Unit =
    txManager.withTransaction {
      val (field, assetIds) = lockedWithAssets(fieldId, Some(Set(presetId)))
      requirePreset(field, presetId)
      requireConfirmed(fieldId, assetIds, confirmed)
      customFieldDao.deletePreset(fieldId, presetId)
      txManager.afterCommit(logger.info(s"Deleted Preset [$presetId] of Custom field [$fieldId], which $confirmed asset(s) had"))
    }

  /**
   * Makes the field take only Presets. The values that assets have in it become its Presets, in natural order, so no asset loses
   * a value. Values that are the same become one Preset, spelled as most assets have it. Among spellings that equally many assets
   * have, the first in natural order is kept.
   */
  def turnPresetsOn(id: String): CustomField =
    txManager.withTransaction {
      val (field, assetIds) = lockedWithAssets(id)
      if field.hasPresets then field
      else
        val changed = field.copy(hasPresets = true)
        customFieldDao.updateById(id, Map(FieldConst.CustomField.HAS_PRESETS -> true)): Unit
        val made = valuesToPresets(field)
        if field.isInSearchDocuments then searchService.indexAssets(assetIds)
        txManager.afterCommit(
          logger.info(s"Turned Presets on for Custom field [$id]: made $made from the values of ${assetIds.size} asset(s)"))
        changed
    }

  /**
   * The number of the field's Presets that no asset has. They are lost once Presets are turned off. An asset that waits to be
   * purged does not count as having one, as in [[countAssets]].
   */
  def countUnusedPresets(fieldId: String): Int =
    txManager.asReadOnly {
      countUnused(customFieldDao.getById(fieldId), valueDao.getAssetIds(fieldId, None))
    }

  /**
   * Lets the field take any value again. Each asset keeps its values as its own, and the field's Presets are deleted. `confirmed`
   * is the number of Presets that the caller was shown as lost ([[countUnusedPresets]]). If it is no longer right, the change is
   * refused ([[UnusedPresetsChangedException]]).
   */
  def turnPresetsOff(id: String, confirmed: Int): CustomField =
    txManager.withTransaction {
      val (field, assetIds) = lockedWithAssets(id)
      if !field.hasPresets then field
      else
        requireConfirmedUnused(field, assetIds, confirmed)
        val changed = field.copy(hasPresets = false)
        customFieldDao.updateById(id, Map(FieldConst.CustomField.HAS_PRESETS -> false)): Unit
        val deleted = presetsToValues(id)
        if changed.isInSearchDocuments then searchService.indexAssets(assetIds)
        txManager.afterCommit(
          logger.info(
            s"Turned Presets off for Custom field [$id]: deleted all $deleted, $confirmed of them unused, and kept the " +
              s"values of ${assetIds.size} asset(s)"))
        changed
    }

  /**
   * Sets whether an asset can have several values in the field. A change back to one is refused while an asset has several. The
   * refusal gives the number of assets that do, and leaves out the same ones as [[countAssets]].
   */
  def setMultiple(id: String, isMultiple: Boolean): CustomField =
    txManager.withTransaction {
      // A change to one value keeps every add out from its count to its commit. It writes no value, so it locks no asset
      val field = if isMultiple then locked(id) else lockedWithKey(id)
      if field.isMultiple == isMultiple then field
      else
        val changed = field.copy(isMultiple = isMultiple)
        if !isMultiple then whyNotOneValue(id).foreach(why => throw IllegalOperationException(why))
        customFieldDao.updateById(id, Map(FieldConst.CustomField.IS_MULTIPLE -> isMultiple)): Unit
        val takes = if isMultiple then "several values" else "one value"
        txManager.afterCommit(logger.info(s"Custom field [$id] now takes $takes"))
        changed
    }

  /** The texts of a form, read. `values` has each Preset that the form does not delete, by its place in the form. */
  private case class FormParts(name: String, color: Option[FieldColor], values: Map[Int, FieldValue])

  /** Reads the texts of a form, or refuses it with the reason at each part that is wrong */
  private def readForm(fieldType: CustomFieldType, form: CustomFieldForm): FormParts =
    val refused = ValidationException()
    def read[T](part: String, reading: => T): Option[T] =
      try Some(reading)
      catch
        case e: ValidationException =>
          refused.errors += part -> e.message
          None

    val name = read(Api.Field.CustomField.NAME, validName(form.name))
    val color = read(Api.Field.CustomField.COLOR, form.color.map(validColor))
    val rows = if form.hasPresets then form.presets.zipWithIndex else Nil
    val values = rows.collect {
      case (row, place) if !row.isDeleted =>
        read(Api.Field.CustomField.presetAt(place), FieldValue.read(fieldType, row.text)).map(place -> _)
    }.flatten
    refused.errors ++= repeatsIn(values)
    refused.trigger()
    FormParts(name.get, color.get, values.toMap)

  /** An error for each of the form's Presets that repeats an earlier one, or whose key is in `taken` */
  private def repeatsIn(values: Seq[(Int, FieldValue)], taken: Set[Option[String]] = Set.empty): Map[String, String] =
    val repeated = values.groupBy((_, value) => value.key).toList.flatMap {
      (key, equal) => equal.map(_._1).sorted.drop(if taken.contains(key) then 0 else 1)
    }
    repeated.map(Api.Field.CustomField.presetAt(_) -> Const.Msg.Err.PRESET_REPEATED).toMap

  /**
   * Makes the field's Presets those that the form lists, in its order, then any that it does not list. `values` has those that it
   * keeps or adds, by place.
   */
  private def writePresets(field: CustomField, rows: List[CustomFieldForm.Row], values: Map[Int, FieldValue]): Unit =
    val fieldId = field.persistedId
    val presets = customFieldDao.getPresets(field)
    val byId = presets.map(preset => preset.persistedId -> preset).toMap
    val byKey = presets.map(preset => preset.value.key -> preset).toMap
    val named: Map[Int, Preset] = rows.zipWithIndex.flatMap {
      (row, place) =>
        val stored = row.presetId.map(id => byId.getOrElse(id, throw presetNotFound(id)))
        val made = row.valueInUse.flatMap(text => byKey.get(FieldValue.read(field.fieldType, text).key))
        stored.orElse(made).map(place -> _)
    }.toMap
    // An asset can have got the value of a new row since the form was opened: the row is then that Preset
    val unnamed = presets.filterNot(named.values.toSet).map(preset => preset.value.key -> preset).toMap
    val listed = named ++ values.flatMap {
      (place, value) => Option.unless(named.contains(place))(value.key).flatMap(unnamed.get).map(place -> _)
    }
    val (kept, deleted) = listed.partition((place, _) => values.contains(place))
    requireConfirmedLoss(fieldId, rows, deleted)
    val unlisted = presets.filterNot(listed.values.toSet)
    val refused = ValidationException()
    refused.errors ++= repeatsIn(values.toSeq, taken = unlisted.map(_.value.key).toSet)
    refused.trigger()

    deleted.values.foreach(preset => customFieldDao.deletePreset(fieldId, preset.persistedId))
    val changed = kept.filter((place, preset) => values(place) != preset.value)
    // Two Presets can swap values, and one can take a value that another gives up
    customFieldDao.freePresetKeys(fieldId, changed.values.map(_.persistedId).toSet)
    changed.foreach((place, preset) => customFieldDao.setPresetValue(field, preset.persistedId, values(place)): Unit)
    val inOrder =
      values.toList.sortBy(_._1).map((place, value) => kept.getOrElse(place, customFieldDao.addPreset(field, value)).persistedId)
    customFieldDao.setPresetOrder(fieldId, inOrder ++ unlisted.map(_.persistedId))

  private def requireConfirmedLoss(fieldId: String, rows: List[CustomFieldForm.Row], deleted: Map[Int, Preset]): Unit =
    if deleted.nonEmpty then
      val counts = valueDao.countAssetsByPreset(fieldId)
      val lost = deleted.flatMap((place, preset) => counts.get(preset.persistedId).map(place -> _))
      if lost.exists((place, count) => rows(place).confirmed != count) then throw FieldLossException(lost, 0)

  /** A hash that changes with anything that the field's form shows */
  private def stateOf(field: CustomField, presets: List[Preset]): String =
    val parts = List(field.name, field.color.fold("")(_.dbValue), field.isMultiple.toString, field.hasPresets.toString) ++
      presets.flatMap(preset => List(preset.persistedId, preset.value.plain))
    // A NUL separates the parts, as none of them holds one
    Sha256.hex(parts.mkString("\u0000").getBytes(StandardCharsets.UTF_8))

  private def requireOpened(field: CustomField, openedState: String): Unit =
    if stateOf(field, customFieldDao.getPresets(field)) != openedState then
      logger.info(s"Refused a save of Custom field [${field.persistedId}], which has changed since its form was opened")
      throw Validators.refusal(Api.Field.CustomField.OPENED_STATE, Const.Msg.Err.FIELD_CHANGED)

  /** Makes a Preset of each value that assets have in the field, and links the values to them. Answers how many it made. */
  private def valuesToPresets(field: CustomField): Int =
    val values = commonestSpellings(valueDao.getSpellings(field, withPurged = true))
    customFieldDao.addPresets(field.persistedId, values)
    valueDao.linkToPresets(field.persistedId)
    values.size

  /** Gives each asset its values in the field as its own, and deletes the field's Presets. Answers how many it deleted. */
  private def presetsToValues(fieldId: String): Int =
    valueDao.unlinkFromPresets(fieldId)
    customFieldDao.deletePresets(fieldId)

  /** One spelling of each value, the one that most assets have, in natural order */
  private def commonestSpellings(spellings: List[(FieldValue, Int)]): List[FieldValue] =
    // Sorted first, as `maxBy` answers the first of equals
    val ofEachValue = spellings.sortBy((value, _) => value).groupBy((value, _) => value.key).values
    ofEachValue.map(_.maxBy((_, assets) => assets)._1).toList.sorted

  /**
   * Locks the assets that have a value in the field, or have one of the Presets, and then the field, in the order of a write of
   * values. Answers the field and the IDs of those assets, whose values stay as they are until the transaction ends. Only the
   * lock on the field keeps other assets from getting one, so the assets are read again under it. The change is refused if one of
   * them is not locked: a lock taken now would be out of order.
   */
  private def lockedWithAssets(fieldId: String, presetIds: Option[Set[String]] = None): (CustomField, Set[String]) =
    val expected = valueDao.getAssetIds(fieldId, presetIds)
    assetDao.lockInAnyState(expected)
    val field = lockedWithKey(fieldId)
    val assetIds = valueDao.getAssetIds(fieldId, presetIds)
    if !assetIds.subsetOf(expected) then throw assetsChanged(fieldId, countOf(assetIds))
    (field, assetIds)

  private def requireConfirmed(fieldId: String, assetIds: Set[String], confirmed: Int): Unit =
    val count = countOf(assetIds)
    if count != confirmed then throw assetsChanged(fieldId, count)

  /** Why the field cannot go to one value, if any asset has several */
  private def whyNotOneValue(fieldId: String): Option[String] =
    val count = countOf(valueDao.getAssetIdsWithSeveral(fieldId))
    Option.when(count > 0) {
      Const.Msg.Err.FIELD_HAS_SEVERAL_VALUES.format(Util.counted(count, "asset has", "assets have"))
    }

  private def assetsChanged(fieldId: String, count: Int): FieldAssetsChangedException =
    logger.info(s"Refused a change of Custom field [$fieldId], as the assets it would reach have changed: $count now")
    FieldAssetsChangedException(count)

  private def countUnused(field: CustomField, assetIds: Set[String]): Int =
    val used = valueDao.getPresetIds(counted(assetIds), field.persistedId)
    customFieldDao.getPresets(field).count(preset => !used.contains(preset.persistedId))

  private def requireConfirmedUnused(field: CustomField, assetIds: Set[String], confirmed: Int): Unit =
    val count = countUnused(field, assetIds)
    if count != confirmed then
      logger.info(s"Refused to turn Presets off for Custom field [${field.persistedId}]: $count are unused now")
      throw UnusedPresetsChangedException(count)

  private def countOf(assetIds: Set[String]): Int = counted(assetIds).size

  /** Those of the assets that are not waiting to be purged */
  private def counted(assetIds: Set[String]): Set[String] =
    assetDao.standingOf(assetIds).collect { case (id, standing) if standing != AssetDao.Standing.Purging => id }.toSet

  private def requirePresets(field: CustomField): Unit =
    if !field.hasPresets then throw IllegalOperationException("This Custom field does not use Presets")

  private def requirePreset(field: CustomField, presetId: String): Unit =
    if !customFieldDao.getPresets(field).exists(_.persistedId == presetId) then throw presetNotFound(presetId)

  private def presetNotFound(presetId: String): NotFoundException = BaseDao.notFound("custom_field_preset", presetId)

  private def locked(id: String): CustomField = found(id, customFieldDao.lockById(id))

  private def lockedWithKey(id: String): CustomField = found(id, customFieldDao.lockWithKey(id))

  private def found(id: String, field: Option[CustomField]): CustomField =
    field.getOrElse(throw BaseDao.notFound(customFieldDao.tableName, id))

  private def validName(name: String): String =
    val trimmed = Util.withoutBlanksAround(name)
    if trimmed.isEmpty then throw Validators.refusal(Api.Field.CustomField.NAME, Const.Msg.Err.VALUE_REQUIRED)
    Validators.validName(trimmed, Api.Field.CustomField.NAME, Api.Constraints.MAX_CUSTOM_FIELD_NAME_LENGTH)

  private def validColor(color: String): FieldColor =
    FieldColor
      .fromDbValue(color)
      .getOrElse(throw Validators.refusal(Api.Field.CustomField.COLOR, Const.Msg.Err.CHOICE_UNKNOWN))

  private def refusingDuplicates[T](index: BaseDao.UniqueIndex)(write: => T): T =
    try write
    catch case e: SQLException if BaseDao.violates(e, index) => throw DuplicateException()
