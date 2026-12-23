# Search

Reviewed at commit `30cc7aad` (detached in a worktree of its own). Engine run: SQLite only. PostgreSQL was read, not
run. Line numbers are as of `30cc7aad`.

## 1. Executive summary

The server side of search is in very good health. Every statement over a search goes through one relation
(`SearchQueries.matching`) and one builder (`statement`), so pages, counts, map points and operations on a whole search
cannot disagree, and I could not make them disagree: on a live SQLite Library I walked every sort and grouping by cursor
(195 walks, plus 591 of a Describe search in two parts) and each returned every match exactly once. Hand-edited cursors
(19 variants) and malformed or odd parameters (43 requests) gave a 400, a 404, a 204 or a plain 200, never a 500.
Repository scoping, the
Guest gate and SQL binding hold up on reading. Two of my own suspicions about performance were disproved by measurement
and are listed as such.

The weak side is the browser's request lifecycle, which no test exercises end to end. The `searchParams` store is
written before a request is sent, and three things then go wrong, all confirmed in a headless browser:

- a third search made while one is out is never sent, and nothing tells the user (SR-2);
- the next page of the grid is asked for with the store's parameters and the grid's cursor, so after any failed, pending
  or dropped search the scroll gets a 400 and the grid loads no further page (SR-1);
- the URL the server writes always names a sort, and a reload reads it back as the user's choice, so Search text stops
  defaulting to Relevance (SR-4).

One server finding matters for availability: Search text has no size limit and each typed term is kept in a memo that is
bounded by entries, not bytes, so any signed-in account, a Guest included, can pin gigabytes of heap (SR-3).

Nothing found loses data or crosses a Library or Permission boundary. Nothing found returns wrong matches.

## 2. Architecture overview

**Request to query.** A route builds `SearchRequestParser.Params` by name; `parse` returns a `Scope` (view flags, text,
IDs, ranges, `bbox`, subset, and a description beside it). `Scope.query` builds a `SearchQuery`. Four GET routes read a
search this way (`SearchResultsController`, `MapController.cells` and `.bounds`, `SearchPanelController.panel`) and
every Batch op on a whole search reads it through `BatchOpForm.wholeSearch`, which is stricter on purpose.

**Resolution.** `SearchService.withResolvedScope` turns a folder into its subtree and the Search text into IDs: all
names of the Library (people, Locations, Categories, folders, albums) are read and matched in memory by `SearchWords`,
then a probe decides between a selective path (candidate IDs) and a broad path (one materialized CTE per source). This
is done again for every page, so a rename shows at once.

**Statements.** `SearchQueries` (1,666 lines) holds `matching` and every shape over it: flat page, three grouped pages
(day, Location, Sequence), counts (exact, capped, External, Triage to-dos), map cells, Locations and bounds, the text
probe, and the Describe ranking. `SearchDialect` carries what the two engines say differently (day expression, null
placement, full-text match, anti-join spelling, vector ranking, sort value mapping). Pages are keyset pages: narrow
candidate rows after the cursor, one past the page, then a join to `asset`.

**Cursor.** `SearchCursor` is a base64 JSON token with a position and a 16-byte fingerprint of the search as asked.
`LibraryService.continued` refuses a cursor of another search; `SearchQueries.requireCursorFits` refuses values of the
wrong kind before they are bound.

**Describe.** The description is embedded outside the transaction (`OnnxDescribeEmbedder`, cached by text), then
`ranked` is the engine's ranking of `matching` itself. Unsorted, the page is the ranking. Sorted or grouped, the search
runs twice, among the nearer matches and among the weaker ones (`describedInParts`), each an ordinary search with one
more filter.

**Browser.** `js/stores/search-params.js` is the one holder of the search. `runSearch` merges a change into the store,
serializes the store and calls `htmx.ajax` into `#content`. The results fragment records the request it answers
(`data-results-request`), which the store keeps as `shown`; operations on a whole search read `shownParams()`.
Continuations (`infinite-scroll.js`) and reloads of folded pages (`page-window.js`) go through `runSearch` with a
transient cursor.

**Where the complexity lies.** (1) The paging SQL: null placement per engine, second slices, planner hints, three
grouped shells that are alike but not shared. (2) Rules written more than once with nothing comparing them: the
parameter list (about a dozen places, already planned in `plans/todo/search-filters-one-value.md`), the client's copy of
the parser's refusals, the word rule in Scala, in two SQL dialects and in JS, the weaker-match line in SQL and Scala.
(3) The gap between the store (what was asked) and the fragment (what is shown).

