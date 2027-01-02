# Larger Previews (384 px), made by a Migration

## Context

The grid shows a 200 px Preview, which looks soft on high-density screens. We add a 384 px image beside it. Existing assets get theirs during the Migration, before Altitude starts. New and changed assets get theirs at import.

Decided with the user:

- Made **before startup**, in a data step.
- Grid tiles keep their size. High-density screens load the 384 px image; the map, Curation, duplicates and Detail panel keep the 200 px one.
- A missing or undecodable original **stops the Migration**.

## Know before approving: a lost original can lock a server out

"Stop the Migration" has a cost that the earlier question did not spell out:

- Altitude stays offline until the file is readable again, so nobody can delete the broken asset in the app.
- Going back to the old build does not help: it refuses a database that is partly upgraded (`MigrationService.state`). The way back is the SQLite snapshot, or the admin's own PostgreSQL backup.
- A Server restore with `--skip-damaged` leaves originals out on purpose. If that Backup is from an older schema version, the next start stops at this step.

"Skip and log" avoids all three, and the fallback in part 3 would show the 200 px Preview. The switch is small: log and count the asset in part 2 instead of throwing. The plan below follows the "stop" answer.

## 1. The new image

- `models/AssetImage.scala`: add `LargePreview(fileKey)`, WebP, with its own kind `large-preview` in `Const.DataStore`. Add it to `allOf` and `madeOf`.
- `Const.AssetView`: add `LARGE_PREVIEW_BOX_PIXELS = 384`.
- `AssetService.addPreview`: make both sizes from one decode. For a Video, use the same frame for both. Import, refresh, new versions and `PreviewService` all go through here.
- Small photos are enlarged to fill the box, as the 200 px Preview does, so both sizes line up.
- Deleting: `FileStoreService.deleteUnused` lists kinds by hand, so add the new one. Callers of `allOf` need no change.
- Backups: add the kind to `STORE_DIRECTORIES` and `canBeMadeAgain` in `BackupWriter`.
- `ServerRestore.markWithoutPreview`: ignore the new kind for a Backup older than version 10, as the step makes those images. Otherwise every asset is marked as waiting for its Preview.

## 2. The Migration: version 10, one data step

No table changes, so `all.sql` and the script folders stay as they are. Register `DataStep("make-large-previews", …)` in `Migrations.scala`. Its message says that it reads every photo and video and can take hours.

**New file** `service/migration/LargePreviews.scala`, a `BatchedWork`:

- **Items:** assets in ID order, with the asset ID as the position. Each item covers every distinct `file_key` of the asset, because deleting the latest version makes an older one current again.
- **Left out:** assets that are purged (this includes Recoverable ones, which have no original), not fully imported, or in a deleted Library.
- **Batch:** a small fixed number of assets, rendered in parallel. Read the rows first on the step's own thread; workers touch only files. Size the pool with `ImportParallelism.resolve`.
- **Repeatable:** write to a temporary file, then rename. A repeated batch overwrites its own files.
- **On a bad original:** finish the batch, log every failed asset with its ID and path, then throw. The error and the page name no path.

Where it reads originals:

| Original | How |
|---|---|
| On This server | `StepContext.filesDir` with `FileStoreService.originalNameIn` |
| External folder | `external_folder.path` with `external_file.rel_path`, following no links, as `ExternalOriginals.fileAt` does |
| Object store | A client built from `StepContext.objectStores` |

Shared code to extract, so that the step uses no service:

- `VideoService`: move the choice of the Preview's frame into its companion, with the three Settings as parameters. The step reads them from `setting` and `setting_override`.
- `ObjectStoreService`: move the `S3Client` builder into its companion.
- `ExternalOriginals.fileAt`: move to its companion.

Object stores need two rules:

- Check the Library's marker (`<Library ID>/library.json`) against `system.server_id` before the first write. An outage or a wrong marker stops the step.
- **Exception:** after a Server restore `server_id` is empty, and an Admin can take the files over only once the app runs. Stopping would lock the server out, so skip these Libraries and log them. They keep the 200 px Preview.

Rendering uses `ImageUtil.makeImageThumbnail` with a literal 384 in the step, so that a later change of the constant does not change a shipped step.

## 3. Serving and the grid

- `ContentViewController`: serve `large-preview` through `keyedImage`. If the file is missing, answer with the 200 px Preview and `no-store`, so that no browser keeps the substitute.
- `Urls.Content` and `content-urls.js`: add the URL builder, with `?c=` like the others.
- `result_cell.scala.html`: add `srcset` (200w, 384w) and `sizes="200px"`, with a `data-srcset` for continuous scroll.
- The lazy loader (reads `dataSrc` from `constants.js`) and `repointImage` must set and clear `srcset` together with `src`. Otherwise a released cell keeps its image, or a new version shows the old one.

## 4. Docs

- `CONTEXT.md`: a term for the larger image, next to **Preview**.
- `docs/migrations.md`: only the rule about Object store Libraries after a Server restore, if the code cannot show it.
- `docs/ui/user-facing-messages.md`: the step's message.

## Order of work

Read the guides that the root `AGENTS.md` lists for these areas, and use the `make-migration` skill. Test first for server code.

1. The image, import, deletion and Backups.
2. The extracted helpers, with no change in behavior.
3. The data step.
4. Serving, then the grid.
5. Renumber `TestMigrations`, `schema-scripts/one-ahead` and `two-ahead`, `MigrationTests`, `StartupTests` and `MigrationServerTests`, as the app's own version becomes 10.

The working tree has unrelated Curation changes. Do this on its own branch from `trunk`; commit only when asked.

## Verification

Integration tests, on SQLite and PostgreSQL:

- A photo, a raw asset, a Video, an External asset and an older version each get a 384 px image, and `updated_at` does not change.
- A step stopped between batches resumes and finishes. A repeated batch gives the same files.
- A missing original and an undecodable one each stop the step; once the file is back, a retry finishes it.
- Recoverable assets and deleted Libraries are left out.
- Object store suite: images are written; an outage stops the step; a restored server skips the Library.
- Import makes both sizes; purge deletes both; a Backup and its restore keep both.
- A missing 384 px image is answered with the 200 px one and `no-store`.

Then:

- `make test-js`, `make lint`, and `make test` once at the end.
- Upgrade a scratch copy of a version 9 database with `make sample-images` photos, never the dev database. Time it, to put a measured figure in the release notes.
- In the browser at 1x and 2x density: check which image loads, continuous scroll, and a cell after its version changes.
