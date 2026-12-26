package altitude.core.service

import org.slf4j.Logger
import org.slf4j.LoggerFactory

import altitude.core.Api
import altitude.core.Const
import altitude.core.ForbiddenException
import altitude.core.IllegalOperationException
import altitude.core.RequestContext
import altitude.core.ValidationException
import altitude.core.Validators
import altitude.core.dao.AssetDao
import altitude.core.dao.CustomFieldDao
import altitude.core.dao.CustomFieldValueDao
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.AssetField
import altitude.core.models.CustomField
import altitude.core.models.CustomFieldType
import altitude.core.models.CustomFieldValue
import altitude.core.models.FieldChange
import altitude.core.models.FieldChange.Action
import altitude.core.models.FieldsToEdit
import altitude.core.models.FieldTally
import altitude.core.models.FieldToEdit
import altitude.core.models.FieldValue
import altitude.core.models.FieldValues
import altitude.core.models.LibraryChange
import altitude.core.models.LibraryChange.HeldValue
import altitude.core.models.OfferedField
import altitude.core.models.OfferedValue
import altitude.core.models.Permission
import altitude.core.models.ValuesChanged
import altitude.core.transactions.TransactionManager
import altitude.core.util.SearchQuery

object CustomFieldValueService:

  /** A change with its field locked, and its values as the field holds them */
  private case class Ready(field: CustomField, action: Action, values: Seq[HeldValue])

  /** A change that is made. `former` has the values that the assets had in its field before, if they are kept for an Undo. */
  private case class Written(ready: Ready, changed: Set[String], replaced: Set[String], former: Option[List[CustomFieldValue]])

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
    searchService: SearchService,
    librarySearch: LibrarySearchService):
  import CustomFieldValueService.*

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
      val fields = customFieldDao.getAll
      val presets = customFieldDao.getPresetsOf(fields.filter(canHavePresetButtons))
      fields.map {
        field =>
          val values = inOrder(field, byField.getOrElse(field.persistedId, Nil))
          val buttons =
            if field.fieldType == CustomFieldType.Boolean then FieldValue.YES_NO
            else presets.get(field.persistedId).filter(_.size <= MAX_PRESET_BUTTONS).fold(Nil)(_.map(_.value))
          AssetField(field, values.map(_.value), buttons)
      }
    }

  /**
   * Reads each text as a value and gives it to the assets: beside the values that they have, or, in a field of one value, in
   * place of the old one. An asset that has the value, even in another spelling, keeps it as it is. A field that uses Presets
   * takes no other value, unless `addsPresets`: each new value then becomes the field's last Preset, which needs Manage metadata.
   */
  def add(assetIds: Set[String], fieldId: String, texts: Seq[String], addsPresets: Boolean = false): Int =
    txManager.withTransaction {
      val (values, newPresets) = if addsPresets then (Nil, texts) else (texts, Nil)
      write(lockStacks(assetIds), FieldChange(fieldId, Action.Add, values, newPresets))
    }

  /** [[add]] of one value to one asset alone, which never makes a Preset */
  def addToOne(assetId: String, fieldId: String, text: String): Int =
    txManager.withTransaction {
      write(lockOne(assetId), FieldChange(fieldId, Action.Add, Seq(text)))
    }

  /** Reads the text as a value and removes it from the assets that have it, even in another spelling */
  def remove(assetIds: Set[String], fieldId: String, text: String): Int =
    txManager.withTransaction {
      write(lockStacks(assetIds), FieldChange(fieldId, Action.Remove, Seq(text)))
    }

  /** [[remove]] from one asset alone */
  def removeFromOne(assetId: String, fieldId: String, text: String): Int =
    txManager.withTransaction {
      write(lockOne(assetId), FieldChange(fieldId, Action.Remove, Seq(text)))
    }

  /** Takes all the values that the assets have in the field */
  def clear(assetIds: Set[String], fieldId: String): Int =
    txManager.withTransaction {
      write(lockStacks(assetIds), FieldChange(fieldId, Action.Clear))
    }

  /** [[clear]] of one asset alone */
  def clearOne(assetId: String, fieldId: String): Int =
    txManager.withTransaction {
      write(lockOne(assetId), FieldChange(fieldId, Action.Clear))
    }

  /**
   * Makes one change in each of several fields, all or none, and answers it for [[undoChange]]. No field is named twice. A
   * refusal of values has the reason for each field whose values it refuses, by the field's ID.
   */
  def change(assetIds: Set[String], changes: Seq[FieldChange]): ValuesChanged =
    txManager.withTransaction {
      val written = writeAll(lockStacks(assetIds), changes, refusedAt = _.fieldId, remembers = true)
      ValuesChanged(
        written.flatMap(_.changed).toSet.size,
        written.flatMap(_.replaced).toSet.size,
        Option.when(written.forall(_.former.isDefined))(LibraryChange.EditFields(written.flatMap(changesIn).toList))
      )
    }

  /** [[change]] of every asset that a search matches as the change runs (`LibrarySearchService.onMatching`) */
  def changeMatching(query: SearchQuery, description: Option[String], changes: Seq[FieldChange]): ValuesChanged =
    librarySearch.onMatching("Edit fields", query, description)(change(_, changes))

  /** Every field in the order of the names, with the values that can be given by a drop and the number of assets that have each */
  def getOffered(countTriaged: Boolean): List[OfferedField] =
    txManager.asReadOnly {
      val counts = valueDao.countShown(countTriaged)
      val fields = customFieldDao.getAll
      val presets = customFieldDao.getPresetsOf(fields)
      fields.map {
        field =>
          val values =
            if field.hasPresets then presets(field.persistedId).map(preset => preset.persistedId -> preset.value)
            else if field.fieldType == CustomFieldType.Boolean then FieldValue.YES_NO.map(value => value.plain -> value)
            else Nil
          OfferedField(field, values.map((id, value) => OfferedValue(id, value, counts.getOrElse((field.persistedId, id), 0))))
      }
    }

  /** What [[change]] would take now of these assets, and what they have in each field, or only in the one given */
  def tally(assetIds: Set[String], fieldId: Option[String]): FieldsToEdit =
    txManager.asReadOnly {
      val taken = assetDao.getLiveIdsWithStacks(assetIds)
      val held = valueDao.tally(taken, fieldId.map(Set(_)), Const.Search.MAX_FILTER_OPTIONS)
      val fields = fieldId.fold(customFieldDao.getAll)(id => List(customFieldDao.getById(id)))
      val presets = customFieldDao.getPresetsOf(fields)
      FieldsToEdit(
        taken.size,
        hidden = (taken -- assetIds).size,
        fields.map {
          field =>
            val id = field.persistedId
            val options =
              if field.fieldType == CustomFieldType.Boolean then FieldValue.YES_NO
              else presets(id).map(_.value).take(Const.Search.MAX_FILTER_OPTIONS)
            FieldToEdit(field, options, held.getOrElse(id, FieldTally.none))
        }
      )
    }

  /** [[tally]] of everything that a search matches, scoped like `count` */
  def tallyMatching(query: SearchQuery, fieldId: Option[String]): FieldsToEdit =
    txManager.asReadOnly {
      tally(librarySearch.matchingIds(query), fieldId)
    }

  /**
   * Gives each asset of the change its former values back, field by field. It leaves the values of a field as they are where the
   * asset is in the Trash or gone, where its values there have changed since, and where the field can no longer take the former
   * ones: the field or one of their Presets is gone, or it now takes one value and there were several. Answers the assets that
   * got all their former values back, and whether anything was put back.
   */
  def undoChange(change: LibraryChange.EditFields): (Set[String], Boolean) =
    txManager.withTransaction {
      val all = change.fields.flatMap(_.assetIds).toSet
      val live = assetDao.lockCompleted(all).filterNot(_.isRecycled).map(_.persistedId).toSet
      val fields = change.fields.map(_.fieldId).distinct.sorted.flatMap(customFieldDao.shareLock(_))
      val held = valueDao
        .getOf(live, Some(fields.map(_.persistedId).toSet))
        .groupMap(value => (value.assetId, value.fieldId))(value => HeldValue(value.value, value.presetId).identity)

      val undone = for
        field <- fields
        fieldId = field.persistedId
        asOfNow = valuesAsOfNow(field)
        ofField <- change.fields if ofField.fieldId == fieldId
        before <- asOfNow(ofField.before) if field.isMultiple || before.size <= 1
        after <- asOfNow(ofField.after).map(_.map(_.identity))
        assetIds = ofField.assetIds.filter(id => live(id) && held.getOrElse((id, fieldId), Nil).toSet == after)
        if assetIds.nonEmpty
      yield (field, assetIds, before)

      for (field, ofField) <- undone.groupBy(_._1) do
        valueDao.clear(ofField.flatMap(_._2).toSet, field.persistedId)
        valueDao.addEach(
          for (_, assetIds, before) <- ofField; assetId <- assetIds.toList; value <- before
          yield CustomFieldValue(assetId, field.persistedId, value.value, value.presetId))
      recorded(undone.map((field, assetIds, _) => field -> assetIds))

      val timesUndone = undone.flatMap(_._2).groupBy(identity).view.mapValues(_.size)
      val timesChanged = change.fields.flatMap(_.assetIds).groupBy(identity).view.mapValues(_.size)
      (all.filter(id => timesUndone.get(id) == timesChanged.get(id)), undone.nonEmpty)
    }

  /**
   * Turns the former values of an asset into what the field holds now: its Presets where it uses them, else the asset's own
   * values. None if one of those Presets is gone.
   */
  private def valuesAsOfNow(field: CustomField): Set[HeldValue] => Option[Set[HeldValue]] =
    if !field.hasPresets then values => Some(values.map(_.copy(presetId = None)))
    else
      val presets = customFieldDao.getPresets(field)
      val byId = presets.map(preset => preset.persistedId -> preset).toMap
      val byKey = presets.map(preset => preset.value.key -> preset).toMap
      values =>
        val now = values.toList.map(held => held.presetId.flatMap(byId.get).orElse(byKey.get(held.value.key)))
        Option.when(now.forall(_.isDefined))(now.flatten.map(preset => HeldValue(preset.value, preset.id)).toSet)

  private def write(lockAssets: => Set[String], change: FieldChange): Int =
    writeAll(lockAssets, Seq(change), refusedAt = _ => Api.Field.CustomField.VALUE).head.changed.size

  /**
   * Makes the changes in the order of the fields' IDs, once each. `lockAssets` is by name, so that a bad value is refused before
   * any row is locked. With `remembers`, each answer has what the assets had before, unless that is too much text to keep.
   */
  private def writeAll(
      lockAssets: => Set[String],
      changes: Seq[FieldChange],
      refusedAt: FieldChange => String,
      remembers: Boolean = false): Seq[Written] =
    /** What `f` answers for each change, or one refusal with the reason for each that it refuses */
    def forEach[A, B](all: Seq[(FieldChange, A)])(f: (FieldChange, A) => B): Seq[(FieldChange, B)] =
      val (refused, done) = all.partitionMap {
        (change, input) =>
          try Right(change -> f(change, input))
          catch case ex: ValidationException => Left(refusedAt(change) -> ex.message)
      }
      if refused.nonEmpty then
        val refusal = ValidationException(refused.map(_._2).distinct.mkString(", "))
        refusal.errors ++= refused
        throw refusal
      done

    val read = forEach(changes.sortBy(_.fieldId).map(_ -> ()))((change, _) => valuesIn(change))
    val live = lockAssets
    val locked = read.map((change, values) => change -> (values, lockField(change)))
    val ready = forEach(locked) {
      case (change, (values, field)) => Ready(field, change.action, heldIn(field, change, values, live))
    }
      .map(_._2)

    val fieldIds = ready.map(_.field.persistedId).toSet
    val former = Option.when(remembers && valueDao.countCharacters(live, fieldIds) <= Const.Undo.MAX_FORMER_CHARACTERS) {
      valueDao.getOf(live, Some(fieldIds)).groupBy(_.fieldId)
    }

    if remembers && former.isEmpty then logger.debug("The former texts are too long to keep, so the change gets no Undo")

    val written = ready.map {
      one =>
        val (changed, replaced) = writeOne(live, one)
        // The IDs are those of `live`, so that an Undo keeps each once in memory, however many fields changed
        Written(one, live.filter(changed), replaced, former.map(_.getOrElse(one.field.persistedId, Nil)))
    }
    recorded(written.map(one => one.ready.field -> one.changed))
    written

  /** The values of a change, those that may become Presets last. Two spellings of one value are one. */
  private def valuesIn(change: FieldChange): Seq[FieldValue] =
    // Read with no lock, as a field's type never changes
    val fieldType = customFieldDao.getById(change.fieldId).fieldType
    if change.action != Action.Clear && (change.values ++ change.newPresets).isEmpty then
      throw Validators.refusal(Api.Field.CustomField.VALUE, Const.Msg.Err.VALUE_REQUIRED)
    (change.values ++ change.newPresets).map(FieldValue.read(fieldType, _)).distinctBy(HeldValue(_, None).identity)

  /** The field of a change, as it is until the transaction ends */
  private def lockField(change: FieldChange): CustomField =
    // Under a share lock two adds of one new value would both find no Preset, and the second would fail as a duplicate
    val field =
      if change.newPresets.nonEmpty then customFieldDao.lockById(change.fieldId) else customFieldDao.shareLock(change.fieldId)
    field.getOrElse(throw BaseDao.notFound(customFieldDao.tableName, change.fieldId))

  /** The values as the field holds them, those that the change makes Presets of included */
  private def heldIn(field: CustomField, change: FieldChange, values: Seq[FieldValue], live: Set[String]): Seq[HeldValue] =
    val isAdd = change.action == Action.Add
    if isAdd && values.size > 1 && !field.isMultiple then
      throw Validators.refusal(Api.Field.CustomField.VALUE, "This Custom field takes only one value")

    val known = presetIdsOf(field)
    val unknown = if isAdd && field.hasPresets then values.filterNot(value => known.contains(value.key)) else Nil
    if unknown.nonEmpty then
      val asked = change.newPresets.map(FieldValue.read(field.fieldType, _).key).toSet
      if !unknown.forall(value => asked(value.key)) then
        throw Validators.refusal(Api.Field.CustomField.VALUE, Const.Msg.Err.CHOICE_UNKNOWN)
      if !RequestContext.holds(Permission.ManageMetadata) then
        throw ForbiddenException(Const.Msg.Err.FORBIDDEN_PERMISSION.format(Permission.ManageMetadata.label))
    // No Preset is made for a value that no asset gets
    val added =
      if live.isEmpty then Nil else unknown.map(value => customFieldService.addPreset(change.fieldId, value.plain))
    val presetIds = known ++ added.map(preset => preset.value.key -> preset.persistedId)
    values.map(value => HeldValue(value, presetIds.get(value.key)))

  /** Writes the values of one field, and answers the assets that it changed and those whose other value it replaced */
  private def writeOne(live: Set[String], one: Ready): (Set[String], Set[String]) =
    val fieldId = one.field.persistedId
    one.action match
      case Action.Clear => (valueDao.clear(live, fieldId), Set.empty)
      case Action.Remove =>
        (one.values.flatMap(held => valueDao.remove(live, fieldId, held.value, held.presetId)).toSet, Set.empty)
      case Action.Add =>
        val replaced =
          if one.field.isMultiple then Set.empty
          else one.values.flatMap(held => valueDao.removeOthers(live, fieldId, held.value, held.presetId)).toSet
        (replaced ++ one.values.flatMap(held => valueDao.add(live, fieldId, held.value, held.presetId)), replaced)

  /** What was done in one field, for its Undo: the assets that it changed, by what they had there before */
  private def changesIn(written: Written): Iterable[LibraryChange.FieldValuesChange] =
    val Ready(field, action, values) = written.ready
    val before = written.former.getOrElse(Nil).groupMap(_.assetId)(value => HeldValue(value.value, value.presetId))
    val names = values.map(_.identity).toSet
    def after(had: Set[HeldValue]): Set[HeldValue] = action match
      case Action.Clear => Set.empty
      case Action.Remove => had.filterNot(held => names(held.identity))
      case Action.Add if field.isMultiple =>
        val hadNames = had.map(_.identity)
        had ++ values.filterNot(held => hadNames(held.identity))
      case Action.Add => values.toSet

    written.changed
      .groupBy(id => before.getOrElse(id, Nil).toSet)
      .map((had, assetIds) => LibraryChange.FieldValuesChange(field.persistedId, had, after(had), assetIds))

  private def canHavePresetButtons(field: CustomField): Boolean =
    field.fieldType == CustomFieldType.Number && field.hasPresets && !field.isMultiple

  private def inOrder(field: CustomField, values: List[CustomFieldValue]): List[CustomFieldValue] =
    if field.hasPresets then values else values.sortBy(_.value)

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

  /** The IDs of the field's Presets by the keys of their values; none for a field that does not use Presets */
  private def presetIdsOf(field: CustomField): Map[Option[String], String] =
    if field.hasPresets then customFieldDao.getPresets(field).map(preset => preset.value.key -> preset.persistedId).toMap
    else Map.empty

  /** Stamps the Date Updated of the assets that changed in each field, and writes their Search documents, once each */
  private def recorded(changed: Seq[(CustomField, Set[String])]): Unit =
    val assetIds = changed.flatMap(_._2).toSet
    if assetIds.isEmpty then return

    assetDao.stampUpdated(assetIds)
    searchService.indexAssets(changed.filter(_._1.isInSearchDocuments).flatMap(_._2).toSet)
    val fieldIds = changed.map(_._1.persistedId).distinct.mkString(", ")
    txManager.afterCommit(logger.info(s"Changed the values of ${assetIds.size} asset(s) in Custom fields [$fieldIds]"))
