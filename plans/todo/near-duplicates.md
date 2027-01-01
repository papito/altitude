# Near-duplicates: find copies of a photo, keep the best one

## In plain words

Libraries fill up with copies: the original photo, a smaller one from a chat app, another from an email. Altitude will find them, show them side by side, and help you keep the best one.

**How copies are found.** After a photo is imported, Altitude compares it with the rest of the Library in the background. Quick checks go first, so the slow one runs only on likely matches.

```
 new photo ──► same shape? ──► similar fingerprint? ──► similar content? ──► compare the pixels
                  │ no               │ no                    │ no                   │
                  └──────────────────┴── not a copy ─────────┘             remember the pair
                                                                           and how alike it is
```

Each photo is checked once, and again only if its picture changes. Because Altitude remembers how alike two photos are, you can change how strict it is without checking everything again.

**What you see.** Triage and Browse say "There may be 12 sets of duplicates". The link opens a page with a box for each set:

```
┌───────────────────────────┐  ┌───────────────────────────┐
│ [ large: keep ] [ small ] │  │ [ large: keep ] [ small ] │
└───────────────────────────┘  └───────────────────────────┘
┌──────────────────────────────────────┐
│ [ large: keep ] [ medium ] [ small ] │
└──────────────────────────────────────┘
```

**What you can do.**

| You choose | What happens |
|---|---|
| Keep this one | The largest copy stays, or the one you pick. It gets the albums, Location and details that it lacks, and the other copies go to Trash |
| Not duplicates | Altitude never suggests those photos as copies of each other again |

You can undo both for an hour. Nothing is ever trashed without you choosing it.

**When it is off.** Without Triage, Altitude doesn't look for duplicates.

## Goals

- Find photos that are the same picture saved at another size or compression, across the whole Library.
- Tell the user how many sets there are, in the Triage summary and in a notice over Browse. Both open one Duplicates page.
- On that page, let the user either:
  - say that a set is **not duplicates**, so that it is never suggested again; or
  - **keep the largest copy**, give it what the others have and it lacks, and move the others to Trash.
- Both actions take several sets at once and can be undone.

Out of scope: crops, rotations, mirrored or edited copies, videos, External assets, and older versions of an asset.

Sources: the Trello card https://trello.com/c/KFbo41FY, with `measure.py` and `page.py` attached, the decisions below, and `plans/todo/near-duplicates-playground.html` for the look and the behavior of the page and the notices. Where they differ, the decisions win.

## Decisions

### Finding

| Topic | Decision |
|---|---|
| Rule | Aspect ratio within 1% (`abs(ln ratio) <= 0.01`), at most 4 hash bits apart, DINOv2 similarity of at least 0.96, then the pixel comparison |
| Limits | The first three are constants. The pixel limit is a Setting |
| What is stored | Every pair that passes the first three checks with a pixel score up to 20, whatever the Setting says |
| When | In the background, after an import or a change of the latest version commits. Never inside that transaction |
| How often | Once for each picture. A flag on the asset says that it still has to be checked |
| Existing assets | The flag starts as set, so they are checked once with no extra code |
| Missing hash or DINOv2 embedding | The asset matches nothing, and is not checked again |
| Triage off | No check and no Duplicates page. The flags stay, so turning Triage on catches up |

### Showing

| Topic | Decision |
|---|---|
| Sets | Built from the pairs on each read. No table of sets |
| Pixel limit | "Duplicate sensitivity", 0 to 20, 4 by default, with Library overrides. It filters on read, so a change needs no new check |
| RAW and JPEG | A pair of one raw asset and one that is not raw is hidden by default. A Setting with Library overrides shows it. It also filters on read |
| Uncertain matches | Hidden at the default sensitivity |
| Left out | Assets in the Trash, External assets, assets waiting for a check, and pairs in one Stack |
| Who sees what | Only the assets that the account may move to Trash. An asset it may not trash is in none of its sets or counts |
| Where | A page of its own, not a view of the results grid. Triage keeps showing triaged assets alone |
| Layout | Each set is a bordered box. Boxes share a row while they fit, and a box that does not fit moves whole to the next row. The boxes of a row stretch to fill its width. A set wider than the row wraps inside its box |
| Size of the previews | The largest copy of a set fits a 180 px box. Each other copy is drawn smaller, by the ratio of its dimensions to those of the largest, but never under 30% of the box, so that it can still be seen |
| Notices | They count sets, not photos, and are gone at zero. The Browse notice shows with Triage on |

