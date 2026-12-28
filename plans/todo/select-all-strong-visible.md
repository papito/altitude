# Select all, strong matches only, or visible

## In plain words

Today one button selects everything a search found. This plan adds a button for "only what I can see". When you search by describing a photo, it also adds one for "only the good matches".

```
Any search:        Select:  [All]  [Visible]
Describe search:   Select:  [All]  [Strong matches only]  [Visible]
```

| You press | You get | Asks before acting? |
|---|---|---|
| All | Everything found, even what you have not scrolled to | Yes |
| Strong matches only | Everything above the "Weaker matches" line, even what you have not scrolled to | Yes |
| Visible | The photos on your screen, if at least 80% of the preview shows | No, you can see them all |

Each press replaces what was selected before. A button that would make no difference is hidden.

**Why a Describe search is special.** A normal search is a yes/no question, so the server can safely ask it again when you act. A Describe search is a ranking with a cutoff, and a new photo can push another one out. So the server writes down the list when you press the button, and that list is what you act on.

```
Normal search:    press All ──► remember the question ──► ask it again when you act
Describe search:  press All ──► write down the list   ──► act on that list
```

## Goals

- For all results, filtered or not, offer two ways to select: all of the results, or the visible ones.
- Visible means every preview at least 80% inside the visible part of the results.
- Where every result is already on screen, do not offer Visible. All does both jobs.
- For a Describe search offer three: all, strong matches only, and visible. Strong matches only never selects a Weaker match.
- Keep a hard limit of 100 assets for Curate Selected.

## Decisions

### What each button selects

1. Each button replaces the Selection, picks made by hand included.
2. **All** outside a Describe search is unchanged: it holds the search and its Exclusions, not IDs.
3. **All** and **Strong matches only** in a Describe search pick a fixed list of assets, read from the server at the press. The "Describe result limit" Setting bounds it (1,000 by default, 10,000 at most). There are no Exclusions: unpicking an asset only takes it off the list.
4. **Visible** picks assets as if by hand. The 80% is of the thumbnail, without the metadata strip. What the title, the toolbar, Triage's row or a stuck group header covers is off screen.
5. A Stack's cell selects its Stack, as a click does. An asset with a cell under several Locations is picked if any of its cells is visible, and counts once.

### When a button shows

6. All three show only where Select all may show today (`RequestContext.selectsAllIn`).
7. **Visible** is hidden while every match is loaded and on screen, while no preview is 80% visible, and on the map layout. This follows scrolling, resizing and changes to the grid.
8. **Strong matches only** is hidden where there are no Weaker matches.
9. A hidden button keeps its room, so the toolbar does not shift.
10. Ctrl/Cmd+A, or the account's own key, is All everywhere, now in a Describe search too. There are no new shortcuts.

### What follows

11. An op on All or Strong matches only is always confirmed first, by a dialog with the number of assets. The Selection carries a mark for this. The mark stays when assets are unpicked, and goes when the Selection is emptied or replaced.
12. An op on Visible runs as it does on assets picked by hand.
13. While the mark is on, Curate Selected is offered, and Stack and Unstack are not.
14. Curate Selected refuses more than 100 assets with the warning it has today, and keeps the Selection. The page and the server already do this (`Const.Curation.MAX_SELECTION`), so nothing changes here.

### Words

| Button | In a narrow pane | Tooltip |
|---|---|---|
| All | All | Select all results ({keys}) |
| Strong matches only | Strong | Select strong matches only |
| Visible | Visible | Select visible results |

"Select:" stands before the buttons and names their group.

## How it works

**The list of a Describe search.** A new read-only route takes the search on show and answers the ID of each match, with how many assets its Stack hides. The page needs that number for "{n} selected, {x} more in stacks", as most of these assets have no cell to read it from. The route ranks once, in one snapshot, and reads the parts that the grid shows (`DescribedPart`): both for All, `Nearer` for Strong matches only.

**The dialogs.** `BatchController.confirmDialog` counts picked assets only for a purge, a restore, a date shift and a change of fields. It learns to do so for the other ops, with the same dialogs and the same rules for External assets and Stacks. The submits of a recycle, a sort and the two removals read only a search today, so they learn to read `assetIds` too.

**Long lists.** Three dialogs send picked IDs in a GET (`requestPickedAssetsDialog`): Move to folder, Add to album and Add to location. 1,000 IDs are about 37 KB of URL. A marked Selection asks for them by the POST route instead.

**After an op.** `removeAssetsFromGrid` lowers the total only by assets that have a cell. After an op on a marked Selection the page searches again, as it does after Select all.

## Tasks

Group 1 can be merged alone and changes nothing on screen. Groups 2 and 3 each need nothing but `trunk`. Group 4 needs groups 1 and 2, and is best after group 3.

### Group 1: The server lists a Describe search's matches

