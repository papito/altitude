# WebP and raw import

## In plain words

**WebP** is a small fix. Altitude can already open WebP pictures, but it fails at one step: asking how big the picture is.
We teach it to answer that. Moving WebP pictures are turned away with a clear message.

**A raw file** is a camera's undeveloped photo. Neither a browser nor Altitude can show it, but the camera also tucks a
normal JPEG inside. We copy that JPEG out, and use the copy wherever the photo has to be seen. The raw file itself is kept
exactly as it came.

```
                      ┌─► the raw file, untouched ──► download, export without edits, backup
photo.NEF ──► import ─┤
                      ├─► Camera picture (JPEG) ────► viewing, Faces, editing, export with edits
                      └─► Preview (tiny) ───────────► the grid
```

| The file | What happens |
|---|---|
| Still WebP | Imported |
| Animated WebP | Refused, with a reason |
| Raw with a good JPEG inside | Imported |
| Raw with a tiny, broken or missing JPEG | Refused, with a reason |
| Raw from a maker we do not cover | Refused as unsupported |

The catch: some cameras put only a small JPEG inside. Those photos look soft when enlarged, and the Detail panel shows both
sizes so that people can see why. Because the raw file is kept, sharper pictures can be made from it later.

The work goes in this order: WebP, telling raw files apart, importing and showing them, exports and backups, and last
Canon's CR3, which needs a small reader of its own.

## Goals

- A still WebP file imports like any other image. This part comes first, as a commit of its own that nothing later builds
  on, so it can be reverted alone.
- A camera's raw file imports as a still image. The Library stores the raw file byte for byte as the original, and beside
  it a **Camera picture**: the full JPEG that the camera put inside the file. The Camera picture is what the Library
  shows, measures, searches for Faces and edits.
- Covered: Canon CR2 and CR3, Nikon NEF, Sony ARW, Fujifilm RAF, Olympus ORF, Panasonic RW2, and DNG from any maker.
- A file that the Library cannot show properly is refused with a reason of its own. Today a Nikon NEF imports as a
  160 × 120 image, and nothing says so.

Out of scope:

- Decoding the sensor data (LibRaw). The stored raw files keep it possible later without a new import.
- Playing or showing animated WebP.
- Pairing a raw file with the JPEG shot beside it. They are two assets.
- Other makers' formats, such as Pentax PEF and Samsung SRW.
- The EXIF of a WebP in an edited export, which is a PNG without it.
- Repairing NEF files that were already imported as thumbnails. Purge them and import them again.

## Decisions

| Question | Decision |
|---|---|
| Animated WebP | Refused: "Animated WebP is not supported" |
| Where the Camera picture lives | Saved at import as a file of its own, never taken from the raw file at each view |
| Smallest Camera picture | 1280 pixels on the long edge (`ImageMeasurement.MEASUREMENT_BOX_SIZE`). Below it, or with none, the import fails: "No usable picture in the raw file" |
| Raw and JPEG of one shot | Two assets, with no special handling |
| Export of a raw asset | Without an Edit, the raw file. With one, a JPEG with the capture date, camera and location |
| Detail panel | Dimensions of the Camera picture, Raw dimensions where the file gives them, and the right File Type |
| Terms | **Raw original** and **Camera picture**, both in `CONTEXT.md` |

## What was measured

Eight public samples from raw.pixls.us, read with the library versions that Altitude uses:

| Sample | Import today | Camera picture | In the raw file |
|---|---|---|---|
| Canon 5D Mark III, CR2 | Cannot be decoded | 5760 × 3840 | 1.4 of 12.3 MB |
| Canon M200, CR3 | No reader | 6000 × 4000 | 3.1 of 17.6 MB |
| Nikon D750, NEF | Accepted as 160 × 120 | 6016 × 4016 | 1.0 of 18.0 MB |
| iPhone 12 Pro, DNG | Decodes | 4032 × 3024 | 5.2 of 29.2 MB |
| Fujifilm X-T3, RAF | Unsupported type | 4416 × 2944 | 2.8 of 27.3 MB |
| Olympus E-M1 II, ORF | No reader | 3200 × 2400 | 1.1 of 17.3 MB |
| Panasonic GH5, RW2 | Unsupported type | 1920 × 1440 | 0.7 of 24.2 MB |
| Sony A7 III, ARW | Cannot be decoded | 1616 × 1080 | 1.2 of 25.6 MB |

- Six of the eight Camera pictures carry no EXIF, so only the raw file says which way up they are.
- `metadata-extractor` knows CR2, CR3, RAF, ORF and RW2 by their signature. It takes the NEF for an ARW and the DNG for a
  TIFF. In those three, a directory with the photometric interpretation 32803 or 34892 marks sensor data.
- `metadata-extractor` reads nothing of use from the CR3.
- Finding the largest JPEG by its markers took at most 0.03 s a file.
- OpenCV 4.9 refuses animated WebP. `WebpDirectory` gives a WebP's size and says whether it is animated.

The outcomes come from running the libraries on the files, not from full imports.

## Tasks

### Group 1: WebP

One commit. Nothing in the other groups uses its code.

1. **Read a WebP's size from its metadata.** In `AssetService.getDimensionsAndDuration`, take the width and height of an
   `image/webp` file from `WebpDirectory`. ImageIO has no WebP reader, and that is the only step of an import that fails.
2. **Refuse animated WebP with its own reason.** Throw an exception of its own from the same place, with its row in
   `DropCause.of` as `Kind.Undecodable`, so that a scan does not try the file again until it changes. "Cannot decode
   image" would read as if the file were damaged.
3. **Add the reason to `docs/ui/user-facing-messages.md`.**

### Group 2: Recognize raw files

Merged alone, this group refuses every raw file, which already ends the thumbnail imports.

