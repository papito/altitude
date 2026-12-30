# Asset versions

## In plain words

An asset becomes a pile of pictures. Everyone sees the one on top. The older ones stay underneath, and you can look at them whenever you like.

```
 version 3   edited in Altitude         ◄── the grid, search and exports see this
 version 2   uploaded from Photoshop
 version 1   the original, always kept
```

| You want to | What happens to the pile |
|---|---|
| Edit the picture | Done puts the edited picture on top |
| Use a file from another program | Your upload goes on top |
| Go back to an older version | It is added on top again, and nothing in between is lost |
| Get rid of the latest version | It is taken off for good. Only the top one can go, and never the original |

**What happens when something goes on top.** The app treats it like a new photo: it looks at it, finds the faces and makes the small preview. Only when all of that worked does the pile change.

```
 new picture ──► look at it, find faces, make a preview ──► all good? ── yes ──► on top
                                                                └────── no ───► pile stays as it was
```

**Who can do what:**

| | See the latest | See older ones and comments | Change the pile |
|---|---|---|---|
| With the Edit images Permission | Yes | Yes | Yes |
| Other Users | Yes | Yes | No |
| Guests | Yes | No | No |

Photos in External folders have no pile, so they can't be edited any more. Their files belong to you, and Altitude never writes there.

## Goals

From the request:

- Edit an image and save the edit as a new version on top.
- Upload a new version of an asset on top.
- Add an optional comment to a version.
- Explore the versions in Asset detail. The grid sees only the latest one.

The originals: today an Edit is saved adjustments over a file that never changes. Versions replace that. Each version is a file of its own, and no Edit exists without one.

## Decisions

| Topic | Decision |
|---|---|
| When an edit becomes a version | Every Done that changes something |
| What it stores | The full rendered picture. The sliders then start at zero on it |
| Upload | The same kind: a still image on a still image (raw included), a video on a video |
| Older versions | View, download, compare with the latest, make latest again |
| Make latest again | Adds the older version on top. Nothing in between is lost |
| Delete | The latest version only, for good. Never version 1 |
| External assets | No versions and no edits |
| Permission | Edit images covers adding, deleting and comments |
| Comment | One for each version, added or changed at any time in Asset detail. The upload dialog has a field too |
| Guests | See only the latest version, and no sign that others exist. Show original goes away for them |
| Faces | Kept with their people when the picture is the same. Otherwise found and matched again. The former Faces take part in the matching, so names usually carry over. A correction is lost if its Face was cropped away and the crop is then deleted |
| Search, Describe, Image quality, Curation | Follow the latest version. An edited asset stays in its Sequence |
| Date Taken and coordinates | The asset keeps its own. A new file only fills in what is missing |
| A file that is already another asset | The upload is refused, with a link to that asset |
| Before | In the Edit panel: the latest version without the unsaved changes. Elsewhere, Show original shows version 1 |
| Edit bar | Reset All goes, as Cancel then does the same. "Split View" becomes "Before/After", as the glossary has **Split view** for the People tab |
| Import off | No new versions, no delete and no Edit panel. Viewing, comparing, downloading and comments stay |
| Existing data | None to carry over. Saved Edits are dropped |

Smaller points, decided on the way:

| Topic | Decision | Why |
|---|---|---|
| Format of an edit | JPEG at quality 95 for JPEG and raw, else PNG, with the EXIF copied | The rules of today's export. Repeated edits of a JPEG lose a little quality |
| File name | Stays, with the extension of the latest file. A download of an older version adds its number: `IMG_1-v2.jpg` | |
| Duplicates | A file equal to any version of a live asset is already in the Library | Else a delete back to version 1 could leave two assets with one content |
| Library stats | Count the files of all versions | They take the space |
| Date Updated | Changes with the latest version, not with a comment | The picture changed |
| While a Done is saved | The Edit panel and the Edit bar are locked. Stepping to another asset is allowed | A second Done would apply the first adjustments twice |
| Undo in the Edit bar | Its steps end at a Done. Today it goes back past one | The former adjustments belong to another picture |
| The "Edited" badge | Becomes the version's number, such as "Version 3". None where there is only one, or for a Guest | An upload is no edit, and the number is what the list shows |
| A failed Done | Keeps the changes. If a newer version exists, they are dropped with a message, as today | They were made on another picture |
| Undo | None for versions | Deleting the latest version does the same |

## Out of scope