### Acting

| Topic | Decision |
|---|---|
| Which copy is kept | The one with the most pixels, then the largest file. The user can pick another |
| Which copies go | Only those that match the kept one directly |
| Selecting sets | By a checkbox on each set, Shift-click or Shift-drag. Always whole sets, never single copies. No "Select all" |
| Several sets | "Keep the marked copies", "Take all largest" and "Not duplicates" act on the selected sets only. No "Accept all" until the limits are tested on other photos |
| "Take all largest" | Keeps the suggested copy of each selected set, also where the user marked another |
| Out-of-date page | The request names the kept asset and those to trash. The server refuses if they no longer match |
| Undo | One hour, like every other change. It also takes back what the merge added |
| Permissions | Whoever may trash the copies may accept the set, and the merge comes with it |
| "Not duplicates" | Kept for the pair of assets, also after a new version or a changed Setting. A third copy that arrives later can still show them together |

### Merging into the kept copy

"The others" are taken from the largest to the smallest.

| Data | Result |
|---|---|
| Albums | All albums of every copy |
| Location, Date Taken, GPS position | Its own, else that of the first other copy that has one |
| Custom field with one value | Its own, else that of the first other copy that has one |
| Custom field with several values | All values of every copy |
| Camera details | Each missing one filled in separately |
| Triage | If a trashed copy was sorted, the kept one leaves Triage |
| Folder | Its own. If it has none, that of the first sorted copy, else of the first copy with a folder |
| People, file name, versions, "Not duplicates" choices | Unchanged |

## Technical choices

- **Names.** "Duplicate" already means identical content in the code (`DuplicateException`, `CheckDuplicateFlow`). So the code says `NearDuplicate`, and the user reads "duplicates".
- **One worker for each Library, one photo at a time**, built like `FaceScanService`. One worker means that two checks never race. One photo at a time keeps memory low: a decoded 12 MP photo takes about 36 MB.
- **A run reads all hashes and dimensions once**, then takes every waiting asset. Reading them again for each imported photo would make a large import slow. The comparison is a plain loop over `Long.bitCount`. Hash bands are not needed: with the hashes in memory, one photo against 100,000 is well under a millisecond.
- **DINOv2 embeddings are read only for pairs that the hash found.**
- **Read pictures through `AssetService.readShown`**, which gives a raw asset's camera picture.
- **At most 100 pairs for each checked photo**, those with the largest assets first. Without a limit, 1,000 black frames would make about 500,000 rows.
- **A pair with a flagged asset is not shown**, as its picture has changed since the pair was measured.

## What the code showed

- **The card describes the pixel comparison slightly wrong.** `measure.py` shrinks *both* images to a longest side of 256 px, and resizes the second again only if the shapes still differ. Port the script. The limit of 4 holds only for that method.
- **A schema change needs version 9.** The project freezes older versions and `make check` enforces it, also with no data to protect.
- **The Trash action takes a whole Stack.** Use `LibraryService.recycleFrames`, as Curation does.
- **A second write of one asset row can deadlock on PostgreSQL.** So the kept asset's folder, Triage state, date, position and camera details go into one statement, and in the Undo too.

## Tasks

### Group 1: Schema and matching rule

Nothing uses it yet, so it can merge alone.

1. **Add the terms to `CONTEXT.md`.** They keep near-duplicates apart from identical files.
   - **Duplicate set**: Photos in a Library that show the same picture at different sizes or compressions, offered so that one is kept. _Avoid_: Sequence (different shots of a scene), Stack (which a person makes), Duplicate for a file with identical content.
   - **Copy**: A photo in a Duplicate set. _Avoid_: Version (of one asset), Frame.
   - **Dismissed pair**: Two photos that a person said are not duplicates. _Avoid_: Ignored, Hidden.
