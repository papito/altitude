package altitude.core.models

import java.time.LocalDateTime

case class NearDuplicateChoice(keepId: String, trashIds: Set[String])

object NearDuplicateMerge:
  case class State(
      folderId: String,
      isTriaged: Boolean,
      sequenceId: Option[String],
      stackPrimaryId: Option[String],
      originalCreatedAt: Option[LocalDateTime],
      originalCreatedAtSource: Option[CaptureDateSource],
      latitude: Option[Double],
      longitude: Option[Double],
      publicMetadata: PublicMetadata)

  object State:
    def of(asset: Asset): State =
      State(
        asset.folderId,
        asset.isTriaged,
        asset.sequenceId,
        asset.stackPrimaryId,
        asset.originalCreatedAt,
        asset.originalCreatedAtSource,
        asset.latitude,
        asset.longitude,
        asset.publicMetadata
      )

/**
 * What accepting Duplicate sets changed. `states` has each asset whose row changed, kept or beside one in a Stack, before and
 * after. `albums` and `locations` have the kept assets added to each, by its ID. `copyLocations` are those that the copies were
 * in.
 */
case class NearDuplicateMerge(
    keptIds: Set[String],
    recycle: LibraryChange.Recycle,
    states: Map[String, (NearDuplicateMerge.State, NearDuplicateMerge.State)],
    albums: Map[String, Set[String]],
    locations: Map[String, Set[String]],
    fields: List[LibraryChange.FieldValuesChange],
    foldersIntoBrowse: Set[String],
    locationsIntoBrowse: Set[String],
    copyLocations: Set[String]):

  /** Without those that only got another primary: a copy that was one comes back outside its Stack */
  lazy val assetIds: Set[String] =
    val rewritten = states.collect {
      case (assetId, (before, after)) if before.copy(stackPrimaryId = after.stackPrimaryId) != after => assetId
    }
    recycle.assetIds ++ rewritten ++ albums.values.flatten ++ locations.values.flatten ++ fields.flatMap(_.assetIds)

  def change: LibraryChange.AcceptDuplicates = LibraryChange.AcceptDuplicates(this)
