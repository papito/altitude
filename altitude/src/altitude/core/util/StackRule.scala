package altitude.core.util

import java.time.LocalDateTime

import altitude.core.models.Asset

/**
 * What keeps a Stack whole. An asset that a Stack hides must never be hidden by a primary that is not beside it: every live asset
 * that names a primary (`Asset.stackPrimaryId`) is in the folder and the Triage state of that primary, which is live and names
 * none itself. Browse, Triage and a folder leave hidden assets out by that alone (`SearchQueries.matching`), and a folder's count
 * adds up. So whatever takes an asset out of the live ones, to another folder or out of Triage asks here what becomes of its
 * Stack. Pure, so it is tested on its own.
 */
object StackRule:

  /** Where a live asset is, as far as a Stack goes */
  case class Place(folderId: String, isTriaged: Boolean)

  object Place:
    def of(asset: Asset): Place = Place(asset.folderId, asset.isTriaged)

  /**
   * What an operation does to the Stacks of the assets it moves.
   *
   * `leaving` are those it moves away from their primary, or their primary from: they name none any more, in the operation's own
   * write of their rows, since a transaction writes a row once. `pointers` are what the assets left behind by their primary name
   * from here on: the first of them is the new primary and names none, and the others name it.
   */
  case class Change(leaving: Set[String], pointers: Map[String, Option[String]])

  /** A Stack's order after its primary: by Date Taken, those with none last, then by ID. `AssetDao.getStack` spells it in SQL */
  val order: Ordering[Asset] =
    given Ordering[LocalDateTime] = Ordering.fromLessThan(_.isBefore(_))
    Ordering.by(asset => (asset.originalCreatedAt.isEmpty, asset.originalCreatedAt, asset.persistedId))

  /**
   * What becomes of the Stacks as `moving` assets go where `placeOf` says, None for one that leaves the live assets. `staying`
   * are the live assets that name a moving one and do not move.
   *
   * An asset that leaves the live ones keeps the primary it names, for its restore to find ([[returning]]).
   */
  def settle(moving: List[Asset], staying: List[Asset], placeOf: Asset => Option[Place]): Change =
    val placeAfter = moving.map(asset => asset.persistedId -> placeOf(asset)).toMap
    val leaving = moving.filter {
      asset =>
        val place = placeAfter(asset.persistedId)
        // A primary that does not move is where the asset was
        val placeOfPrimary = asset.stackPrimaryId.map(placeAfter.getOrElse(_, Some(Place.of(asset))))
        place.isDefined && placeOfPrimary.exists(_ != place)
    }
    val pointers = staying.groupBy(_.stackPrimaryId).collect {
      case (Some(primaryId), left) if placeAfter.get(primaryId).exists(_ != left.headOption.map(Place.of)) => handedOver(left)
    }
    Change(leaving = leaving.map(_.persistedId).toSet, pointers = pointers.flatten.toMap)

  /** The assets, of which those that are `leaving` their Stacks name no primary any more */
  def unstacked(assets: List[Asset], leaving: Set[String]): List[Asset] =
    assets.map(asset => if leaving.contains(asset.persistedId) then asset.copy(stackPrimaryId = None) else asset)

  /** The primary that each asset `leaving` its Stack names, for the Undo of what takes it out ([[restacked]]) */
  def primariesOf(assets: List[Asset], leaving: Set[String]): Map[String, String] =
    assets
      .filter(asset => leaving.contains(asset.persistedId))
      .flatMap(asset => asset.stackPrimaryId.map(asset.persistedId -> _))
      .toMap

  /**
   * The assets that an Undo puts `back`, each naming the primary that it had before the change (`primaryOf`), if the Undo has
   * `locked` that one too, and the one that it names by now otherwise
   */
  def restacked(back: List[Asset], primaryOf: Map[String, String], locked: List[Asset]): List[Asset] =
    val lockedIds = locked.map(_.persistedId).toSet
    back.map {
      asset =>
        val primaryId = primaryOf.get(asset.persistedId).filter(lockedIds.contains)
        asset.copy(stackPrimaryId = primaryId.orElse(asset.stackPrimaryId))
    }

  /** What the assets of a Stack that lost its primary name: the first of them is the primary now */
  def handedOver(left: List[Asset]): Map[String, Option[String]] =
    val primary = left.min(using order)
    left.map(asset => asset.persistedId -> Option.when(asset != primary)(primary.persistedId)).toMap

  /**
   * Those of the assets coming `back` among the live ones that must not name their primary any more, as it does not come back
   * beside them and is not beside them already, or is hidden by another. `placeOf` is where each will be, and `primaries` are the
   * live ones among those that the assets name.
   */
  def returning(back: List[Asset], primaries: List[Asset], placeOf: Asset => Place): Set[String] =
    val places = (primaries.map(asset => asset -> Place.of(asset)) ++ back.map(asset => asset -> placeOf(asset))).collect {
      case (asset, place) if asset.stackPrimaryId.isEmpty => asset.persistedId -> place
    }.toMap
    back
      .filter(asset => asset.stackPrimaryId.exists(primaryId => !places.get(primaryId).contains(placeOf(asset))))
      .map(_.persistedId)
      .toSet