- Versions in the grid: a badge, a filter, a search by comment.
- Uploading versions of many assets at once, or matching files by name.
- Turning another asset into a version.
- Several comments on one version.

## How it works

**The `asset` row describes the latest version**, as it describes the only file today. Search, the map and Curation keep their queries. A new table, `asset_version`, lists all versions.

**A file has its content in its name**: `<asset id>-c<start of the checksum>.<ext>`, as Previews of External assets have today. Version 1 keeps the plain name of an import. So browsers can keep every file for good, a version made latest again shares its file with the older one, and a file is deleted once no version uses it.

**All changes take one path**, a sibling of the refresh of External assets. The request waits for its end, and if a step fails, nothing has changed.

## What it builds on

The branch `ui-update-details` changes the Edit panel: its actions move into an Edit bar over the photo, and Auto-level, the aspect choices and "Revert to original" are gone.

- **Merge it before group 3 starts.** Groups 1 and 2 touch none of its frontend, so they can start now. Group 3 rewrites the edit session and the bar's controls, and would conflict with it.
- **Keep Reset All until group 3.** With "Revert to original" gone, it is the only way back to the original while an Edit is saved adjustments.
- **It can't read Edits saved before it**, as they hold the removed keys `aspect` and `portrait`, which `EditRecipe.parse` refuses. Group 3 drops those rows. Until then, a dev database with saved Edits needs `make clear-db`.

## Changes

### Group 1: Store versions, and read them everywhere

Nothing visible changes: every asset has one version.

1. **Add schema version 8** with the `make-migration` skill. *Why:* every version needs its own facts, and the asset must say which is the latest.
   - `asset_version`, by asset and number: `file_key` (empty for the imported file), checksum, type, size, width, height, `source` (`import`, `edit`, `upload`, `restored`), `restored_from`, `comment`, `created_by_account_id`. An index on `(repository_id, checksum)`.
   - `asset`: `version`, `file_key`, and `stored_bytes` for the files of all versions. `version` joins the `asset_updated_at` trigger.
   - Each asset that is not External gets its version 1.
2. **Write version 1 as an import stores its asset** (`IntakeService.persistAndIndex`).
3. **Name originals, Previews and Camera pictures by `file_key`** in `FileStoreService`, for both kinds of Storage. The asset's ID stays first. *Why:* a purge deletes by it.
4. **Serve a version by its key** (`c=`). For a stored asset, no key means version 1, so every place that shows an asset passes the key, Curation too, which leaves it out today. A Guest gets a 404 for any file but the latest.
5. **Look for duplicates among all versions** of live assets: `getByChecksum` and `getContentHolders`. *Why:* imports, all scans and a restore from the Trash ask these two. A Watch folder deletes its source file on the answer.
6. **Count all files** in `StatsService`, `StatDao.reconcile` and `StatDao.breakdown`.
7. **List every version's file** in the Backup and the Server restore, and make missing Previews again for each. *Why:* a Backup would otherwise lack files without saying so.

### Group 2: Change the latest version

Routes and services only. Nothing in the app calls them yet.

8. **Add `VersionService` and `VersionPipelineService`**, with the stages of `RefreshPipelineService` and a completion of their own. `AssetWithData.refresh` gets a second case beside an External file.
   - The transaction locks the account, then the asset, checks that the latest version is the one the person saw, and writes the asset's row once.
   - One change of an asset at a time, until its unused files are deleted. Another gets a 409. *Why:* the same content can come back while its file is being deleted.
9. **Add upload, make latest, delete and comment**, each with a route behind Edit images. The first three go into `App.importRoutes`, so Import off leaves them out. An upload is streamed into staging. A delete names its version, so that a second press can't take the next one.
10. **Record them in the Library history**: uploaded, made latest, deleted, comment changed.

### Group 3: Edits become versions

The saved Edit goes, so the way back has to come in the same group.

11. **Have Done make a version**: `EditRenderer` at full size within `ExportService.renderSlots`, the encoding that the export has today, then the path of task 8. The history entry keeps the controls that were used. Refuse External assets.
12. **Change the edit session and the Edit bar**: lock both while saving, keep the changes after a failure, and start at zero, with no Undo steps, on the new version. The grid gets the new Preview.
   - The bar says "Saving…" in place of the number of pending edits. *Why:* the changes stay pending until the version is there, and the panel shows its own status only once nothing is.
   - Remove Reset All, and rename Split View to Before/After.
   - Replace the texts that no longer hold: "Saved · the original is untouched", and the "Edited" badge.
