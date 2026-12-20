package altitude.core.service.filestore

import java.nio.file.Path

import altitude.core.models.AssetWithData
import altitude.core.models.Face
import altitude.core.models.FaceImages
import altitude.core.models.MimedAssetData
import altitude.core.models.MimedFaceData
import altitude.core.models.MimedPreviewData

trait FileStoreService:
  /**
   * Renames the asset's staged file into the store; the asset's data is at [[assetFile]] after. Any other file is a
   * `StorageException` and stays where it is.
   */
  def addAsset(assetWithData: AssetWithData): Unit

  /**
   * Where the store keeps the original of an asset; it need not exist, and for an External asset it never does. What reads an
   * asset's original asks `AssetService.originalOf`.
   */
  def assetFile(assetId: String): Path
  def getAssetById(id: String): MimedAssetData
  def purgeAssetById(id: String): Unit

  /**
   * Gives the new ID `keptId` the files of the asset's Kept original: its original, as a hard link where the file system makes
   * one and else as a copy, and a copy of the original's Preview where the asset has one. A failure may leave the original's file
   * under `keptId`, which [[purgeAssetById]] deletes.
   */
  def keepOriginal(assetId: String, keptId: String): Unit

  def addPreview(preview: MimedPreviewData): Unit

  /**
   * Writes a Preview to a temporary file beside the asset's, flushed to disk, for [[publishPreview]]: that of an asset being
   * refreshed, made before the refresh's transaction opens. One refresh of an asset runs at a time, so one temporary file does.
   */
  def stagePreview(preview: MimedPreviewData): Unit

  /** Moves the staged Preview, if there is one, over the asset's in one atomic rename, so a reader sees the one or the other */
  def publishPreview(assetId: String): Unit

  /** Deletes the staged Preview of a refresh that did not publish it */
  def discardStagedPreview(assetId: String): Unit
  def getPreviewById(assetId: String): MimedPreviewData

  /**
   * Writes the asset's edited image of `kind` (`Const.DataStore.PREVIEW` or `DISPLAY`) to a temporary file beside it, flushed to
   * disk, for [[publishEditedImage]]. Renders stage before their transaction opens, so the write holds no lock; one render of an
   * asset runs at a time, so one temporary file suffices.
   */
  def stageEditedImage(assetId: String, kind: String, data: Array[Byte]): Unit

  /**
   * Moves the staged edited image over the stored one in one atomic rename, so a reader sees the old image or the new one, whole.
   * Called under the asset's locks, before the commit that names the new revision.
   */
  def publishEditedImage(assetId: String, kind: String): Unit

  /** Deletes the staged edited images of both kinds that a render did not publish */
  def discardStagedEditedImages(assetId: String): Unit

  /** The asset's edited image of `kind`; a `NotFoundException` when it has none */
  def getEditedImage(assetId: String, kind: String): MimedPreviewData

  /** Where the asset's edited image of `kind` is stored; it need not exist */
  def editedImagePath(assetId: String, kind: String): Path

  /** Deletes the asset's edited images of both kinds, and any staged file an interrupted render left */
  def deleteEditedImages(assetId: String): Unit

  def addFace(face: Face, faceImages: FaceImages): Unit
  def getDisplayFaceById(faceId: String): MimedFaceData
  def getAlignedGreyscaleFaceById(faceId: String): MimedFaceData
  def getDetectedFaceById(faceId: String): MimedFaceData
  def getAlignedFaceById(faceId: String): MimedFaceData

  def purgeFaceById(id: String): Unit