1. **Read the IDs of a Describe search's matches** in `SearchService`, for all or for the strong ones, each with the number its Stack hides. Use the ranking, the limits and the parts of `describedInParts`. *A second definition of "strong" could disagree with the header in the grid.*
2. **Add the route** that answers them. It reads its search with `searchNamedIn`, refuses one with no description, and gets its URL in `Urls` and its row in `RouteTableTests`. *`searchNamedIn` already refuses a Guest a view it does not see.*

### Group 2: Every op can be confirmed on picked assets

3. **Count picked assets as a search is counted**: how many the op takes, how many External assets stay, and how many Stacks hide. *The dialog has to give the same number whichever way the assets were selected.*
4. **Answer the dialog for picked assets** in `confirmDialog` for a move, a recycle, a sort, the two removals and the two adds, with the target chosen or still to be chosen. Let `BatchOpForm.fieldsBesidePickedAssets` allow the target, and nothing else of a search. *This is what "ask first" needs, and the dialogs exist already.*
5. **Read `assetIds` in the submits** of a recycle, a sort and the two removals, and call the services that act on picked assets today. *These routes accept only a search.*
6. **Check the largest list**, 10,000 IDs, against the request body limit in `decorators.scala`, from the dialog to the submit. *The Setting allows that many.*

### Group 3: Visible

7. **Add a module that finds the visible thumbnails** under `js/search-results/`. Keep its arithmetic free of the DOM, and take the covered height from what `sticky-offsets.js` measures. It also says whether every match is on screen: no further page, no folded page, and each thumbnail visible. *One place decides both what Visible picks and whether it shows.*
8. **Let the Selection store replace its picks** with a given list, and use that for Visible. *Nothing replaces the picks in one step today.*
9. **Turn Select all into the group of buttons** in `includes/search_results`: All and Visible, with their events and tooltips. Measure the widths in `toolbar-steps.js` again. *The control gets wider.*

### Group 4: All and Strong matches only in a Describe search

10. **Mark the Selection** in the store when All or Strong matches only picks it, and keep the hidden counts that came with the list. *The mark decides between running and asking.*
11. **Offer both buttons in a Describe search**, and send the key there too. Show that the list is on its way, ignore further presses until it lands, drop it if other results have landed, and keep the old Selection if it fails. *The list takes a request, and Select all elsewhere takes none.*
12. **Ask first for a marked Selection** in `startBatchOp`, by the POST route, and in Triage's sort button, which decides for itself. *One place then covers buttons, menus and drops.*
13. **Search again after an op on a marked Selection.** Carry the mark in the success detail, since something else may be selected by the time the answer comes. *The total and the grid would be wrong otherwise.*
14. **Hide Stack and Unstack** in `includes/batch_ops` while the mark is on. *They have no confirmation.*
15. **Check in the browser**: narrow panes, both themes, scrolling and resizing, Location grouping, Stacks, the Trash, Triage, a Guest, an op by drag and drop, and Curate Selected with 100 and 101 assets.

### Group 5: The guides

16. **Update the guides**, each in the change that makes it wrong: **Selection** and **Select all** in `docs/ui/wiring.md`, **The toolbar** in `docs/ui/results.md`, the table of ops in `docs/ui/batch-ops.md`, **Picked assets or a whole search** in `docs/library-operations.md`, **Ways in** in `docs/ui/curation.md`, and the words in `docs/ui/user-facing-messages.md`. *They say that a Describe search has no Select all and that these ops never ask on picked assets.* `CONTEXT.md` is already updated.

## Tests

Write the server's tests first (red, green, refactor).

| Suite | Test |
|---|---|
| `DescribeSearchTests` | All lists every match: past the first page, within the search's filters, and no further than the result limit |
| | Strong lists exactly the matches above the "Weaker matches" header, and every match where that Setting is 0 |
| `SearchResultsControllerTests` | The route refuses a search with no description, and a view the account cannot see |
| `BatchControllerTests` | For each op that gains a confirmation, the dialog over picked assets gives their number and target, and its submit changes only those assets (one table-driven test) |
| `BatchOpFormTests` | Picked assets sent with a search are still refused, but for the album or Location a removal needs |
| New, visible cells (`make test-js`) | A thumbnail 80% visible counts and one 79% visible does not, what the sticky headers cover is off screen, and not everything is on screen while a page is left to load (table-driven) |
| `selection.test.mjs` | All, Strong matches only and Visible each replace the Selection. The mark survives unpicking an asset, and goes when the Selection is emptied or replaced |
| `select-all.test.mjs` | In a Describe search the key asks for every match, and an answer that comes after the results changed is dropped |
| `batch-op.test.mjs` | An op on All or Strong matches only asks for its dialog, and one on Visible runs at once |

Two existing tests state the old behavior and change with it: "Select all uses the total when a Batch op is available in the view and is absent from Describe results" (`SearchResultsControllerTests`) and "Every operation that supports picked assets distinguishes them from a search, and the others reject them" (`BatchControllerTests`).