2. **Add schema version 9** with the `make-migration` skill, on both engines:
   - a table `near_duplicate_pair`: `repository_id`, `asset_id`, `other_asset_id`, `score`, `is_dismissed`. The two IDs are the key, the smaller one first, and both cascade with their asset. An index on `other_asset_id`.
   - a column `asset.needs_duplicate_check`, true by default, with a partial index like `asset_needs_preview`.
   - the rows of the two Settings of task 9.
3. **Add `NearDuplicateRule`**: the first three checks as a pure function, with their constants. `SequenceRule` stays as it is, because its owner and size conditions are deliberate.
4. **Add the pixel comparison** as a port of `cmp` in `measure.py`. It turns grey images into three channels first, as `ImageUtil.matFromBytes` can return one. An image with no whole 16×16 block matches nothing. It releases every `Mat`.
5. **Add `NearDuplicateDao`** and its line in `Daos`, `PostgresDaos` and `SqliteDaos`: the waiting assets, the hashes of all candidates, the embeddings of some, and the writes and reads of pairs. Check the query plans on both engines.

### Group 2: The background check

After this group, pairs are found and stored. Nothing shows them.

6. **Add `NearDuplicateCheckService`.** For each waiting asset, it finds candidates, skips pairs already dismissed, compares pixels, and then writes in one short transaction. That transaction locks the assets in ID order, stops if the checked picture has changed, replaces the asset's pairs that are not dismissed, and clears the flag.
   - If the Library's files are Unreachable, the flag stays.
   - If one file cannot be read, that pair is logged and skipped.
7. **Start the check where it is needed**:
   - after the commit of `IntakeService.completeImport` and of a changed latest version. `AssetDao.setLatestVersion` sets the flag again
   - when Triage is turned on, when a Library's files become Reachable, at startup and in the daily tasks
   - never while import is off. `Altitude.cleanup` stops it beside the face scan
8. **Show it as a background task**, with its class, icon and words, so that a long first run is visible.

### Group 3: Reading the sets

9. **Add the two Settings** in the Triage group, both for a Library: `duplicate.max_difference` (0 to 20, 4 by default, "Duplicate sensitivity") and `duplicate.match_raw` (off by default). The help says that higher values show more, less certain matches, and that a change applies at once.
10. **Add `NearDuplicateService.sets` and `count`.** They read the pairs that are not dismissed, apply the Settings and the rules under **Showing**, and join the pairs into sets. Each set names its suggested copy to keep, and each copy says which others it matches directly. Sets come in a stable order, and a page never splits one.

### Group 4: The two actions

11. **Dismiss.** `NearDuplicateService.dismiss` marks the pairs within each set, under the same asset permissions as accepting.
12. **Accept.** `NearDuplicateService.accept` takes a list of sets, each with one asset to keep and those to trash, and changes all or nothing:
    1. Take `lockTree`, then all assets with their Stacks, in one pass.
    2. Refuse with a 409 if a pair is no longer shown, or an asset is in two of the sets.
    3. Read what the copies have, then write the kept asset's row once.
    4. Trash the copies through `recycleFrames`, then add the albums, Location and field values through their services.
13. **Settle the lock order of accept.** Trashing takes People and memberships, and the merge then needs albums and Locations, which the order puts before memberships. So share-lock those right after the assets, and add the reason why this is safe to **Lock order** in `docs/concurrency.md`. If the PostgreSQL tests show a deadlock, change the order, not the retry.
14. **Undo and history.** Add a `LibraryChange` and a `HistoryAction` for each action, by the steps in `docs/library-operations.md`. The Undo of an accept restores the copies, and takes back only what the merge added and nobody has changed since. A kept asset that left Triage goes back there.
15. **Add the routes** `POST /api/duplicate/r/:repoId/dismiss` and `/accept`. They need Trash, Curate own or Curate all, and `AssetRules` checks each asset. Add `duplicate` to the paths of `Feature.Triage`, so they answer 409 while it is off. A request holds at most 100 sets.