## 3. Bugs and correctness concerns

### SR-1 The next page is asked for with the store's search, not the one on show

- **Severity:** Medium. **Confidence:** High. **Confirmed by running the app** (headless Chromium).
- **Where:** `altitude/static/js/search-results/infinite-scroll.js:56-88` (`loadNextPage`),
  `altitude/static/js/search-results/page-window.js:123-146` (`reloadSpacer`),
  `altitude/static/js/search-results/search.js:21-35,61-67` (`runSearch`, `currentSearchUrl`).
- **Problem:** A continuation is `runSearch({ transient: { after, … } })`, and `currentSearchUrl` serializes the store.
  The cursor belongs to the grid on show. Whenever the store holds another search than the one shown, the server
  compares the cursor's fingerprint with the store's search and answers 400 "The cursor does not belong to this
  search". `loadNextPage` has already deleted the cursor from the cell (line 71), so the grid loads no further page.
  `docs/ui/search-panel.md` (**The search on show**) says that a pending, failed or dropped request leaves the store
  ahead and tells operations to use `shownParams()`; continuations do not, and only take the layout and the grouping
  from the fragment (`renderedGridParamsOf`).
- **Failure scenarios, each reproduced:**
  1. A search fails (a 503 timeout, a 404 of a deleted album, the 400 of SR-5). The old results stay. Scrolling to the
     end sends `?view=triage&q=woman&after=…` (the failed search with the old grid's cursor): 400. The grid stays at 50
     of 152 cells however far the user scrolls.
  2. A slow search is out and the user scrolls the results still on show: the same 400, and the snackbar says "The
     server could not complete the request. Please try again." although nothing failed. The new results then land.
  3. After SR-2 the store stays ahead for good, so the first scroll to the end fails.
- **Variant, by reading only:** `reloadSpacer` reloads the first page with no cursor (`page-window.js:137-143`). With no
  cursor there is no fingerprint check, so with the store ahead the first page of the other search would be swapped
  into the old grid with a 200. It needs more than 600 loaded cells (`MAX_LOADED_CELLS`); I did not reproduce it.
  The map's cells are read with the store's parameters too (`altitude/static/js/map/map-view.js:81`).
- **Impact:** A grid that silently stops loading, or a false error message, after any failed or slow search.
- **Recommendation:** Build a continuation and a spacer reload from the fragment the cell is in: its
  `data-results-request` (`altitude/views/includes/search_results.scala.html:106`) plus `after` and
  `isContinuousScroll`. That replaces `renderedGridParamsOf` and also covers the crowded-pin panel, whose fragment has
  its own request. Put the cursor back on the cell when its request fails.
- **Effort:** S.
- **Reproduction** (scratch instance on 8103, 152 sample images in Triage; `playwright-core` with the cached
  `chrome-headless-shell`):

```js
// cont.mjs (after logging in): B = a search that fails, C = a search that is slow
const responses = []
page.on("response", async (r) => { if (r.url().includes("/htmx/search/"))
  responses.push(`${r.status()} ${new URL(r.url()).search.replace(/after=[^&]*/, "after=…")} ${r.status() >= 400 ? await r.text() : ""}`) })
const scrollDown = () => page.evaluate(() => { const c = document.getElementById("content"); c.scrollTo({ top: c.scrollHeight }) })
await page.goto(`${BASE}/r/${R}?view=triage`); await page.waitForSelector("#assets .cell")
let failNext = true
await page.route("**/htmx/search/**", async (route) => {
  if (failNext && !route.request().url().includes("after=")) { failNext = false
    await route.fulfill({ status: 503, contentType: "text/plain", body: "The search took too long" }) } else await route.continue() })
const q = page.locator("#searchForm input[name=q]")
await q.fill("woman"); await q.press("Enter"); await page.waitForTimeout(800)
await scrollDown(); await page.waitForTimeout(1500); await scrollDown(); await page.waitForTimeout(1500)
```

```
B: responses [ '200 ?view=triage ',
  '503 ?view=triage&q=woman The search took too long',
  '400 ?view=triage&q=woman&after=…&isContinuousScroll=true The cursor does not belong to this search' ]
B: after scrolling { shownRequest: 'view=triage', total: '152', input: 'woman', cells: 50 }
C (search delayed 3 s, scroll at 0.3 s): '400 ?view=triage&q=woman&after=…&isContinuousScroll=true The cursor does not
  belong to this search', snackbar: 'The server could not complete the request. Please try again.'
```

### SR-2 The third of three quick searches is never sent

- **Severity:** Medium. **Confidence:** High. **Confirmed by running the app** (headless Chromium).
- **Where:** `altitude/static/js/search-results/search.js:28-34`; `altitude/static/js/lib/htmx.min.js` (the default
  `hx-sync` strategy is `queue first`); `altitude/views/index.scala.html:110` (`#content` has no `hx-sync`).
- **Problem:** `runSearch` merges the change into the store, then calls `htmx.ajax` into `#content`. htmx gives an
  element one request out and one waiting; a request made while one waits is dropped (`admit` returns `"dropped"`).
  `runSearch` does not look at that. So with a search out and a second waiting, the user's third and latest search is
  never sent, while the store, the quick search field and every later request already carry it.
  `docs/ui/wiring.md` (**HTMX 4 conventions**) states the queue rule and `docs/ui/search-panel.md` allows for a
  "dropped" request, but neither records that the dropped one is the latest thing the user asked for.
- **Failure scenario:** On a server that takes about a second (a Describe search, a large Library, a remote
  connection), the user types `car`, `woman`, `man` with Enter each time, or picks three sorts, or removes three chips
  of a filtered search. Reproduced with a 1.5 s delay and 150 ms between the three:

```
A: requests [ 'sent ?view=triage&q=car', 'sent ?view=triage&q=woman' ]
A: after { shownRequest: 'view=triage&q=woman', total: '22', input: 'man', url: '?view=triage&q=woman&sort=relevance' }
```

  With three sort picks (`filename0`, `size_bytes1`, `area_size1`) the grid shows `size_bytes1`, and the scroll to its
  end then fails as in SR-1:
  `400 ?view=triage&sort=area_size1&after=…&isContinuousScroll=true The cursor does not belong to this search`.
- **Impact:** Results that are not what the field or the last click says, with no message. Any two searches are fine;
  it takes a third within one request's time.
- **Recommendation:** `hx-sync="queue last"` on `#content`, so the waiting request is replaced by the latest. Checked at
  run time by setting the attribute in the page before the same three searches:

```
hx-sync="queue last" on #content: [ '?view=triage&q=car', '?view=triage&q=man' ] { shown: 'view=triage&q=man', input: 'man' }
hx-sync="replace"    on #content: [ '?view=triage&q=car', '?view=triage&q=woman', '?view=triage&q=man' ] { shown: 'view=triage&q=man', input: 'man' }
```

  `queue last` keeps what `searchAgain` relies on (a search made while one is out runs after it). `replace` also works
  and showed no error message, but aborts requests, which I did not check against the other callers into `#content`.
- **Effort:** S.
- **Reproduction:** as SR-1's script, with `await page.route("**/htmx/search/**", async (route) => { await new
  Promise((r) => setTimeout(r, 1500)); await route.continue() })` and
  `for (const text of ["car", "woman", "man"]) { await q.fill(text); await q.press("Enter"); await page.waitForTimeout(150) }`.

### SR-3 Search text has no size limit, and every typed term is kept in a memo bounded by count

- **Severity:** Medium (availability; needs a signed-in account, and a Guest is enough). **Confidence:** High.
  **Confirmed by running the app.**
- **Where:** `altitude/src/altitude/core/util/SearchWords.scala:32-45` (`MEMO_SIZE`, `memo`, `variants`),
  `altitude/src/altitude/core/util/SearchText.scala:48-78` (`parse`),
  `altitude/src/altitude/core/routes/SearchRequestParser.scala:117`. The description is capped at 300 characters
  (`descriptionOf`); `q` and the options routes' `q` (`SearchPanelController`) are not capped at all.
- **Problem:**
  1. `SearchWords.variants` remembers the readings of every text it is given, keyed by the text, up to 50,000 entries
     whatever their size. `SearchText.parse` calls it for each typed term, so the memo holds user input. A request line
     of about 1 MB is accepted.
  2. `parse` reads the words of every token before it drops those past `MAX_TERMS` (the `flatMap` at lines 50-64 runs
     before the fold at 71-78), so one request of 60,000 short terms replaces the whole memo, and with it the readings
     of every name, which each search of the Library then computes again.
  3. `computeIfAbsent` runs the regex split inside the synchronized map's lock, so a 1 MB term holds up every other
     search and import that reads a name meanwhile.
- **Measured** on the scratch instance (`jcmd <pid> GC.run`, then `GC.heap_info`):

```
before:                                   used  73,792K
after 150 requests, each 16 new terms of 56,000 letters (about 900 KB a request, each answered 200):
                                          used 338,604K
