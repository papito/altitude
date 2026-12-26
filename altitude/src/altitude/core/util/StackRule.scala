package altitude.core.util

import java.time.LocalDateTime

import altitude.core.models.Asset

object StackRule:

  case class Place(folderId: String, isTriaged: Boolean)

  object Place:
    def of(asset: Asset): Place = Place(asset.folderId, asset.isTriaged)

  case class Change(leaving: Set[String], pointers: Map[String, Option[String]])

  val order: Ordering[Asset] =
    given Ordering[LocalDateTime] = Ordering.fromLessThan(_.isBefore(_))
    Ordering.by(asset => (asset.originalCreatedAt.isEmpty, asset.originalCreatedAt, asset.persistedId))

  def settle(moving: List[Asset], staying: List[Asset], placeOf: Asset => Option[Place]): Change =
    val placeAfter = moving.map(asset => asset.persistedId -> placeOf(asset)).toMap
    val leaving = moving.filter {
      asset =>
        val place = placeAfter(asset.persistedId)
        val placeOfPrimary = asset.stackPrimaryId.map(placeAfter.getOrElse(_, Some(Place.of(asset))))
        place.isDefined && placeOfPrimary.exists(_ != place)
    }
    val pointers = staying.groupBy(_.stackPrimaryId).collect {
      case (Some(primaryId), left) if placeAfter.get(primaryId).exists(_ != left.headOption.map(Place.of)) => handedOver(left)
    }
    Change(leaving = leaving.map(_.persistedId).toSet, pointers = pointers.flatten.toMap)

  def unstacked(assets: List[Asset], leaving: Set[String]): List[Asset] =
    assets.map(asset => if leaving.contains(asset.persistedId) then asset.copy(stackPrimaryId = None) else asset)

  def primariesOf(assets: List[Asset], leaving: Set[String]): Map[String, String] =
    assets
      .filter(asset => leaving.contains(asset.persistedId))
      .flatMap(asset => asset.stackPrimaryId.map(asset.persistedId -> _))
      .toMap

  def restacked(back: List[Asset], primaryOf: Map[String, String], locked: List[Asset]): List[Asset] =
    val lockedIds = locked.map(_.persistedId).toSet
    back.map {
      asset =>
        val primaryId = primaryOf.get(asset.persistedId).filter(lockedIds.contains)
        asset.copy(stackPrimaryId = primaryId.orElse(asset.stackPrimaryId))
    }

  def handedOver(left: List[Asset]): Map[String, Option[String]] =
    val primary = left.min(using order)
    left.map(asset => asset.persistedId -> Option.when(asset != primary)(primary.persistedId)).toMap

  def returning(back: List[Asset], primaries: List[Asset], placeOf: Asset => Place): Set[String] =
    val places = (primaries.map(asset => asset -> Place.of(asset)) ++ back.map(asset => asset -> placeOf(asset))).collect {
      case (asset, place) if asset.stackPrimaryId.isEmpty => asset.persistedId -> place
    }.toMap
    back
      .filter(asset => asset.stackPrimaryId.exists(primaryId => !places.get(primaryId).contains(placeOf(asset))))
      .map(_.persistedId)
      .toSet