13. **Add the Versions section to the Detail panel**, newest first: Preview, number, how it was made, by whom, when, size and comment. The latest one has Delete, with a dialog that says it can't be undone. Guests don't get the section.
14. **Remove the saved Edit**: `asset_edit`, `asset.edit_rev`, `AssetEditService`, `AssetEditDao`, `EditRenderService`, the Display image, the render status, and what the refresh, export, backup, restore and Object store do for them. `EditRecipe`, `EditRenderer` and the parity vectors stay. If group 1 is on trunk by then, the drops are schema version 9, else they join version 8.
15. **Export the latest file as it is**, with no render.

### Group 4: Explore versions

16. **Show an older version on the stage** when it is picked. The Edit panel and Face highlights are off, as they belong to the latest. The toolbar's Download takes the version on show.
17. **Add a version bar**, with "Version 2 of 4", Compare and Make latest. It has the look and the place of the Edit bar, and shares its styles. *Why:* the Edit panel is off there, so the two never meet. Compare uses the divider of Before/After, with the older version left and the latest right, each fitted to the stage.
18. **Add "Upload new version"**, a dialog with a file and a comment. A refused duplicate links to the asset that has the file.
19. **Edit a comment in place** in the Versions section.
20. **Show original** shows version 1, and is not offered where that is the latest, or to a Guest.

Each group updates the guides and the glossary with its code: `docs/import.md`, `docs/image-edits.md`, `docs/concurrency.md` (**Lock order**), `docs/ui/detail.md`, `docs/ui/user-facing-messages.md`. In `CONTEXT.md`, **Version** and **Latest version** are there already. **Edit**, **Show original**, **Preview**, **Export** and **Date Updated** change with group 3 or 4, and **Display image** goes.

## Tests

Approved, with one test per case. Written first, and run on both engines.

**`VersionServiceTests`** (new)

1. An edit becomes the latest version: the asset's facts, files, stats and history.
2. An upload becomes the latest version, and the asset keeps its Date Taken and coordinates.
3. An upload fills in a missing Date Taken and missing coordinates.
4. A version made latest again shares its file with the older one.
5. A finished JPEG on a raw original, then deleted: the Camera picture is shown again.
6. An edit of a raw original starts from its Camera picture.
7. An upload on a Video.
8. Deletes lead back to version 1, and a shared file goes only with its last version.
9. Version 1 can't be deleted.
10. Refused, one test each: an External asset; an asset in the Trash; a video on a still image; the content of another asset; the content already on top.
11. Faces and people stay where the picture is the same.
12. A Face cropped away leaves the asset, and is found again after the delete.
13. A failure in the last step leaves the asset, its files and its stats as they were.
14. On two threads, one test each: a version against a recycle, a purge, an import of the same file, and another version.

**`VersionControllerTests`** (new)

15. Upload with a comment.
16. Change a comment.
17. Without Edit images: 403.
18. An asset of another Library: 404.
19. A Guest gets a 404 for an older version's file, and Asset detail shows no sign of it.
20. A change of a version that is no longer the latest: 409.
21. A second change while one is under way: 409.

**One test added to each of these:**

| File | Case |
|---|---|
| `ImportServiceTests` | A file equal to an older version is already in the Library |
| `WatchFolderDeletionTests` | Its source file is deleted only while a version holds the content |
| `LiveAssetsTests` | An asset stays in the Trash if one of its versions was imported again meanwhile |
| `PurgePipelineServiceTests` | No version's file is left |
| `StatsServiceTests` | Repaired stats count all versions |
| `ExportServiceTests` | The latest version, and one older version by its number |
| `BackupServiceTests` | Every version's file is in the Backup |
| `ServerRestoreTests` | All versions and their Previews are there after a restore |
| `ObjectStoreLibraryTests` | Add, share and delete a version's file |
| `ImportOffTests` | No route changes a version, and comments still work |
| `content-urls.test.mjs` | The URL of the latest and of an older version |
| `edit-session.test.mjs` | A failed save keeps the changes, nothing can be changed while saving, and no Undo goes back past a Done |

New routes get their rows in `RouteTableTests`. `AssetEditServiceTests`, `EditRenderServiceTests` and `render-status.test.mjs` go with their code, and `EditControllerTests` keeps what still applies. Groups 3 and 4 are also checked in the browser, in both themes, with a still image, a raw image and a Video.