4. **Add `RawFormat`**, with each format's label and MIME type, and detect it by content alone: by signature where there is
   one, otherwise by the sensor data tag, and then by the DNG version tag or the camera's make. An ordinary TIFF stays a
   TIFF. `Asset.isRaw` follows from the stored MIME type, so the schema does not change.
5. **Use it in `MetadataExtractionService.detectAssetType`.** A TIFF with sensor data of any other maker gets a type that is
   not an image, and is refused as unsupported.
6. **Add `RawFile.cameraPicture(bytes)`**, which takes the largest complete JPEG in the file, replaces its EXIF with a small
   block made from the raw file's metadata (orientation, capture date, make, model, coordinates), and refuses a file whose
   largest is under 1280 pixels, cut off or missing. The refusal has its own exception and its own row in `DropCause.of`,
   as `Kind.Undecodable`.

### Group 3: Import and show raw files

7. **Give the stages the Camera picture.** `AssetWithData.bytes` answers it for a raw asset, so measuring, Faces and the
   Preview need no change of their own. The size, and the upright size, come from it too. Each stage takes it from the file
   again, as each decodes the image again today, so there is no new staged file to clean up.
8. **Store it.** Add `AssetImage.Camera(contentKey)`, a JPEG in a directory of its own, and write it in
   `AssetService.addPreview`. That is the last stage that reads the file, and `PreviewService` makes a missing one through
   the same method. The raw file goes through `FileStoreFlow` as it is.
9. **Delete and replace it wherever the Preview is.** `FileStoreService.purgeAssetById`, which discards also use; the old
   version in `ExternalAssetService.recordRefresh`; the new one in `SettleRefreshFlow`; and `CurrentImages.has`.
10. **Serve it from the content route.** A new data type with the access check of the original and the cache headers and
    content key of an unedited Preview.
11. **Show it in Asset detail and the Edit panel.** Point `view_image_detail_modal` and `detail-navigator.js` at it for a raw
    asset, since browsers cannot draw a raw file. It is in the store, so a raw External asset still opens in full while its
    drive is away. Downloading the original still says that it is unavailable.
12. **Edit it.** `AssetEditService`'s Auto-level and upright size, and `AssetService.bytesOfItsOriginal`, read the Camera
    picture for a raw asset.

### Group 4: Export, the Detail panel and backups

13. **Export an edited raw asset as a JPEG.** In `ExportService.rendered`, treat it as a JPEG with the extension `jpg`.
    `ExifCopy` takes the EXIF from the Camera picture and needs no change.
14. **Show both sizes and the right type in the Detail panel.** Record the sensor's width and height in the extracted
    metadata, show them as "Raw dimensions", leave the row out where the file does not give them, and take File Type from
    `RawFormat`.
15. **Cover it in Backups.** Add its directory to `BackupWriter`, leave it out together with the Previews, and have
    `ServerRestore` mark an asset for a new Preview where either image is missing.

### Group 5: CR3

Until this group is merged, CR3 files are refused.

16. **Read a CR3's metadata.** A small reader for the boxes in which Canon keeps the EXIF and GPS blocks, which hands each
    block to `metadata-extractor`. Bound every box length by the file, so that a damaged file can neither loop nor fill the
    memory.
17. **Accept CR3** in `RawFormat`.

### Group 6: Check and document

18. **Check real files by hand.** Import the eight samples and a portrait shot from each maker. Look at each in Asset detail,
    the Edit panel and an edited export. Portrait shots are the main risk: a camera may store its JPEG already turned, and
    only one sample was shot in portrait. Do not commit the files.
19. **Update the guides**: the stages and the content table in `docs/import.md`, the image kinds in `docs/backup.md`, and the
    new reason and row in `docs/ui/user-facing-messages.md`. Keep each guide within its size limit.

## Tests

Tests make their raw files in code, from a header, a sensor data tag and an embedded JPEG, as
`docs/testing-patterns.md` asks. Each is written first and seen to fail.

| # | Test | Suite | Task |
|---|---|---|---|
| 1 | Still WebP files, lossy and with transparency, import with the right size and a Preview | `ImportPipelineServiceTests` | 1 |
| 2 | Each format is recognized by its content, and an ordinary TIFF is not taken for a raw file | `RawFileTests` (new, unit) | 4, 5 |
| 3 | The largest embedded JPEG is taken, not the first | `RawFileTests` | 6 |
| 4 | A missing, too small or cut-off JPEG is refused with its own reason | `RawFileTests` | 6 |
| 5 | The Camera picture carries the raw file's orientation, date, camera and coordinates | `RawFileTests` | 6 |
| 6 | An imported raw file is stored byte for byte, with its Camera picture, and its Faces are found | `ImportPipelineServiceTests` | 7, 8 |
| 7 | A raw file dropped partway leaves no files | `ImportPipelineServiceTests` | 9 |
| 8 | A raw file rewritten in an External folder gets a new Camera picture, and the old one goes | `ExternalFolderRefreshTests` | 9 |
| 9 | The content route sends the Camera picture as a JPEG, with the same access rules as the original | `ContentViewControllerTests` | 10 |
| 10 | An edited raw asset exports as a JPEG with its details, and an unedited one as the untouched raw file | `ExportServiceTests` | 13 |
| 11 | A Camera picture that a restore did not bring back is made again | `ServerRestoreTests` | 8, 15 |
| 12 | A purge deletes the Camera picture | `PurgePipelineServiceTests` | 9 |
| 13 | A CR3's date, camera, coordinates and orientation are read | `Cr3Tests` (new, unit) | 16 |
| 14 | A damaged CR3 is refused and does not hang | `Cr3Tests` | 16 |

The refusal of animated WebP (task 2) has no test, by decision.
