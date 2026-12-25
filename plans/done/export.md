# Export: download the Selection or a folder

## In plain words

Altitude can take photos in, but it has no way to give a set of them back. This plan adds a Download: pick some photos,
or point at a folder, and get copies on your computer. Nothing in the Library changes.

```
pick photos ─▶ Tools ─▶ Export ─┐
                                ├─▶ the Export dialog ─▶ Download ─▶ your computer
a folder's ⋯ menu ────▶ Export ─┘
```

You choose two things in the dialog: whether to keep the folders, and how the files arrive.

| | Separate files | Zip | Tar |
|---|---|---|---|
| **Export files**: everything together | up to 25 | yes | yes |
| **Export tree**: in their folders | no, a browser cannot make folders | yes | yes |

The server never builds the archive on its own disk. It hands each photo to your browser as it reads it:

```
next photo ─▶ can it be read? ── no ──▶ write its name down
    ▲               │ yes                       │
    │               ▼                           │
    │          was it edited? ── yes ──▶ draw it with its edits, at full size
    │               │ no                        │
    │               ▼                           ▼
    └──────── copy it as it is ─────▶ into the download

after the last one: add NOT EXPORTED.txt, if any name was written down
```

So even a huge Library starts to download at once and needs no spare room on the server. The price is that the browser
cannot say how much is left, and a broken connection means starting again.

## Goals

As stated at the start of the work:

- Commit `f2259864` added the Tools menu and its first tool. Add Export to it.
- Export operates on the Selection only. With nothing selected it is not available, as the Tools menu is not shown.
- Export opens a dialog with two options, Export files and Export tree, and for each how to download: plain, as a zip or
  as a tar.
- Export tree does not download the images flat. They mirror the folder layout of the Library, and an archive keeps the
  folder tree when it is unpacked.
- Assets of the root folder go under "root", which in an export is at the top level with the other top-level folders.
- Each folder has Export in its context menu too, the root folder included. It opens the same dialog.
- All of this works in Triage as well.

In the glossary's terms, settled during the session: an **Export** is a copy of assets downloaded to the user's computer.
On the Selection it is a **Batch op**.

## Decisions

Each was put as a question during the planning session.

| # | Question | Decision |
|---|---|---|
| D1 | What is a plain download of a tree? | There is none, as a browser's download makes no folders. Export files offers plain, zip and tar; Export tree offers zip and tar. |
| D2 | How many assets can a plain download take? | Up to 25. Above that it is disabled, and the dialog says why. |
| D3 | What does an edited photo export as? | With its Edit, rendered at full size. Every other asset is an exact copy of its original. |
| D4 | In what format? | A JPEG as a JPEG of quality 95, anything else as a PNG. A JPEG whose Edit leaves transparent areas becomes a PNG. |
| D5 | What metadata does an edited photo keep? | The original's EXIF, with the orientation and the pixel size corrected. No color profile, since the app renders an Edit as sRGB. Library data, such as a shifted date, is not written into any file. |
| D6 | Who can export? | Everyone who can see the assets, Guests included. There is no Permission for it. |
| D7 | What does a folder's Export take? | The folder and every folder below it. The root folder's takes the whole Library. |
| D8 | Where does the tree start? | At the top of the Library, always: `Travel/Paris/IMG_1.jpg`, also where only `Paris` is exported. |
| D9 | How does an archive reach the browser? | It is streamed as it is made. Nothing is stored on the server, and there is no percentage and no resuming. |
| D10 | What if an original cannot be read? | It is skipped, and `NOT EXPORTED.txt` at the top level of the archive names it and says why. The file is there only if something was skipped. The dialog says beforehand how many are known to be unreadable. |
| D11 | What does the dialog open on? | What fits where it was opened: Export tree with zip from a folder's menu; Export files from the Selection, plain for one asset and zip for more. The last choice is not remembered. |

## The dialog

Settled in the playground, [export-dialog-playground.html](export-dialog-playground.html). This is what it looks like for a
Selection of 50 assets, 2 of them on a drive that is away:

```
┌──────────────────────────────────────────────────────────┐
│ Export                                                 × │
├┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┤
│ 48 assets, 403.2 MB                                      │
│                                                          │
│ 3 edited photos will include their edits.                │
│ 2 assets can't be read right now and will be left out.   │  ← in the warning color
│                                                          │
│ What to export                                           │
│ ┌─────────────────────────┐ ┌──────────────────────────┐ │
│ │ (•) Export files        │ │ ( ) Export tree          │ │
│ │     All files together, │ │     Files in their       │ │
│ │     without folders     │ │     Library folders      │ │
│ └─────────────────────────┘ └──────────────────────────┘ │
│                                                          │
│ Download as                                              │
│ [ Separate files (off) |      Zip      |      Tar      ] │
│ Separate files are limited to 25 assets.                 │
│                                                          │
│ Saves as Family 2026-12-23.zip                           │
├──────────────────────────────────────────────────────────┤
│        [ Cancel ]                  [ Download ]          │
└──────────────────────────────────────────────────────────┘
```

- Export files and Export tree are two cards side by side, each with a line that explains it.
- The plain format is called "Separate files". Where it is not possible it is disabled, with the reason under the toggle:
  "Separate files are limited to 25 assets." or "Export tree needs zip or tar."
- "Saves as" names the archive, and is not there for separate files.
- The button is labeled "Download". The title and the menu items are "Export".
- The box is 36rem wide in all. `--modal-content-width` is the width without the padding, so it is set to 33rem.
- The number and the size are of what will be exported, without the unreadable assets. The size is that of the originals.
- Where nothing can be exported the dialog is one sentence, with no field and no button.
- The dialog closes as the download starts, and the Selection stays as it was.

## Rules for names

| Case | Result |
|---|---|
| Two assets of one name in one directory | The second is `IMG_1 (2).jpg`. Names that differ only in case, or in how their characters are encoded, count as one, by the **Name key** |
| A character that Windows does not allow, a trailing dot or space, a reserved name such as `CON` | Made safe with `_` |
| A top-level folder is named "root" already, in any case | The assets of the root folder go in `root (2)` |
| An edited asset that changes format | The new extension: `scan.tif` is `scan.png` |
| The archive of a folder | `Paris.zip` |
| The archive of the Selection or of the root folder | The Library's name and the date: `Family 2026-12-23.zip` |

## Assumptions to confirm at review

Decided without a question, each easy to change:

- **No Export in the Trash.** The Trash has no Tools menu, and `BatchOp.actsIn` refuses the op there.
- **Triaged assets follow what is on show.** In Triage an export takes triaged assets alone. In Browse it takes them
  while "Show triaged items" is on, as a folder's count does. A Guest never gets one.
- **Archives are not compressed.** Photos and videos barely shrink. A tar is a plain `.tar`.
- **An Edit that cannot be rendered** exports as the original, as the app shows it, and `NOT EXPORTED.txt` lists it under
  "Exported without its edits".
- **`NOT EXPORTED.txt` is the last entry written**, since a stream cannot go back. It is at the top level all the same.
- **A file that breaks off while it is read**, as when a drive is unplugged, is listed as incomplete. The rest goes on.
- **No limit on exports at once.** Each holds one request thread until it ends. `docs/READINESS.md` gets an entry.
- **Export is disabled on an empty folder**, as "Search here" is.

## What the code says today

- Nothing exports, and nothing writes a zip or a tar. `docs/READINESS.md` lists the gap under **Library and media** and
  proposes a streamed ZIP64 export.
- The Tools menu is in `includes/batch_ops`, for Edit metadata alone. A Guest can pick assets, but its bar has no buttons,
  and `RequestContext.selectsAllIn` gives it no Select all.
- `BatchOpForm.wholeSearch` and `namesPickedAssets` read what an op acts on. A folder with all below it is a search with
  a `folderId`, and one with no `folderId` is the whole view. So a folder's Export needs no reader of its own.
- `LibraryService.onMatching` is for writes: it opens a write transaction and takes the tree's lock. An export only reads
  and must use neither.
- `BatchController.confirmDialog` is `@requireMember()`, which refuses a Guest, so Export cannot open its dialog there.
- `AssetService.openOriginal` is the one way to read an original, External or not. `ExternalFolderService.unreadable`
  says in one statement which originals the last scan could not read.
- `EditRenderer.render` takes no long edge as full size. Its output is 8-bit BGRA.
- **`decorators.compress` gzips every answer that is neither an image nor offers ranges**, so it would gzip an archive.
- **An answer's body is written after the decorators are done**, when `RequestContext` is cleared already. What writes the
  archive has to bind the Library and the account itself (**Thread handoffs**, `docs/concurrency.md`).