after one request of 60,000 new short terms (answered 200 in 0.4 s):
                                          used  68,470K
```

  That is about 110 KB retained for each 56 KB term, and 2,400 of the 50,000 entries. Filled the same way the memo
  holds about 5.5 GB. `README-DOCKER.md` gives 6 GB as the least memory of an install.
- **Failure scenario:** A Guest account's script sends a few thousand such requests in under a minute; the JVM runs out
  of heap and every Library on the server stops.
- **Recommendation:** Refuse a `q` over a few hundred characters in `SearchRequestParser.parse` (and in the options
  routes), as a description is refused. In `SearchText.parse`, stop reading tokens at `MAX_TERMS`. Keep typed text out
  of the memo, or do not remember a text over the length of a name (255). Compute outside the lock
  (`ConcurrentHashMap` with a size check, or a small cache library).
- **Effort:** S.
- **Reproduction:**

```sh
# 150 requests; big.cfg holds: url = "http://localhost:8103/htmx/search/r/<repo>?view=triage&rpp=1&q=<16 terms>"
python3 - <<'EOF'
import subprocess, random, string
for i in range(150):
    terms = ["".join(random.choices(string.ascii_lowercase, k=8)) + "x" * 56000 for _ in range(16)]
    open("big.cfg", "w").write('url = "http://localhost:8103/htmx/search/r/%s?view=triage&rpp=1&q=%s"\n' % (R, "+".join(terms)))
    subprocess.run(["curl", "-s", "-o", "/dev/null", "-b", "cj", "-K", "big.cfg"])
