package altitude.core.dao

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.Person

object PersonDao:
  /** A cover moved off a Face of an asset that is going: the Person, the Face that was their cover, and the one given, if any */
  case class MovedCover(personId: String, faceId: String, givenFaceId: Option[String])

trait PersonDao extends BaseDao[Person]:
  def getAll: Map[String, Person]

  /** The people in any of the buckets (`Const.PeopleBucket`), named first, then by sort name */
  def getInBuckets(buckets: Set[String]): List[Person]

  /**
   * Per person, the triaged assets outside the trash they have a Face on: the part of `Person.numOfFaces` a search leaves out
   * while triaged items are hidden. An asset still being imported counts, as its Faces are in `numOfFaces`.
   */
  def getTriagedAssetCounts: Map[String, Int]

  /** The live person (neither merged away nor a bad match, hidden or not) who holds the name key */
  def getLiveByNameKey(nameKey: String): Option[Person]

  /**
   * Makes the transactions that may create a person of the name key take turns, so the second finds the person the first created
   * instead of failing on the unique index (`BaseDao.advisoryLock`)
   */
  def lockName(nameKey: String): Unit

  /** The people a Face can be given to: every live one, hidden or not, named first, then by sort name */
  def getAssignable: List[Person]

  def recycleFacesForAssets(assetIds: Set[String]): Unit
  def restoreFacesForAssets(assetIds: Set[String]): Unit

  /** Locks the people with a Face on any of the assets, in ID order as `lockAndGetLive` locks, and returns their IDs */
  def lockAssetPeople(assetIds: Set[String]): Set[String]

  /** The people with a Face on any of the assets, read without a lock */
  def getAssetPeople(assetIds: Set[String]): Set[String]

  /** Locks the people in ID order, so transactions locking the same people cannot deadlock; returns the live ones' IDs */
  def lockAndGetLive(personIds: Set[String]): Set[String]

  /** Deletes those with no Face left, or with `keepNamed` only the unnamed among them; returns their IDs */
  def deleteFaceless(personIds: Set[String], keepNamed: Boolean): Set[String]

  /**
   * Where each cover on a Face of the assets would move: for every Person who has one, merged away or not, their best Face that
   * can be a cover (`FaceDao.getTopFaces`) on another asset, or none. One statement however many people and assets there are, as
   * a removal may take the covers of thousands of people at once, each of whom had a statement with the IDs of all its assets.
   */
  def coverMoves(assetIds: Set[String]): List[PersonDao.MovedCover]

  /** Gives each Person the cover of their move, in one batch */
  def moveCovers(moves: List[PersonDao.MovedCover]): Unit

  /** Keeps two people as different (`person_distinct`), once however often and whichever way round they are given */
  def addDistinct(personId: String, otherId: String): Unit

  /** Undoes [[addDistinct]]; two people not kept as different stay so */
  def deleteDistinct(personId: String, otherId: String): Unit

  /** The people kept as different from the person ([[addDistinct]]) */
  def getDistinctFrom(personId: String): Set[String]

  /**
   * Keeps the covers moved off Faces of assets in the Trash or of Recoverable assets (`recoverable_cover`), for the assets' way
   * out of the Trash or return to give back
   */
  def keepMovedCovers(moved: List[PersonDao.MovedCover]): Unit

  /**
   * The covers that were moved off the Faces of the assets as they went to the Trash or became Recoverable assets, kept no more
   * ([[keepMovedCovers]]); one statement to read them and one to forget them, however many the assets are
   */
  def takeMovedCovers(assetIds: Set[String]): List[PersonDao.MovedCover]

  /**
   * The Recoverable assets that a Face which is a Person's cover is on, read without a lock: their removal moves the covers off
   * once it has committed, so a failure or a crash in between leaves them there
   */
  def coveredRecoverable(): Set[String]

  /**
   * The assets in the Trash, not marked for purging, that a Face which is a Person's cover is on, read without a lock: their
   * recycle moves the covers off once it has committed, so a failure or a crash in between leaves them there
   */
  def coveredInTrash(): Set[String]