- `@formPost` limits a body to 64 KB, which is about 1,700 asset IDs.
- Nothing on the classpath writes a tar. `commons-compress` does, and brings `commons-lang3` with it.

## Changes

Groups run in this order. Each can be reviewed and merged alone, and nothing is visible to a user before group D.

### A. What an export holds

1. **`BatchOp.Export`**, with no Permission, refused in the Trash by `actsIn`. It is not one of the `Confirmed` or
   `Counted` types, as its dialog is its own. `RouteTableTests` expects `@requireLogin()` alone for an op with no
   Permission. *Why: the Selection's forms, their refusals and the views are then those of every other op.*
2. **`ExportService.contents(...)`** answers what an export holds, for picked IDs or a search: each asset's ID, name,
   folder path, size, whether it is edited and whether it is unreadable. It is one read-only transaction, resolves the
   scope as `LibraryService.count` does, reads in chunks, and leaves out recycled assets and, for a Guest, triaged ones.
   A Describe search is refused as for the other ops. *Why: the dialog and the download must agree on what is taken, and
   no transaction may stay open while a download runs.*
3. **`ExportNames`** (`core/util/`), pure: turns those contents into paths by **Rules for names**, flat or as a tree, and
   names the archive. *Why: every rule on names is in one place that a unit test covers without files.*

### B. The edited photo as a file

4. **`ExportService.editedFile(asset)`** renders the Edit at full size with `EditRenderer.render(original, recipe, None)`,
   and encodes it by D4. `ImageUtil` gets `encodeJpeg(image, quality)`; `encodePng` is there. It answers none where the
   Edit cannot be rendered, or where an External original is no longer the one the Edit was made on. *Why: the Display
   image is a WebP of at most 3840 px, so it cannot stand in.*
5. **Carry over the EXIF** (D5): the original's EXIF block goes into the new file, a JPEG's APP1 segment or a PNG's `eXIf`
   chunk, with the orientation set to 1 and the pixel size to the new one. A block that cannot be read is left out, with
   a WARN. *Why: without a date an edited photo sorts wrongly in every other app.*
6. **Limit the renders.** An export renders one photo at a time, and all exports together hold no more slots than
   `editRenderParallelism`; one with no free slot waits. A `Throwable` costs that photo its Edit, not the server
   (**The render queue**, `docs/image-edits.md`). *Why: a full-size render holds a whole photo in floats in memory.*

### C. The download

7. **Declare `commons-compress`** in `build.mill`, for tar and zip. The JDK's `ZipOutputStream` cannot state a file's size
   ahead of its bytes, and macOS then unpacks nothing after a file over 4 GB. *Why: a tar's long names and files over 8 GB,
   and ZIP64 that every system reads, are not worth writing by hand.*
8. **`ExportStreaming`** (`core/routes/`), a `geny.Writable` over the contents: opens each original as its turn comes,
   copies it through a buffer, closes it, and writes `NOT EXPORTED.txt` last if there is anything to list. It binds the
   context it was made in. A tar states an entry's size first, so a file that comes out shorter is padded to it and
   listed. A client that goes away ends it at DEBUG, as in `RangeStreaming`. It logs the start and the end of an export at
   INFO, with the numbers exported and skipped. *Why: memory use stays flat whatever the size of the Library.*
9. **`ExportController`**, `@requireLogin()` alone, checking the view by `refusedView`:
   - `POST /htmx/export/r/:repoId/dialog` answers the dialog, for the Selection in either form, or for a folder.
   - `POST /export/r/:repoId/archive` answers the archive as an attachment. It is a form's own post, not htmx's, since
     the browser itself has to receive the file. Its `@formPost` takes a larger body, for a long list of IDs.
   - `GET /export/r/:repoId/file/:assetId` answers one file as an attachment, edited or original, for separate files. An
     asset the account does not see is a 404 (`visibleOnly`).
   - A tree with separate files, or more than 25 of them, is a 400. The URLs are in `Urls.Export`.
10. **Leave archives out of `compress`.** Mark the answer so that the decorator passes it through, and let
    `RangeStreaming.contentDisposition` say `attachment` as well as `inline`. *Why: gzip over an archive costs a core for
    the whole download and saves nothing.*

### D. The dialog and its openers