EOF
```

### SR-4 After a reload, Search text is no longer sorted by Relevance

- **Severity:** Medium (the order is not the documented default; the matches are right). **Confidence:** High.
  **Confirmed by running the app** (headless Chromium).
- **Where:** `altitude/src/altitude/core/routes/web/partial/SearchResultsController.scala:113-117,551`
  (`defaultSort`, and `browserViewUrl` always writes `sort`), `altitude/static/js/stores/search-params.js:99-114`
  (`seedSearchParams`).
- **Problem:** The server's default sort is Relevance with Search text and Date Imported otherwise, chosen when the
  request names no sort. The bookmark URL it sends back (`HX-Replace-Url`) always names the sort it used. The store
  leaves a default out of requests, but on a page load it reads the URL's `sort` as the user's choice, and the sort
  "survives" every change of place. So in any tab that was reloaded, or opened from a bookmark or a link copied from the address bar, the store holds
  `sort=created_at1` and a text search is ordered by import time.
- **Failure scenario and output:**

```
URL after the first load:             ?view=triage&sort=created_at1
text search before a reload:          200 ?view=triage&q=car               -> ?view=triage&q=car&sort=relevance
text cleared:                         200 ?view=triage                     -> ?view=triage&sort=created_at1
the same text search after a reload:  200 ?view=triage&q=car&sort=created_at1 -> ?view=triage&q=car&sort=created_at1
```

- **Impact:** The best matches of a text search are not first for most real sessions, and the same search orders
  differently in two tabs.
- **Recommendation:** Leave `sort` out of `browserViewUrl` when the request named none (the controller knows:
  `sort.isEmpty`). One search then still has one URL, and a reload keeps "no opinion". Alternatively the store could
  drop a seeded sort that equals the default for the seeded search, which needs the default written on the client too.
- **Effort:** S.
- **Reproduction:** `await page.goto(".../r/<repo>?view=triage")`, search `car` in `#searchForm`, clear it,
  `page.reload()`, search `car` again, logging each `/htmx/search/` request and `location.search`.

### SR-5 Search text with no usable term fails with a 400 when the store holds the Relevance sort

