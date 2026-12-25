# Stacks: several assets shown as one

Source: [Idea of a Set](https://trello.com/c/2SN4PHsW/1064-idea-of-a-set). Planned on trunk `6b2631d9`. Built as
planned, but for the points in **What the build changed**.

## In plain words

You shot five nearly identical photos. You want to keep all five and see one. You put them in a **Stack** and one of them,
the **primary**, stands for the rest in the grid, with a small "5" on it.

```
Grid today            Grid with a Stack         Asset detail, → key
[a][b][c][d][e][f]    [a ⧉5][f]                 members hidden:  a → f
                                                members shown:   a 1/5 → b 2/5 → … → e 5/5 → f
```

| You do | What happens |
|---|---|
| Move, trash, sort, tag with an album or Location, shift or export the primary's cell | All five go. The bar says "1 selected, 4 more in stacks" first |
| Search for someone who is only in photo c | c shows by itself. Nothing is ever hidden without its primary beside it |
| Trash the Stack, look in the Trash | Five separate photos. Restoring them makes the Stack again |
| Trash only the primary, in Curation | The next photo becomes the primary |

Each asset remembers "I am under asset X", or nothing. The grid skips assets that are under something, and the indexes that
the grid already reads carry that note, so it stays as fast as today.

## Goals

The card's text:

> Imagine you are curating, but you don't want to delete a similar image, but you also don't want it to pollute the grid.
>
> You can choose to collapse multiple assets into a Set, with the set having a primary image. That image is what is shown in the grid.
>
> When cycling through details, user can see that the image is part of a set, how many are there, and the x of y counter.
>
> User can toggle the cycle mode, Show set members or hide, them. If Show, user sees details when cycling. If not, the non-primary members are skipped.
>
> Pay special attention to index usage and performance

## Decisions the user would notice most

| # | Decision | Recommended | Alternative |
|---|---|---|---|
| D1 | The name | **Stack**. "Set" is taken: a Curation set is the frames being compared, and Asset detail already reads "View set of 5" | Set, as on the card. Curation's word would have to change |
| D2 | What an operation on a Stack's cell takes | **Every asset in it**, with the number said before and after | The primary alone. The next one would then pop up in its place |
| D3 | Which assets can be stacked | **Those in one folder**, all in Triage or all out of it | Any. Folder counts would stop adding up, and a move would split Stacks silently |
| D4 | A search that finds a hidden asset but not its primary | **Shows the hidden asset by itself** | Never shows it. A person who is only in hidden frames would then have no photos |
| D5 | The Trash | **Shows each asset by itself**; a restore puts the Stack back together | Folds there too. A purge would delete assets that nobody saw |
| D6 | Stepping in Asset detail, until the user picks | **Hidden members are skipped**, as in the grid | Shown |

## What the build changed

| Planned | Built | Why |
|---|---|---|
| A key on `stack_primary_id` alone, `ON DELETE SET NULL` | A key on the Library and the primary, with no delete action. A purge takes the pointers off first | The database itself refuses a primary of another Library, and no action writes rows out of lock order |
| `asset_stack` led by the primary | Led by the Library | The key no longer needs it the other way round |
| A recycle by ID takes the tree's turn | It takes none. It locks, looks for assets stacked meanwhile, and locks anew if there are any. Curation's recycles do take it | A test holds that a recycle never waits for the tree. Curation's hand a Stack on, which no other writer may count on meanwhile |
| A `StackDao` | Methods of `AssetDao` | They read and write `asset` alone |
| Curation's close removes the hidden frames' cells | It searches again | The cells do not tell what a Stack hides |
| Curation's Undo unstacks the frames | It puts back the Stacks that they were in | An Undo should leave what was there before |

## Design

### Data model

One nullable column on `asset`, no table:

```sql
-- The primary of the Stack that hides the asset; NULL for a primary and for an asset in no Stack. An asset in the Trash keeps
-- it, for its restore to put the Stack back together
stack_primary_id CHAR(36) DEFAULT NULL,
CHECK (stack_primary_id <> id),
FOREIGN KEY (repository_id, stack_primary_id) REFERENCES asset (repository_id, id)
```

- A Stack is a primary and the live assets that point to it. With no pointer left there is no Stack, so a Stack of one
  cannot exist and needs no cleanup.
- The key has the Library, so no asset can name a primary of another one. A purge clears the pointers before its delete.
- `stack_primary_id` stays out of the `asset_updated_at` trigger's columns. Stacking arranges assets, as an album add does,
  which does not stamp them either.

**The invariant.** A live asset that points to a primary is in the same folder and the same Triage state as that primary,
and the primary is live and points to nothing. It lets Browse, Triage and a folder fold with an index-only test, and keeps
folder counts additive. Every writer that changes one of these goes through one pure rule (`StackRule`).

### What the grid leaves out

`SearchQueries.matching` gets the fold, so every page, count, map point and whole-search operation has it at once:

- Nothing folds in the Trash (`is_recycled` not bound to false), or when `SearchQuery.foldsStacks` is off.
- The view alone, or with a folder: `stack_primary_id IS NULL`.
- With a filter that can tell members apart (Search text, a metadata value, people, albums, Locations, either date range):
  `stack_primary_id IS NULL OR NOT EXISTS (the primary matches the same search)`. The inner search is the same function
  over the same query, without `exceptIds`, `bbox`, `subset` and `described`:
  - without `exceptIds`, or excluding a primary would hand its members to the operation;
  - without `bbox` and `subset`, so the map's cells and the Triage summary agree with the grids they open;
  - without `described`, as a ranking folds its candidates before it ranks them.

### Measured on the built code, SQLite

Timed through the services that the pages call, in a test that was not kept: 400,000 assets in one Library, 32,000 of them
hidden in Stacks of three, 1,500 bytes of metadata or more on four in five rows, and a Scene embedding on one in four. Best of
five runs, in ms, on a machine that was busy with other work, so small differences are noise. "Without the fold" is the same
search with hidden assets shown, over the same indexes.

| Read | Without the fold | With it |
|---|---|---|
| Date Imported, first page and capped total | 6.7 | 5.8 |
| The same, after a cursor | 3.8 | 3.6 |
| Grouped by day | 116 | 118 |
| Sorted by file size | 945 | 870 |
| Exact count of Browse | 64 | 68 |
| One folder, page and total | 7.3 | 6.6 |
| A Person in 1 of 10 assets | 305 | 315 |
| An album of 10,000 | 141 | 160 |
| One year of Date Taken, exact count | 1.7 | 20 |
| **Text search**, a word in 1 of 10 assets | 302 | 352 |
| Text search, a word in 1 of 100 | 79 | 77 |
| Text search by Relevance, 1 of 10 | 325 | 362 |
| **Describe search**, best 1,000 | 969 | 856 |
| Describe search, sorted by date | 1,914 | 1,689 |

What a filter costs more is a look at the primary of each hidden match: about 10 µs each. The year is the worst case here, as
the seed's Stacks are spread over 20 years and every one of its 1,600 hidden matches is looked up and shown.

| Lookup | ms |
|---|---|
| Stack sizes for a page's 50 cells | 0.4 |
| Assets of one Stack, in order | 0.1 |
| Lock 50 cells with all their Stacks | 6 |
| Hidden assets under a whole search: of Browse (32,000), of a Person, of a text | 134, 38, 66 |

**Unproven.** Nothing was run on PostgreSQL: not its plans, not its locks, not the new tests that only run there.

### Measured before the build, SQLite

600,000 generated assets, 500,000 in the measured Library, 8% of them hidden in Stacks of five, rows of about 10 KB, run on
the app's own SQLite (sqlite-jdbc 3.51.2) after `ANALYZE`. The statements are hand-written in the shape that `SearchQueries`
renders, not its own output. Best of four runs, in ms. "Column in no index" is the same test with today's indexes.

| Read | Today | Column in no index | `IS NULL`, new indexes | `NOT EXISTS`, new indexes | Index read |
|---|---|---|---|---|---|
| Date Imported, first page and capped total | 0.6 | 2.5 | **0.5** | 0.9 | `asset_search_created`, covering |
| The same, after a cursor | 0.1 | 0.1 | **0.1** | 0.1 | the same, seeks to `created_at<?` |
| Grouped by day, with day counts | 0.1 | 0.1 | **0.1** | 0.1 | `asset_search_date_taken`, covering |
| Sorted by file size | 286 | 301 | **280** | 313 | `asset_search_created`, then the table and a sort, as today |
| Exact count of Browse | 13 | 273 | **15** | 61 | `asset_search_created`, covering |
| Folder counts | 54 | 331 | **55** | 102 | `asset_search_date_taken`, covering |
| Triage page; Triage count | not timed | not timed | **0.1; 0.3** | not timed | `asset_triage_created`, covering |
| One folder, page and total | 0.4 | 0.4 | **0.4** | 0.5 | `asset_folder` |
| Person in 1 of 10 assets, page and total | 122 | 123 | 122 | **123** | `face_02`, then the primary by ID |
| Album of 10,000, page and total | 18 | 16 | 17 | **21** | `album_asset_01`, then the primary by ID |
| One year of Date Taken, exact count | 1.1 | 19 | 1.3 | **2.9** | `asset_search_date_taken`, covering |
| Map viewport | 1.9 | 20 | **2.1** | 3.6 | `asset_geo`, covering |

Bold is the form that the plan uses. In every `NOT EXISTS` plan the primary is found by
`SEARCH p USING INDEX sqlite_autoindex_asset_2 (id=? AND repository_id=?)`, and only for a hidden asset. The seed also shows
why D4 matters: one person's 2,000 assets all happened to be hidden, and `IS NULL` alone found none of them.

| Lookup | ms | Plan |
|---|---|---|
| Stack sizes for a page's 50 cells | 0.1 | `asset_stack`, covering |
| Members of one Stack, in order | 0.1 | OR of the ID index and `asset_stack` |
| Lock 50 cells with all their Stacks | 0.2 | the same OR, one statement in ID order |
| Hidden assets under a whole search of Browse (39,040) | 45 | `asset_stack`, then each primary by ID |
| The same count driven from the matches (`IN`) | 1,376 | don't write it this way |
| Hidden members per album, every album | 49 | `asset_stack`, then `album_asset_02` twice |

**Indexes.** All in both `all.sql`:

- Carry `stack_primary_id` as the last column (PostgreSQL: in `INCLUDE`) of `asset_search_created`,
  `asset_search_date_taken`, `asset_triage_created`, `asset_triage_date_taken` and `asset_geo`. It is NULL for most assets:
  the first two grew by 2.5 MB of 55 and 1.8 MB of 68. Without it an exact count costs about 18 times as much.
- New `asset_stack (repository_id, stack_primary_id, is_recycled, id) WHERE stack_primary_id IS NOT NULL`: sizes, members,
  the locks, and the key's check on a delete. 4 MB for 48,000 hidden assets.
- `asset_folder`, `face_02`, `album_asset_*` and `location_asset_*` serve as they are. A folder reads the table for its
  assets today, so the new column costs nothing there.

**To check on PostgreSQL.** `IS NULL` on an `INCLUDE` column is a filter within an index-only
scan, and `OR NOT EXISTS` should be a correlated subplan that runs for a non-NULL pointer only. The risks to check with
`EXPLAIN` are a hashed subplan that reads every match, and the `OR` of the lock not becoming a bitmap OR.

### What counts as one item

| Number | Counts |
|---|---|
| Results total, group headers, Triage summary, map cells, folder counts | Cells: a Stack is one |
| Album and Location counts in the explorer | Cells: memberships, less those whose primary is in the same album or Location |
| Nav counts, Library statistics, the Trash | Every asset, as today: they are about what the Library holds |
| Dialogs and messages of an operation | Every asset it takes, and how many of those are hidden |

`StatsService` does not change.

**Operations.** The IDs of a request name cells. An operation on a primary takes its live members too, in the one statement
that locks its rows (`id IN ids OR stack_primary_id IN ids`), so nobody has to expand IDs beforehand:

| Operation | On a primary | On a member shown by itself |
|---|---|---|
| Move, Move to Trash, Sort | The whole Stack | That asset alone, which leaves the Stack |
| Album and Location adds and removals, Date shift, Export | The whole Stack | That asset alone |
| Purge, Restore | Exactly the assets named: the Trash folds nothing | The same |
| Curation's recycles | Exactly the frames named, as each was on show | The same |

How the user is told: the badge on the cell, "1 selected, 4 more in stacks" in the bar, the number in every dialog over a
whole search, and the number in the message afterwards. Move to Trash on picked cells still runs without a dialog, as it can
be restored. The Exclusions keep an excluded primary's members out.

### Life cycle

| Event | Result |
|---|---|
| Stack picked assets | Two or more, up to 500 with those already hidden. The first picked is the primary, unless a picked cell is a Stack already: then the first such cell's primary stays, and all join it. This is also how assets are added and Stacks merged |
| Make primary | Every pointer to the old primary, those in the Trash included, and the old primary itself point to the new one |
| Remove from stack | A member's pointer is cleared. For the primary, the next member takes over |
| Unstack | Every pointer to the primary is cleared, those in the Trash included |
| The primary leaves alone: a Curation recycle, its External file gone or moved | The first of those that stay, in the Stack's order, becomes the primary |
| Members leave alone | A move or a sort clears the pointer. A recycle keeps it for the restore |
| Restore, a move out of the Trash, the return of a Recoverable asset | The pointer is kept if the primary is live, or comes back in the same call, at the same place, and is still a primary. Otherwise it is cleared |
| A restore leaves the primary in the Trash as a duplicate | Its members come back unstacked |
| Purge | Marking an asset clears its pointer. The delete clears pointers to it |
| An External folder's files move | Those that end in the primary's folder stay. The others leave the Stack |
| Duplicates, Edits, Date shift | Each asset has its own. Stacking does not touch them |
| Assets of another Library | An unknown ID, so a 404 |
| Backup, Server restore | Nothing to do: the column is in the database copy, and PostgreSQL's keys are built after the rows are loaded |

The Stack's order is the primary, then by Date Taken with undated assets last, then by ID. The counter and stepping use it.

**Permissions.** Organize may stack any asset. A Curate Permission may stack the triaged assets it may curate. An operation
on a Stack checks every asset that it takes, so Curate own is refused if a member is someone else's. Guests see the badge,
the counter and the toggle.

**Locks.** Every Stack writer takes the tree's turn (`FolderService.lockTree`), and then its rows in one pass in ID order.
Move, sort, restore, External moves and whole searches already take it, and Curation's `resolve` and `recycle` do now, after
`lockSequences`. A recycle by ID takes none: once it holds its rows it looks for assets that were stacked under them
meanwhile, and if there are any gives the locks back and takes them all anew. Two people who stack overlapping assets
therefore take turns, and the second one joins the first one's Stack. Each row is written once: the rows an operation takes
have their pointer set in the operation's own statement, and only those that stay behind are written apart.

### How a Stack differs from a Sequence

| | Sequence | Stack |
|---|---|---|
| Made by | The import | A person |
| Lives | In Triage, until sorted or resolved | Until a person ends it |
| Means | "Compare these" | "Show one of these" |
| Hides anything | No | Yes |
| Stored as | An ID that its members share | A pointer to the primary |

Reused: a column without a table, the partial index, the badge's look, Curation's write lifecycle and its sealed Undo. A
Sequence cannot be the store, as it is cleared by a sort. An asset can be in both. A Stack made in Curation takes its frames
out of their Sequence as Keep all does, so the set does not come back.

### Asset detail

- **Toolbar.** A toggle with the `fa-layer-group` icon and "2 of 5" beside it, hidden for an asset in no Stack. Its title
  reads "Show stack members" or "Hide stack members". Shortcut `s`, which is free on Asset detail and the Edit panel.
- **Preference.** `showStackMembers` in `Const.localStore.assetDetailView`, off by default, as the panels' state is kept:
  per browser, not per account.
- **Stepping.** The grid's cells stay the source. With members shown, a primary's cell opens into its members: → goes
  through them and then to the next cell, and ← enters the previous Stack at its last member. A member that has a cell of its
  own (D4) is one step. The asset's JSON and fragment carry `stack: { primaryId, ids }`; stepping back into a Stack reads the
  primary's JSON once to learn its last ID.
- **Turning it off on a member** leaves the member on show. The next step goes on from the Stack's cell.
- **Detail panel.** A "Stack" row with **Make primary**, **Remove from stack** and **Unstack**, for whoever may stack the
  asset. The grid is searched again once Asset detail closes, not under it.

### The grid

A badge at the top left of the thumbnail, beside the External asset's eye when both show: `fa-layer-group` and the number of
assets, on the same solid ground as that badge. It is always rendered, `hidden` where there is no Stack, so a script only
fills it. A screen reader hears "Stack of 5 assets". Colors and sizes come from the existing marker variables.

## Tasks

### Group 1: Store Stacks and fold them in every search

No page can make a Stack yet, so nothing changes on screen.

1. **Schema.** The column, its key and check, the five wider indexes and `asset_stack` in both `all.sql`, with their
   comments. `AssetRow`, `Asset`, `FieldConst`. Extend **Schema guards** and the single-reference test in
   `RepositoryIsolationTests`.
2. **`StackRule`**, pure: given the live rows of some Stacks and where each asset is going, it says which movers lose their
   pointer and which asset takes over for those that stay.
3. **`StackService`**: `stack(ids)`, `makePrimary(id)`, `remove(id)`, `unstack(ids)`, `stackOf(asset)`, `sizesOf(ids)`. `AssetRules.requireStack`. `Const.Stack.MAX_ASSETS = 500`. Register both in `Altitude`.
4. **The fold** in `SearchQueries.matching`, with `SearchQuery.foldsStacks` and `forPrimary`. `todoMasks` reads unfolded, or a
   member that has a cell of its own would lose its TODO row.
5. **Counts.** `SearchService.countHidden`, driven from `asset_stack`. Album and Location `getAll` leave out folded
   memberships by one grouped read, not one read for each membership.
6. **Plans.** `SearchPlans.atScale` assertions on both engines for Browse, the day grouping, the count, Triage, a person,
   text, and `countHidden`. Where PostgreSQL picks another shape, fix the spelling in the dialect.
7. **Docs:** `docs/search.md` (the fold in **Do** and in a section of its own, **Search indexes**), `docs/database.md`,
   `CONTEXT.md`.

Tests:

- `StackRuleTests` (unit, one table): the primary stays, leaves alone, leaves with all, leaves with some; a member leaves.
- `StackServiceTests`: stacking picks the primary and merges Stacks; mixed folders, mixed Triage, over 500 and another
  Library's ID are refused and change nothing; Make primary, remove and unstack; who may stack.
- `StackSearchTests`: pages, groups, totals and folder counts agree with the fold, over a cursor that falls inside a Stack; a
  person, text or album that matches a member alone shows it; the Trash folds nothing; an excluded primary keeps its members
  out; the plans.

### Group 2: Every operation keeps Stacks whole

8. **Lock with the Stack.** `getAssetsToMove`, `getAssetsToRecycle`, `getAssetsToSort` and `getAssetsToShift` lock live
   members with their primary in one statement. Exact variants for Curation, a folder's deletion and External folders also
   lock those that stay, for the takeover.
9. **Move and sort** clear the pointers that `StackRule` names, in their own one write of the row.
10. **`LiveAssets.leave` and `rejoin`**: the takeover on the way out; on the way back the pointers to keep, decided in Scala
    from the locked rows and bound to the statement that brings them back.
11. **Turns.** Curation's `resolve` and `recycle` take the tree's turn before any row. A recycle by ID locks, looks again and locks anew.
12. **External folders.** `placeExternalAssets` and `removeExternalAssets` go through the rule.
13. **Purge.** Marking clears the pointer. `lockPurged` locks the rows that point to the asset in the same pass, or the key's
    delete action would take them out of order.
14. **Albums, Locations, Export** and the counts of their dialogs take a primary's members.
15. **Docs:** `docs/library-operations.md`, `docs/concurrency.md` (the lock table), `docs/external-folders.md`.

Tests:

- `StackOperationsTests`: a recycle of a cell takes all and a restore rebuilds the Stack; a restore of members alone, or
  beside a duplicate primary, leaves nothing hidden; a move and a sort of a cell, and of a member alone; an exact recycle of
  the primary hands over; album, Location, date shift and export take all.
- `StackExternalTests`: the primary's file goes and comes back; files move with and without it.
- PostgreSQL lock-order tests (`contend`): stack and recycle; Make primary and move; a purge's delete and a restore.
- A shared check, `requireStacksHold`, run after each test of these suites: every live pointer names a live primary at the
  same place that points to nothing.

### Group 3: Stack and see it in the grid

16. **Routes** under `api/stack/r/:repoId`: stack, unstack, make primary, remove. Rows in `RouteTableTests`.
17. **The badge** in `htmx/result_cell`, its size read in one statement a page and only for pages that hold a primary.
18. **Tools menu.** "Stack" for two picked cells or more and "Unstack" for picked cells that have a badge. Neither is offered
    after Select all, as with Curate Selected. After Stack the members' cells leave through `afterChange` and the badge is
    filled. After Unstack the search runs again.
19. **The Selection** notes the hidden number of each cell as it is picked, for "1 selected, 4 more in stacks".
20. **Dialogs over a whole search** count hidden assets and say so.
21. **Docs:** `docs/ui/results.md`, `docs/ui/batch-ops.md`, `docs/ui/user-facing-messages.md`.

Tests: `StackControllerTests` (stack and unstack, a refusal's message, the gate, a dialog's count over a whole search with a
Stack in it); `selection.test.mjs` (the label over picks, unpicks and Select all).

### Group 4: Step through a Stack in Asset detail

22. **The data**: `stack` in both answers of Asset detail, for primaries and members.
23. **Stepping** as a DOM-free module, `js/search-results/stack-walk.js`: given the Stack, the asset on show and the
    preference, it says which asset or cell is next. `detail-navigator.js` asks it before it looks for a sibling cell.
24. **The toolbar** counter and toggle, shortcut `s` in `Shortcuts`, `SHORTCUTS.md` and the panel's key legend.
25. **The Stack row** in the Detail panel with its three actions, and the search on closing.
26. **Docs:** `docs/ui/detail.md`, `docs/ui/user-facing-messages.md`.

Tests: `stack-walk.test.mjs` (both directions, both modes, the toggle turned off on a member, a member with its own cell);
`StackControllerTests` gains the JSON's `stack`. Browser check at port 40127: an image and a Video in one Stack, a folded page
between two Stacks, both themes.

### Group 5: Stack from Curation

27. **`CurationService.stack(primaryId, ids, sequenceId)`**: Keep all and `StackService.stack` in one bounded transaction. Its
    sealed Undo puts back the Stacks that these frames were in, and their Sequence.
28. **The button** "Stack under {file name}", shortcut `s`, beside Keep all. The focused frame becomes the primary, whatever
    the Picks. It ends the set as Keep all does, and the close searches the grid again.
29. **Docs:** `docs/sequences.md` (**Outcomes**), `docs/ui/curation.md`, the user guide's Curation part.

Tests: `CurationServiceTests` gains three: stacking takes the set out of the queue, its Undo restores both, and a frame of
another account is refused under Curate own. `curation-writes.test.mjs` gains the outcome.

Before the PR: `make lint`, `test-unit`, `test-sqlite`, `test-js`, and the focused controller tests. The coordinator's full
suite is the first run on PostgreSQL, and the only proof of the locks and of PostgreSQL's plans.

## Left out

- Stack or Unstack after Select all, and automatic Stacks from Sequences.
- Expanding a Stack inside the grid, and a filter for "stacked".
- Stacks across folders, or across Triage and the sorted Library (D3).
- A badge that opens the Stack. The cell opens Asset detail as ever.
- Stepping through a Stack opened from a map pin or a URL: Asset detail does not step from those today.
- Curate Selected on a Stack compares its primary alone. Unstack it first to compare the members.
- A primary recycled alone and restored comes back unstacked. So do frames that were in an earlier Stack, after the Undo of
  a Stack made in Curation.

Accepted gaps, each small:

- A hidden asset's Triage to-dos are not counted.
- The map does not plot a member with a position if its primary has none.
- A Location's pin on the map does not count a member whose primary is outside that Location, though a search of the Location
  shows it.
- In a Describe search a primary is ranked for its Stack, so a member that fits better is not found by it.

## Assumptions

- Nobody has data yet: the schema is edited in place.
- Hidden assets are a minority. The cost of the fold grows with them, not with the Library.
- "Members" in the card's toggle are the non-primary assets.
- Any asset can be stacked, a Video or an External asset too.

## Glossary updates

Add to `CONTEXT.md` with Group 1:

> **Stack**:
> Assets that a person put together so that the grid shows one of them, the primary, for all. They are in one folder, and all
> in Triage or all out of it. An asset is in one Stack at most. A Batch op on the primary's cell takes every asset in the
> Stack. The Trash shows each asset by itself.
> _Avoid_: Set (a Curation set is the frames being compared), Group, Burst, Collection.
>
> **Primary**:
> The asset that stands for its Stack in the grid. Where a search finds others in the Stack but not the primary, they are
> shown themselves.
> _Avoid_: Cover (a Person's), Main, Top, Key photo.
>
> **Hidden member**:
> An asset in a Stack other than its primary, while the primary is among the results.
> _Avoid_: Child, Duplicate, Collapsed asset.

Sequence and Bundle keep "Stack" under _Avoid_, with "(a person makes a Stack)" added. **Batch op** gains Stack and Unstack.

## Grilling session

1. **What is it called?** Stack. The card says Set, but `CONTEXT.md` has Curation set, Curation's code and guide say "set"
   throughout, and Asset detail links to "View set of 5". A Stack is also what photo tools call this.
   *Others:* Set, and rename Curation's word across the modal, two guides and the glossary; Group, which is a grid grouping.
2. **How is membership stored?** A pointer to the primary on the asset. One column answers "is it hidden" and "under what",
   a Stack of one cannot exist, and a hidden asset without a primary cannot be stored.
   *Others:* a `stack` table with `stack_id` on the asset, which needs a join or a second flag to fold and can disagree with
   itself; a shared ID and a primary flag, as Sequences have, which allows a Stack with no primary or two.
3. **How does the grid skip members cheaply?** The column joins the indexes that the grid reads. Measured above: 15 ms for an
   exact count, against 273 ms without.
   *Others:* partial indexes over `stack_primary_id IS NULL`, which would double the largest indexes, as the Trash and
   operations need the unfolded rows too.
4. **What if a search matches a member and not its primary?** Show the member. The user must never lose an asset, and the
   check costs one primary-key probe for each hidden match.
   *Others:* hide it always, which lost all 2,000 assets of one person in the seed; show the primary instead, which shows a
   photo that does not match what was asked for.
5. **Then why not use that test everywhere?** It would do, at 61 ms for 15 on the exact count and 102 for 55 on the folder
   counts, which every explorer refresh reads. The view and the folder cannot split a Stack, so they don't need it.
   *Others:* one form for all, simpler by one branch.
6. **May a Stack span folders?** No. A folder's count is the sum of its subfolders' counts, and a Stack across two of them
   would be one item in the parent and two below. Similar shots are nearly always together, and most stacking happens in
   Triage.
   *Others:* allow it with a correction for each common ancestor; move the assets to the primary's folder unasked, which
   changes more than was asked for and cannot be done to External assets.
7. **What does an operation on a primary do to its members?** It takes them. The cell stands for all of them, and anything
   else splits the Stack: moving the primary alone would leave four assets in the old folder.
   *Others:* the primary alone, with the next one taking its place in the grid; ask each time.
8. **Should Move to Trash ask first when a Stack is picked?** No. The bar and the badge say how many, the message says how
   many went, and a restore rebuilds the Stack. Today it asks only after Select all.
   *Others:* the Batch op confirmation whenever something hidden is included. It is a small addition if the user wants it.
9. **What does the Trash show?** Every asset. A purge is final, so it must never take an asset that was not on show, and its
   confirmation stays bound to what was counted.
   *Others:* fold there and expand on purge and restore.
10. **What becomes of the Stack in the Trash?** The pointer stays, as a Sequence's ID does and as albums are kept aside.
    *Others:* clear it, simpler, but a mistaken trash and restore would lose the user's work.
11. **Who takes over when a primary leaves alone?** The first in the Stack's order. Image quality scores must not be compared
    (`docs/sequences.md`), so "the best one" is not available.
    *Others:* end the Stack, which floods the grid again.
12. **What serializes Stack writes?** The tree's turn. Move, sort, restore and whole searches hold it already. Only recycles
    do not, and they look again instead (**What the build changed**). One lock cannot be taken in the wrong order with itself.
    *Others:* a turn of its own, which every one of those operations would then have to take as well; row locks alone, which
    miss a member that joins between the read and the lock.
13. **Which picked asset is the primary?** The first picked, and an existing Stack's primary stays. No extra dialog, and Make
    primary corrects it.
    *Others:* a dialog to choose; the newest.
14. **In Curation, which frame?** The focused one, named on the button. It is always there and always visible.
    *Others:* the only Pick, which leaves the button dead with none or several.
15. **Do group headers and totals count cells or assets?** Cells, as the results' total and Select all are about what the
    results hold. The nav and Library statistics count assets, as they are about what is stored.
    *Others:* both numbers in the toolbar, which is noise in every Library without a Stack.
16. **Where is the Show or Hide preference kept?** In the browser, beside the state of Asset detail's panels.
    *Others:* on the account, which holds only shortcuts today.
17. **Does ← enter a Stack at its end?** Yes, or stepping back would skip what stepping forward showed. It costs one small
    read.
    *Others:* land on the primary.
