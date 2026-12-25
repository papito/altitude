# Library: Statistics

## In plain words

Settings gets a new page, **Library: Statistics**, that tells you what the current Library holds.

- The top table opens at once. It shows numbers Altitude already keeps: how many assets are sorted, in Triage and in the
  Trash, and how large their originals are.
- The tables below it are counted when you open the page, and appear a moment later: images and videos, file types, years
  taken, and how many originals stay in External folders.

```
Open the page ──► kept numbers (instant)
       └────────► one count over the Library's assets ──► four breakdowns
```

| Account | Sees the page |
|---|---|
| Admin, User | Yes |
| Guest | No: a Guest sees Browse alone, and the numbers include Triage and the Trash |

## Goals

From the Trello card [Repo stats](https://trello.com/c/gqYvboEE/1134-repo-stats): a page for Settings → "Library:
Statistics" that shows whatever statistics are available for assets. Decided in the Inbox: the kept numbers plus
breakdowns by images and videos, file type, year taken, and External folders.

## Tasks

### Group 1: Count the breakdowns

1. **Count the live assets once, grouped.** Add `StatDao.breakdown()` and `StatsService.getBreakdown`: one statement over the
   Library's completed assets that are neither recycled nor purged, grouped by media type, MIME type, year taken and
   whether the asset is External, each group with its count and bytes. A model in `core/models/` adds the groups up into
   the four breakdowns. One statement, so all four agree and the assets are read once. Test first, in `StatsBreakdownTests`.

### Group 2: The page

2. **Add the page and its nav entry.** `Urls.Page.statistics` (`/settings/statistics/r/:repoId`) in `SettingsController`,
   for members (`@requireMember()`), with the kept numbers, and a partial route for the breakdowns that the page loads by
   itself. The link "Library: Statistics" goes after Library overrides in the Settings menu, for members. On this page the
   Library menu opens the statistics of the Library picked, as it does on Library overrides. Update the docs and the
   glossary with it.

### Group 3: The look

3. **Apply the look picked in the design playground**, with the app's tokens only:
   - Sorted, Triage, Trash and Total are four tiles across the top: the name, the number of assets large, the size under it.
   - Each breakdown is in a card, with hairlines between its rows and `--space-8` between the cards.
   - The numbers are in outlined pills in the row's color, and the sizes are muted.
   - Triage and Trash have their nav colors, Sorted and External folders `--theme-primary-text`, Images `--info-color`,
     Videos `--theme-magenta`, and every other row and the headings `--theme-accent`.
   - A thin bar in each row shows its share of the card's assets.
   - Years taken is a column chart, oldest year first, with the undated assets in a line below. The table stays for screen
     readers, as do the hidden column headings.
   - No explanatory text at the top.

## Tests

- `StatsBreakdownTests` (its own suite, as an External folder needs an Admin): the breakdowns count sorted and triaged assets by kind, MIME type, year (with one undated) and
  place, and leave out the Trash, assets being purged, and another Library's assets.
- `SettingsControllerTests`: a User opens the page and its breakdowns, and the nav marks it; a Guest gets no link.
- `RouteTableTests`: a row for each of the two routes, for members. It checks that a Guest is refused.

## Glossary

**Library statistics**: The settings page that shows a member how many assets the current Library holds and how large their
originals are, in all and by kind, file type, year taken and where the originals are kept.
_Avoid_: Repo stats, Dashboard, Analytics.

## Assumptions

- "Size" is that of the originals, External ones included, as in the kept numbers. Previews and edited images count
  nowhere.
- The page is a snapshot. It does not update while it is open.

## Out of scope

People, albums, Locations and folders; disk use of Previews; links from a number to its search; an index for the
count.

## Grilling session

1. **What is it called?** "Library: Statistics", in the menu and as the page's title: the card's own words. The glossary
   term is Library statistics.
2. **Who sees it?** Every member, no Guest. The numbers include Triage and the Trash, which a Guest does not see. Admins
   alone would hide what any User can already count by searching.
3. **What do the breakdowns count?** Assets in Browse and Triage, not the Trash, so each adds up to Sorted plus Triage.
4. **New stored counters, or a count at each visit?** A count. Counters by type and year would have to be kept right by
   every import, move and date change, for a page that is seldom opened.
5. **How does a large Library not hold up the page?** The breakdowns load after the page, as the list of Backups does.
6. **How are file types named?** By MIME type ("image/jpeg"), as the Detail panel names them.
7. **What of assets with no Date Taken?** A last row, "No Date Taken", the wording of the Triage to-do.
8. **Tables or charts?** Tables at first. The playground then settled the look: tables with share bars, and a chart for the
   years.
9. **An empty Library?** The kept numbers show zeros, and the breakdowns one line saying there is nothing to count.
10. **Which tests?** The three above.