- **Severity:** Low. **Confidence:** High. **Confirmed by running the app.**
- **Where:** `altitude/src/altitude/core/routes/web/partial/SearchResultsController.scala:123-126`,
  `altitude/static/js/stores/search-params.js:146-152`.
- **Problem:** The server treats text with no usable term (`...`, a lone `-`, `OR`, an emoji) as no text, and refuses
  `sort=relevance` without text. The client's copy of the rule drops the Relevance sort only when `q` is null. The store
  holds `sort=relevance` after the user picked it, or after any reload of a text search (SR-4's mechanism).
- **Failure scenario and output** (after a search for `car` and a reload):

```
400 ?view=triage&q=...&sort=relevance  sort=relevance needs Search text (q)
400 ?view=triage&q=🏖️&sort=relevance  sort=relevance needs Search text (q)
400 ?view=triage&q=OR&sort=relevance   sort=relevance needs Search text (q)
snackbar: The server could not complete the request. Please try again.
```

- **Impact:** A search that fails with a message that says nothing of its cause. The store is then ahead of the
  results, which leads into SR-1.
- **Recommendation:** On the server, read `sort=relevance` beside text with no usable term as the default sort, as the
  rest of the request already reads such text as none (`docs/search.md`, **Text search**). Keep the 400 where `q` is
  absent.
- **Effort:** S.

### SR-6 A link to a deleted album, Person or Location opens an empty pane with a generic message

- **Severity:** Low. **Confidence:** High. **Confirmed by running the app.**
- **Where:** `altitude/src/altitude/core/routes/web/partial/SearchResultsController.scala:138-150`,
  `altitude/static/js/common/request-failure.js:57-77`, `altitude/static/js/search-results/not-found.js`.
- **Problem:** Only a folder's 404 names its parameter, so only a folder is dropped and searched on without. The other
  three answer a plain-text 404 with a reason written for the user ("Album no longer available."), which
  `reportFailure` shows only for a 403, a 409 or a 503.
- **Failure scenario and output** (page loads of `/r/<repo>?albumId=<unknown>` and the like):

```
albumId=…    => 404 Album no longer available.    | content: "" | snackbar: The server could not complete the request. Please try again.
personId=…   => 404 Person no longer available.   | content: "" | (the same)
locationId=… => 404 Location no longer available. | content: "" | (the same)
folderId=…   => 404, then 200 ?view=repository&triaged=true | content: the Library | snackbar: This folder is no longer in the Library
```

- **Impact:** A dead end with advice ("try again") that cannot work. A merged Person's bookmark and a stale row of
  another tab's explorer end the same way, and leave the store ahead (SR-1).
- **Recommendation:** Send `App-Not-Found` for the three, as for a folder, so `searchWithoutWhatIsGone` handles them.
- **Effort:** S.

### SR-7 A hand-edited cursor can carry a date PostgreSQL does not hold

- **Severity:** Low. **Confidence:** Low. **Plausible, not verified** (PostgreSQL was not run).
- **Where:** `altitude/src/altitude/core/util/SearchCursor.scala:139-146`,
  `altitude/src/altitude/core/dao/sql/search/SearchQueries.scala:915-931`.
- **Problem:** `requireCursorFits` checks the kind of a value, not its range. `LocalDateTime.parse` and
  `LocalDate.parse` read years far past PostgreSQL's (`+999999999-01-01`), which would fail as the statement binds
  them: a 500 where the guide wants a 400. On SQLite a timestamp of that kind is refused as malformed (checked), since
  SQLite's cursors carry text.
- **Impact:** An error in the log and a 500 for a request nobody's browser makes. No data is reached.
- **Recommendation:** Refuse a year outside 1 to 9999 in `sortValueFromJson` and `cursorKey`, as `BatchOpForm.purgeBound`
  already does for its own timestamp.
- **Effort:** S.

### Already recorded elsewhere (not new)

- SQLite has no search time limit: `docs/READINESS.md` (Running and upgrading).
- A Describe search on SQLite can rank one row and leave a stale read connection when the vector scan is planned as the
  inner loop: `plans/todo/sqlite-vector-describe-join.md`.
- The parameter list is written in about a dozen places, and the map ignores `describe`:
  `plans/todo/search-filters-one-value.md`.
- The request logger writes the Search text decoded at DEBUG: `docs/READINESS.md`.
- Cask's own 400 for an argument that fails to parse (`rpp=abc`) carries an exception's text: `docs/READINESS.md`
  (stack traces in errors).

### Suspicions I disproved

- **The panel's folder options scan a large Library where nothing is found.** Measured with a probe test over 300,000
  sorted assets in 600 folders, none triaged: `folderOptions("", Triaged)` took 16 ms, `Sorted` 4 ms. The claim in
  `docs/search.md` holds.
- **A word of 2,047 bytes or more fails `to_tsquery`.** On reading PostgreSQL's behavior the word is skipped with a
  notice on both sides, not an error. Not run.
- **Paging repeats or skips.** See the walks in section 7.

## 4. Improvement opportunities

**Worth doing**

1. **One test that holds the client's copy of the parser to the server's.** `docs/ui/search-panel.md` says of these
   pairs that "nothing compares" them, and SR-5 is such a difference. A table of cases as JSON under
   `scripts/test-js/` (parameters in, refused or settled parameters out), read by `search-params.test.mjs` and by
   `SearchRequestParserTests`, would catch the next one. Effort: M.
2. **Names are read and matched again for every page of a text search.** Measured with a probe test on SQLite
   (`SearchService.withResolvedScope`, text `beach sunset`): 10 ms at 2,000 folders, about 50 ms at 20,000, 190 to
   270 ms at 60,000. Past 50,000 names the memo no longer holds them all and the cost does not warm away. Fine today;
   if Libraries with large External trees matter, cache the readings per Library and drop the cache on a name write.
   Effort: M.
3. **Decide what user metadata is.** No route writes a user metadata value or a metadata field, so
   `SearchQuery.metadataFilters`, `SearchQueries.metadataFilter` and `valueMatch`, the `metadata_parameter` table with
   its two indexes, and `SearchDao.addMetadataValue` are exercised by tests alone, and `indexMetadata` finds nothing to
   index in a running system (confirmed by reading: no caller outside `UserMetadataService` and the tests). Either wire it up or take it out;
   until then each search change carries it. `LibraryService.query` (`altitude/src/altitude/core/service/LibraryService.scala:282-295`) has no caller at
   all. Effort: S to remove, L to finish.
4. **Engines differ in where undated assets stand.** "Date Taken (Newest)" and the default day grouping begin with the
   No date group on PostgreSQL and end with it on SQLite. This is deliberate and tested
   (`SearchGroupingTests`, "The No date group follows native ordering"). The two-slice machinery that already serves
   trailing NULLs (`candidatesCte`, `guardedLimit`) could put them last on both without losing the index. A design
   preference, not a defect. Effort: M.
5. **The Back button.** Every search replaces the URL (`HX-Replace-Url`), so Back leaves the Library instead of
   returning to the previous folder or search. Deliberate (**The URL and what is remembered**), and worth a second look
   from the user's side. A design preference.

**Worth preserving**

- `matching` and `statement` as the only way to a statement over a search. It is why counts, pages, the map and whole
  searches agree.
- Keyset cursors that hold values, a fingerprint of the search as asked, and a kind check before binding.
- A whole search read more strictly than the results (`BatchOpForm.wholeSearch`), with the Exclusions inside the query
  and a purge held to a digest of what was counted.
- The description beside the query, so nothing that counts or acts can take it for a filter by accident.
- Names resolved as the search runs, so a rename, a merge or a move needs no reindex.
- ID sets bound as one parameter (`Columns.isInSet`), so no statement grows with a selection or a subtree.
- `shownParams()` for whatever acts on what the total counts. SR-1 is the one caller that should use it and does not.
- Plan tests over a seeded Library (`SearchPlans.atScale`), and guides that say why each odd line of SQL is there.

## 5. Testing gaps

- **The request lifecycle in a browser.** Nothing runs three searches in a row, a scroll during a pending search, or a
  scroll after a failed one. The JS tests cover the store as pure functions and `grid-cursor.test.mjs` the cursor's
  hand-offs. Add: a pure function that builds a continuation's URL from a fragment's request, with a test that it
  ignores the store; and a small headless script of the three scenarios of SR-1 and SR-2 (the ones in this report run
  in seconds).
- **A reload's effect on the default sort** (SR-4): seed the store from a URL the server wrote for a search with no
  sort asked, add Search text, and assert that the request names no sort.
- **Search text with no usable term beside each sort and each view** (SR-5), on the controller and in the store.
- **Input size:** no test sends a long `q`, many terms, or a long phrase to the results or the options routes (SR-3).
- **Client and server rules together** (improvement 1).
- **A 404 of an album, a Person or a Location on a page load** (SR-6): `search-not-found.test.mjs` covers a folder.
- **Cursor values out of an engine's range**, on PostgreSQL (SR-7).
- **Many names:** no test measures a text search's resolution over tens of thousands of folders.

## 6. Recommended priorities

1. **SR-1 and SR-2 together** (one small change each, in `infinite-scroll.js`, `page-window.js` and `index.scala.html`),
   with the two tests of section 5. They are the only ways I found for the grid to show or load something other than
   what the user asked for.
2. **SR-3:** cap `q`, stop parsing at `MAX_TERMS`, keep typed text out of the memo. An afternoon, and it closes the one
   way a Guest can take the server down through search.
3. **SR-4 and SR-5:** leave the default sort out of the URL, and read Relevance beside unusable text as the default.
4. **The shared table of parser cases** (improvement 1), before the next parameter is added.
5. **SR-6**, then the decision on user metadata.

## 7. Remaining uncertainties

**Verified by execution**

- Headless Chromium (`playwright-core` 1.x with the cached `chrome-headless-shell`, an isolated profile) against a
  scratch instance on port 8103, SQLite, 152 sample images imported into Triage: SR-1 (scenarios 1 to 3), SR-2 (text
  and sorts), SR-4, SR-5, SR-6, and the two `hx-sync` values of SR-2's fix.
- `curl` against the same instance: 22 malformed parameter requests, 19 hand-edited cursors (wrong kinds, wrong keys,
  NaN, Infinity, another group's shape), 21 odd combinations (unknown IDs in filtered searches, a description beside
  each refusal, `rpp` bounds, unknown view). All 400, 404, 204 or 200; the server logged no error.
- Paging by cursor at 7 a page over 3 searches × 13 sorts × 5 groupings: every walk returned each match once and as
  many as the first page's total. A Describe search (`a red car`, alone, with `q=car`, with `q=-car`) under 13 or 14
  sorts × 5 groupings × 3 page sizes returned the same set as its unsorted ranking each time.
- Heap retained by the word memo (SR-3), with `jcmd`.
- Two probe tests in `SearchServiceTests` under `make test-focused-sqlite`, reverted: the panel's folder options at
  300,000 assets, and name resolution at 2,000, 20,000 and 60,000 folders.
- `node --test` of `search-params`, `search-not-found` and `search-in`: 33 pass.

**Not verified**

- **PostgreSQL**, all of it: the planner's choices, the vector index path of a Describe search, `to_tsquery` over
  unusual words, null placement, SR-7. I read both `all.sql` files and both dialects and found no divergence beyond the
  documented ones.
- **Scale.** The sample Library has 152 assets, none with a capture time, a GPS position, a Location or an album, so
  the live walks exercised the null-date, no-Location and Sequence paths much more than dated and located ones. I
  relied on `SearchCursorTests` and `SearchGroupingTests` for those and did not run the full suites.
- **The first-page spacer variant of SR-1** (needs more than 600 loaded cells).
- **Guests.** I read `refusedView`, `maySeeView` and each search route's gate and found no way for a Guest to reach a
  triaged or recycled asset, a Triaged folder's or Location's name through the options, or another Library. I did not
  create a Guest account on the scratch instance; `RouteTableTests` sends every route every account type.
- **The map** beyond its two routes' parameters, and the crowded-pin panel in a browser.
- **Concurrent writes during a walk** (a recycle, a sort out of Triage, a merge between two pages): read, and covered by
  the existing cursor tests, not run by me.
- **`replace` as the fix for SR-2** against the other callers into `#content`.

**Clean-up**

- The worktree has no change (`git status --short` prints nothing); both probe tests were reverted with
  `git checkout`.
- The scratch instance was stopped by its PID (port 8103 is free) and the worktree's Mill daemon with
  `./mill shutdown`. The worktree is back on its own branch, `worktree-agent-acd5d81abe02ccc44`.
- Scratch files (the instance's data, logs, the Playwright scripts and `playwright-core`) are under
  `/private/tmp/claude-501/s/657177454947/scratchpad/agents/search/`, outside the repository.