11. **`htmx/export_dialog`** as drawn under **The dialog**, in the general modal. The cards are the account form's
    `.type-card`: move their rules from `pages/users.css` to `core.css` as a shared class, with a specimen on the style
    guide page. The format is a `.toggle-group`. *Why: one look for one kind of control.*
12. **`js/fragments/export.js`** keeps the format possible for the chosen card, shows the reason and the archive's name,
    and starts the download. An archive's form posts into a hidden frame, so that a refusal does not replace the page but
    shows in the snackbar. Separate files start one after another, spaced out, each by a link of its own.
13. **The Tools menu for everyone.** In `includes/batch_ops` the menu loses its Permission, Shift Created Date keeps Edit
    metadata, and Export is under it. `RequestContext.selectsAllIn` is true for every account outside the Trash. The op
    joins `Const.batchOps`, and `startBatchOp` starts it, through `openWhileOnShow` like the rest.
14. **Export in every folder's ⋯ menu**, for every account, the root folder's and an External folder's included, below
    "Search here". It asks for the dialog with the folder's ID and the page's `viewVals()` and `triagedVals()`.

### E. Words and guides

15. **The dialog's words** go in `docs/ui/user-facing-messages.md`, after a pass of the `fix-english` skill over them.
16. **The guides**: Export in the tables of `docs/ui/batch-ops.md` and in `docs/library-operations.md`; who sees Tools,
    Select all and a folder's menu in `docs/ui/pages.md`, whose "the menu's only option" for a Guest is then wrong; the
    routes in `docs/requests-and-access.md`; the export's render in `docs/image-edits.md`; a section in
    `docs/guide.draft.md`. `CONTEXT.md` has its terms already.
17. **`docs/READINESS.md`**: the export entry becomes done, and what is left of it, XMP sidecars, stays open. New: an
    export holds a request thread until it ends, with no limit on how many run.

## Tests

Approved during the planning session. Written before the code in groups A to C; group D is checked in the browser.

| File | Test |
|---|---|
| `unit/ExportNamesTests` | A tree mirrors the folder path from the top of the Library, with the root folder's assets in `root` |
| | `root (2)` where a top-level folder is named "Root" |
| | Names that clash in one directory are numbered, by case and by encoding, flat and in a tree (table-driven) |
| | Names that Windows refuses are made safe, and a name made safe that then clashes is numbered (table-driven) |
| `integration/ExportServiceTests` | A folder's contents hold every folder below it and nothing recycled; the root folder's hold the whole Library |
| | Triaged assets are taken by view and by `triaged`, and never for a Guest, also where it names one by ID |
| | An External asset whose file is gone is told as unreadable |
| | An edited JPEG exports at full size as an upright JPEG with the original's date and GPS position; with transparent corners, and from a PNG, as a PNG |
| | An Edit that cannot be rendered exports the original and says so |
| `controller/ExportControllerTests` | A zip and a tar of a tree unpack to the expected paths, with the originals byte for byte, and are not gzipped (table-driven) |
| | A file that goes between the dialog and the download is skipped and named in `NOT EXPORTED.txt`; with nothing skipped there is none |
| | The dialog opens on what D11 says, for a folder, one asset and several, and offers no separate files for 26 |
| | A tree of separate files, 26 of them, a search of the Trash and a Describe search are refused (table-driven) |
| | A Guest exports what Browse shows it, and gets a 403 for Triage and a 404 for a triaged asset's file |
| Existing | `RouteTableTests` rows for the three routes; `SearchResultsControllerTests` for Select all of an account with no Permission; `batch-op-dialog.test.mjs` and `folder-menu.test.mjs` for the op and the menu item |

By hand, in the browser:

- 25 separate files all arrive, in Chrome, Firefox and Safari. Set the spacing by this: Chrome may drop some beyond
  about 10 that start at once.
- A zip with a file over 4 GB, and one of more than 65,535 files, opens in macOS Archive Utility and in Windows Explorer.
- An export of a large Library keeps the server's memory flat, and one that is cancelled closes its files.
- The dialog in both themes and in a narrow window, by keyboard alone.

## Out of scope

- XMP sidecars, and any Library data written into the exported files.
- Exports made on the server first, with progress or resuming.
- Export of an album, a Location or a Person from its own menu. Select all in its results does the same.
- Export of assets in the Trash.