### Group 5: What the user sees

16. **Add the Duplicates page**, `/r/:repoId/duplicates`, with the boxes described under **Showing**. Follow the "As planned" preset of the playground with two changes: "Boxes that fill the row" and "Smaller copies look smaller".
    - Each copy shows its preview, file name, dimensions, file size and folder, or "Triage". Its preview opens the asset in a new tab.
    - "Keep" marks the suggested copy and can be moved to another. A copy that does not match the kept one directly is marked as staying.
    - Each set has "Keep this one" and "Not duplicates". A bar has "Keep the marked copies", "Take all largest" and "Not duplicates" for the selected sets. With more than 100 selected, its buttons are disabled and it says why.
    - Shift-click anywhere on a set, previews included, selects or unselects the whole set and opens nothing.
    - Shift-drag adds every set that the box touches, and can start on a preview. Make `js/search-results/box-selection.js` reusable for this instead of copying it: it is tied to the results grid and the `selectedAssets` store.
    - After an action, the boxes go and the message offers Undo.
    - With Triage off, the page redirects to Browse.
17. **Add the notices.** Triage summary: "There are 12 sets of possible duplicates." Browse: "There may be 12 sets of duplicates in your Library." The Browse notice shows over the whole of Browse, not over a narrowed search. Each loads on its own, so results never wait for the count, and `afterChange` reloads them.
18. **Say it where Triage is turned off**: "Turning this off sorts everything in Triage and turns off duplicate detection. New photos go straight into the Library."
19. **Add all new words** to `docs/ui/user-facing-messages.md`.

### Group 6: Test on real photos, then document

20. **Skipped for now, by the user's decision: the sensitivity stays at 4 and can be changed in the Settings.** Import the new photos and check every set by eye. The limits were chosen on one Library, now gone. Record the number of sets, the false matches, the scores between 3 and 20, and the time taken. Change a limit only with the user's agreement.
21. **Document what the code does not show**: a short guide, `docs/near-duplicates.md`, with its row in `AGENTS.md`. It says that the pixel limit belongs to the exact method, why pairs up to 20 are stored, and why flagged assets are left out.

## Tests

Written first, on both engines unless stated. At most five for each file.

| File | Tests |
|---|---|
| `NearDuplicateRuleTests` (unit) | A table around each of the three limits; a missing hash or embedding matches nothing |
| `PixelComparisonTests` (unit) | Resized and recompressed copies score at most 4; a small local change scores above 4; a grey copy of a grey picture matches in three channels; an image too small for a block matches nothing |
| `NearDuplicateCheckServiceTests` | An import finds its copy and clears the flag; a new version replaces its old pairs but keeps a dismissed one; with Triage off nothing is checked, and turning it on catches up; an Unreachable Library keeps the flag; a picture changed during the check is not written |
| `NearDuplicateServiceTests` | A table of what is left out: Trash, External, one Stack, another Library, not permitted; both Settings change the sets with no new check; three copies make one set with the largest suggested |
| `NearDuplicateAcceptTests` | The merge table, with values missing, present and multiple; a sorted copy takes the kept one out of Triage, with the folder rules; a stale or indirect copy is refused and changes nothing; one asset that may not be trashed rolls back all sets; only the copy leaves its Stack |
| `NearDuplicateLockTests` (PostgreSQL) | Accept against an album's delete, against a Location's delete, and against a recycle of the same assets |
| `DuplicateControllerTests` | Dismissed sets do not come back; a malformed body or too many sets is a 400; Triage off is a 409, and the page redirects |

New rows in existing tables of tests: `RouteTableTests`, `UndoServiceTests`, `LibraryHistoryTests`, `RepositoryIsolationTests`, `SettingsServiceTests`, `FeatureControllerTests`, `RowColumnTests` and the migration tests.

Generate the copies in code from the fixtures. `BurstFrames.frame(0, scale)` already makes a resized copy. Add a JPEG quality and a local change. Never use the private photos or `pairs.pkl` in a test.

The page's layout and notices are checked in the browser, not by Scala tests.
