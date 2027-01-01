package altitude.core.service

import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import altitude.core.Api
import altitude.core.Const
import altitude.core.ForbiddenException
import altitude.core.IllegalOperationException
import altitude.core.QueryTimeoutException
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
import altitude.core.models.HistoryAction
import altitude.core.models.HistoryChange
import altitude.core.models.HistoryProperty
import altitude.core.models.HistoryValues
import altitude.core.models.LibraryChange
import altitude.core.models.LibraryChange.HeldValue
import altitude.core.models.LibraryHistoryEntry
import altitude.core.models.OfferedField
import altitude.core.models.OfferedValue
import altitude.core.models.Permission
import altitude.core.models.PickedValue
import altitude.core.models.ValuesChanged
import altitude.core.transactions.TransactionManager
import altitude.core.util.SearchQuery

object CustomFieldValueService:

  private val COUNT_TURN_LIMIT_MS = 5000L

  private case class Ready(field: CustomField, action: Action, values: Seq[HeldValue])

  private case class Written(ready: Ready, changed: Set[String], replaced: Set[String], former: Option[List[CustomFieldValue]])

class CustomFieldValueService(
    txManager: TransactionManager,
    assetDao: AssetDao,
    assetService: AssetService,
    customFieldService: CustomFieldService,
    customFieldDao: CustomFieldDao,
    valueDao: CustomFieldValueDao,
    searchService: SearchService,
    librarySearch: LibrarySearchService,
    fieldValueIndex: FieldValueIndex,
    history: LibraryHistoryService):
  import CustomFieldValueService.*

  private val logger: Logger = LoggerFactory.getLogger(getClass)

  private val MAX_PRESET_BUTTONS = 5

  private[core] val countTurns = Semaphore(Math.ceilDiv(txManager.maxReadConnections, 3), true)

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

  def add(assetIds: Set[String], fieldId: String, texts: Seq[String], addsPresets: Boolean = false): Int =
    txManager.withTransaction {
      val (values, newPresets) = if addsPresets then (Nil, texts) else (texts, Nil)
      write(lockStacks(assetIds), FieldChange(fieldId, Action.Add, values, newPresets))
    }

  def addToOne(assetId: String, fieldId: String, text: String): Int =
    changeOne(HistoryAction.FieldValueSet, assetId, FieldChange(fieldId, Action.Add, Seq(text)))

  def remove(assetIds: Set[String], fieldId: String, text: String): Int =
    txManager.withTransaction {
      write(lockStacks(assetIds), FieldChange(fieldId, Action.Remove, Seq(text)))
    }

  def removeFromOne(assetId: String, fieldId: String, text: String): Int =
    changeOne(HistoryAction.FieldValueRemoved, assetId, FieldChange(fieldId, Action.Remove, Seq(text)))

  def clear(assetIds: Set[String], fieldId: String): Int =
    txManager.withTransaction {
      write(lockStacks(assetIds), FieldChange(fieldId, Action.Clear))
    }

  def clearOne(assetId: String, fieldId: String): Int =
    changeOne(HistoryAction.FieldCleared, assetId, FieldChange(fieldId, Action.Clear))

  def change(assetIds: Set[String], changes: Seq[FieldChange]): ValuesChanged =
    history.recordingWith[ValuesChanged, Seq[Written]] {
      (changed, written) => changed.undoable.fold(entryWithoutFormer(written))(history.entryOf)
    } {
      val written = writeAll(lockStacks(assetIds), changes, refusedAt = _.fieldId, remembers = true)
      val changed = ValuesChanged(
        written.flatMap(_.changed).toSet.size,
        written.flatMap(_.replaced).toSet.size,
        undoableOf(written)
      )
      (changed, written)
    }

  private def changeOne(action: HistoryAction, assetId: String, change: FieldChange): Int =
    history
      .recording[Seq[Written]](
        written => undoableOf(written).fold(entryWithoutFormer(written))(history.entryOf).map(_.copy(action = action))) {
        writeAll(lockOne(assetId), Seq(change), refusedAt = _ => Api.Field.CustomField.VALUE, remembers = true)
      }
      .head
      .changed
      .size

  private def undoableOf(written: Seq[Written]): Option[LibraryChange.EditFields] =
    Option.when(written.forall(_.former.isDefined))(LibraryChange.EditFields(written.flatMap(changesIn).toList))

  private def entryWithoutFormer(written: Seq[Written]): Option[LibraryHistoryEntry] =
    val changed = written.filter(_.changed.nonEmpty).toList
    Option.when(changed.nonEmpty) {
      history.entryFor(
        HistoryAction.FieldsEdited,
        changed.flatMap(_.changed).toSet,
        names = changed.map(_.ready.field.name),
        changes = changed.map {
          one =>
            val values = HistoryValues.of(one.ready.values.map(_.value.shown)*)
            val change = HistoryChange(HistoryProperty.Field, Some(one.ready.field.name))
            one.ready.action match
              case Action.Add => change.copy(to = values)
              case Action.Remove => change.copy(from = values)
              case Action.Clear => change
        }
      )
    }

  def changeMatching(query: SearchQuery, description: Option[String], changes: Seq[FieldChange]): ValuesChanged =
    librarySearch.onMatching("Edit fields", query, description)(change(_, changes))

  def offersFields: Boolean = offeredWithValues.nonEmpty

  def getOffered(countedIn: Option[SearchQuery]): List[OfferedField] =
    val offered = offeredWithValues
    val searchable = offered.collect { case (field, values) if values.nonEmpty => field.persistedId }.toSet
    val counts = countedIn.flatMap {
      query =>
        try Some(countByValue(query, searchable))
        catch case _: QueryTimeoutException => None
    }
    offered.map {
      (field, values) =>
        OfferedField(field, values.map((id, value) => OfferedValue(id, value, counts.map(_(field.persistedId).getOrElse(id, 0)))))
    }

  private def offeredWithValues: List[(CustomField, List[(String, FieldValue)])] =
    val fields = txManager.asReadOnly(withSearchableValues(customFieldDao.getAll))
    if RequestContext.holds(Permission.EditMetadata) then fields
    else fields.filter((_, values) => values.nonEmpty)

  /**
   * A picked field that `fieldIds` does not name counts as one that no asset matches, so the counts of the other fields are 0.
   * Also throws a `QueryTimeoutException` if too many requests are already counting.
   */
  def countByValue(query: SearchQuery, fieldIds: Set[String]): Map[String, Map[String, Int]] =
    if !countTurns.tryAcquire(COUNT_TURN_LIMIT_MS, TimeUnit.MILLISECONDS) then
      throw QueryTimeoutException("Too many requests are already counting the values of Custom fields")
    try
      val loaded = fieldValueIndex.load(fieldIds)
      val withoutPicks = txManager.asReadOnly {
        val resolved = searchService.withResolvedScope(query.copy(fieldValues = Map.empty))
        loaded.mask(resolved.primariesAreMatches)(searchService.foreachInMask(resolved))
      }
      fieldIds.groupBy(query.fieldValues - _).flatMap {
        (picksInForce, ids) =>
          val mask = withoutPicks.withPicks(picksInForce)
          ids.map(id => id -> mask.count(id))
      }
    finally countTurns.release()

  def getPicked(picks: Map[String, Set[String]]): List[PickedValue] =
    if picks.isEmpty then return Nil

    txManager.asReadOnly {
      for
        (field, values) <- withSearchableValues(customFieldDao.getAll.filter(field => picks.contains(field.persistedId)))
        (id, value) <- values
        if picks(field.persistedId)(id)
      yield PickedValue(field, id, value)
    }

  private def withSearchableValues(fields: List[CustomField]): List[(CustomField, List[(String, FieldValue)])] =
    val presets = customFieldDao.getPresetsOf(fields)
    fields.map {
      field =>
        val values =
          if field.hasPresets then presets(field.persistedId).map(preset => preset.persistedId -> preset.value)
          else if field.fieldType == CustomFieldType.Boolean then FieldValue.YES_NO.map(value => value.plain -> value)
          else Nil
        field -> values
    }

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

  def tallyMatching(query: SearchQuery, fieldId: Option[String]): FieldsToEdit =
    txManager.asReadOnly {
      tally(librarySearch.matchingIds(query), fieldId)
    }

  /** Those of the assets that [[copyMissing]] would give values, by the IDs of the assets to copy from, the preferred first */
  private[service] def getLacking(copiesOf: Map[String, List[String]]): Set[String] =
    txManager.asReadOnly {
      missingIn(copiesOf, customFieldDao.getAll).flatMap(_.assetIds).toSet
    }

  /** Leaves Date Updated to the caller, which holds the assets and writes their rows once */
  private[service] def copyMissing(copiesOf: Map[String, List[String]]): List[LibraryChange.FieldValuesChange] =
    txManager.withTransaction {
      val fieldIds = valueDao.getOf(copiesOf.values.flatten.toSet).map(_.fieldId).distinct.sorted
      val fields = fieldIds.flatMap(customFieldDao.shareLock(_))
      val changes = missingIn(copiesOf, fields)
      valueDao.addEach(
        for change <- changes; assetId <- change.assetIds.toList; held <- change.after -- change.before
        yield CustomFieldValue(assetId, change.fieldId, held.value, held.presetId))
      val byId = fields.map(field => field.persistedId -> field).toMap
      recorded(changes.map(change => byId(change.fieldId) -> change.assetIds), stampsUpdated = false)
      changes
    }

  private def missingIn(copiesOf: Map[String, List[String]], fields: List[CustomField]): List[LibraryChange.FieldValuesChange] =
    val held = valueDao
      .getOf(copiesOf.keySet ++ copiesOf.values.flatten, Some(fields.map(_.persistedId).toSet))
      .groupMap(value => (value.assetId, value.fieldId))(value => HeldValue(value.value, value.presetId))
      .withDefaultValue(Nil)
    for
      field <- fields
      fieldId = field.persistedId
      (assetId, copyIds) <- copiesOf.toList
      own = held((assetId, fieldId))
      ofCopies = copyIds.map(id => held((id, fieldId))).filter(_.nonEmpty)
      all = if field.isMultiple then own ++ ofCopies.flatten else (own :: ofCopies).find(_.nonEmpty).getOrElse(Nil)
      after = all.distinctBy(_.identity)
      if after.size > own.size
    yield LibraryChange.FieldValuesChange(fieldId, own.toSet, after.toSet, Set(assetId))

  def undoChange(change: LibraryChange.EditFields): (Set[String], Boolean) =
    txManager.withTransaction {
      val all = change.fields.flatMap(_.assetIds).toSet
      val live = assetDao.lockCompleted(all).filterNot(_.isRecycled).map(_.persistedId).toSet
      takeBack(change.fields, live)
    }

  /** Those of the live assets that [[undoCopies]] would take values from */
  private[service] def getUndoable(changes: List[LibraryChange.FieldValuesChange], live: Set[String]): Set[String] =
    txManager.asReadOnly {
      undoableIn(changes, live, customFieldDao.getAll).flatMap(_._2).toSet
    }

  /** Leaves Date Updated to the caller, as [[copyMissing]] does */
  private[service] def undoCopies(changes: List[LibraryChange.FieldValuesChange], live: Set[String]): (Set[String], Boolean) =
    txManager.withTransaction(takeBack(changes, live, stampsUpdated = false))

  private def undoableIn(
      changes: List[LibraryChange.FieldValuesChange],
      live: Set[String],
      fields: List[CustomField]): List[(CustomField, Set[String], Set[HeldValue])] =
    val held = valueDao
      .getOf(live, Some(fields.map(_.persistedId).toSet))
      .groupMap(value => (value.assetId, value.fieldId))(value => HeldValue(value.value, value.presetId).identity)
    for
      field <- fields
      fieldId = field.persistedId
      asOfNow = valuesAsOfNow(field)
      ofField <- changes if ofField.fieldId == fieldId
      before <- asOfNow(ofField.before) if field.isMultiple || before.size <= 1
      after <- asOfNow(ofField.after).map(_.map(_.identity))
      assetIds = ofField.assetIds.filter(id => live(id) && held.getOrElse((id, fieldId), Nil).toSet == after)
      if assetIds.nonEmpty
    yield (field, assetIds, before)

  private def takeBack(
      changes: List[LibraryChange.FieldValuesChange],
      live: Set[String],
      stampsUpdated: Boolean = true): (Set[String], Boolean) =
    val fields = changes.map(_.fieldId).distinct.sorted.flatMap(customFieldDao.shareLock(_))
    val undone = undoableIn(changes, live, fields)
    for (field, ofField) <- undone.groupBy(_._1) do
      valueDao.clear(ofField.flatMap(_._2).toSet, field.persistedId)
      valueDao.addEach(
        for (_, assetIds, before) <- ofField; assetId <- assetIds.toList; value <- before
        yield CustomFieldValue(assetId, field.persistedId, value.value, value.presetId))
    recorded(undone.map((field, assetIds, _) => field -> assetIds), stampsUpdated)

    val timesUndone = undone.flatMap(_._2).groupBy(identity).view.mapValues(_.size)
    val timesChanged = changes.flatMap(_.assetIds).groupBy(identity).view.mapValues(_.size)
    (timesChanged.keySet.filter(id => timesUndone.get(id) == timesChanged.get(id)).toSet, undone.nonEmpty)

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

  private def writeAll(
      lockAssets: => Set[String],
      changes: Seq[FieldChange],
      refusedAt: FieldChange => String,
      remembers: Boolean = false): Seq[Written] =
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
        Written(one, live.filter(changed), replaced, former.map(_.getOrElse(one.field.persistedId, Nil)))
    }
    recorded(written.map(one => one.ready.field -> one.changed))
    written

  private def valuesIn(change: FieldChange): Seq[FieldValue] =
    val fieldType = customFieldDao.getById(change.fieldId).fieldType
    if change.action != Action.Clear && (change.values ++ change.newPresets).isEmpty then
      throw Validators.refusal(Api.Field.CustomField.VALUE, Const.Msg.Err.VALUE_REQUIRED)
    (change.values ++ change.newPresets).map(FieldValue.read(fieldType, _)).distinctBy(HeldValue(_, None).identity)

  private def lockField(change: FieldChange): CustomField =
    val field =
      if change.newPresets.nonEmpty then customFieldDao.lockById(change.fieldId) else customFieldDao.shareLock(change.fieldId)
    field.getOrElse(throw BaseDao.notFound(customFieldDao.tableName, change.fieldId))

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
    val added =
      if live.isEmpty then Nil else unknown.map(value => customFieldService.addPreset(change.fieldId, value.plain))
    val presetIds = known ++ added.map(preset => preset.value.key -> preset.persistedId)
    values.map(value => HeldValue(value, presetIds.get(value.key)))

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

  private def lockStacks(assetIds: Set[String]): Set[String] =
    val live = assetService.lockLiveStacks(assetIds).map(_.persistedId).toSet
    assetService.requireAssets(assetIds -- live)
    live

  private def lockOne(assetId: String): Set[String] =
    val asset = assetDao.lockCompleted(Set(assetId)).headOption.getOrElse(throw BaseDao.notFound(assetDao.tableName, assetId))
    if asset.isRecycled then throw IllegalOperationException(Const.Msg.Err.FIELDS_OF_RECYCLED_ASSET)
    Set(assetId)

  private def presetIdsOf(field: CustomField): Map[Option[String], String] =
    if field.hasPresets then customFieldDao.getPresets(field).map(preset => preset.value.key -> preset.persistedId).toMap
    else Map.empty

  private def recorded(changed: Seq[(CustomField, Set[String])], stampsUpdated: Boolean = true): Unit =
    val assetIds = changed.flatMap(_._2).toSet
    if assetIds.isEmpty then return

    if stampsUpdated then assetDao.stampUpdated(assetIds)
    searchService.indexAssets(changed.filter(_._1.isInSearchDocuments).flatMap(_._2).toSet)
    val fieldIds = changed.filter(_._2.nonEmpty).map(_._1.persistedId).toSet
    fieldValueIndex.invalidateAfterCommit(fieldIds)
    txManager.afterCommit(
      logger.info(s"Changed the values of ${assetIds.size} asset(s) in Custom fields [${fieldIds.mkString(", ")}]"))
