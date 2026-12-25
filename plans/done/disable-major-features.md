# Turn Triage, Albums, Locations and People off per Library

Source: [Allow to disable major features](https://trello.com/c/tmDTITrz/1113-allow-to-disable-major-features).
Planned on trunk `6b2631d9`.

## In plain words

Each Library gets four switches: Triage, Albums, Locations and People. All are on. Setup and the New library dialog ask
for them, and an Admin can change them later in Settings.

Off means the feature is gone from the screen and the server refuses requests for it. What was stored stays, and it
comes back with the switch. Triage is the one exception.

```mermaid
flowchart LR
  A[A new photo] --> P{People on?}
  P -- yes --> F[Find faces]
  P -- no --> N[Remember that nobody looked]
  F --> T{Triage on?}
  N --> T
  T -- yes --> W[Waits in Triage]
  T -- no --> L[Goes into the top folder]
  N -. People turned on later .-> J[Background job finds the faces]
```

| Turned off | New photos | What is there already | Turned on again |
|---|---|---|---|
| Albums | as before | hidden, kept | all of it is back |
| Locations | as before | hidden, kept | all of it is back |
| People | no search for faces | hidden, kept | all of it is back, and a background job looks at the photos that were missed |
| Triage | go into the top folder | **everything in Triage is moved into the Library, for good** | Triage starts empty |

## Goals

The card, as written:

> Disable triage as a concept. Also - albums, locations, people.
>
> Do we still process faces - no. They can be processed as part of background job when enabled.
>
> Ask during setup, when creating a library, and can be changed in settings later. All on by default.

The next card, "Option to disable import pipeline to reduce memory usage", must fit in without rework
(**Room for the next card**).

## Decisions the user would notice

Numbers D1 to D4 are the ones to look at. Each can be changed before its group is built.

| # | Decision | Recommended | The alternative |
|---|---|---|---|
| D1 | What happens to photos in Triage when Triage is turned off | They are all sorted into the Library, those in no folder into the top folder. A notice under the switch counts them before Save. This cannot be undone, and Guests see them from then on | Keep the "triaged" mark, ignore it while the switch is off, and bring the old Triage back with it. Reversible, but some 15 reads (search, counts, Guests, Permissions, statistics, exports) and every later one must know the rule |
| D2 | Curation and Sequences | They go with Triage, as only a triaged photo is in a Sequence. The New library dialog and the Setting say so | Keep Curation for sorted photos: a feature of its own |
| D3 | The map while Locations is off | The map stays and shows photos by their own GPS position. Photos placed by a Location's pin are not on it | Hide the map too, though it also works without Locations |
| D4 | Who may upload while Triage is off | Import alone is enough, as today, though the photos arrive sorted. A chosen folder still takes Organize | Ask for Organize too: accounts that only upload could not upload any more |

## What the code says today

- **Settings already work per Library.** `models/Settings.scala` has the type `Flag` and the scope `Library`, and an
  Admin can override each on Library overrides. The form, the revert button and the validation handle a Flag there
  already, though every Flag today is a Server setting.
- **Setup and New library share only the Storage field** (`includes/storage_field`), and both end in
  `RepositoryService.addPrepared`, inside one transaction.
- **An asset is triaged unless its Import has a destination.** `LibraryService.completeImport` decides, at the end of the
  import. A destination of the root folder already sorts into it.
- **The sort is one-way and complete**: `LibraryService.sortMatching` over `SearchQuery.TRIAGE_VIEW` sorts all of
  Triage, moves the stats and takes the folders and Locations into Browse. It leaves the Trash alone.
- **Nothing tells an asset with no faces from one nobody looked at.** Faces have rows, their absence has none.
- **The face models load on first use**: `NetPool` makes the ArcFace net at the first borrow and YuNet is made per
  thread. So a server on which no face is looked for never loads them. Their files are still downloaded at the start.
- **Edits never look for faces.** Only the import (`DetectFacesFlow`, `RecognizeFacesFlow`) and the refresh of External
  assets (`DetectFacesFlow`, `LibraryService.completeRefresh`) do.
- **Routes of a feature share a path**: `/htmx/album/`, `/api/album/`, `/htmx/location/`, `/api/location/`,
  `/htmx/people/`, `/htmx/triage/`, `/htmx/curation/`, `/api/curation/`. The exceptions are the four Face corrections
  (`/htmx/asset/…/face/…`), two Batch op submits and two option lists of the search panel.
- **Every search is read in two places**: `BaseController.searchNamedIn` (results, map, panel) and
  `BatchOpForm.wholeSearch` (Batch ops, exports).

## Design

### The switches

- A **Feature** is one of Triage, Albums, Locations and People: `enum Feature` in `models/`, with its Setting's name, its
  label and the paths it owns.
- Each is a `Flag` Setting of scope Library in a new group, Features, the first on the form:
  `feature.triage.enabled`, `feature.albums.enabled`, `feature.locations.enabled`, `feature.people.enabled`. The seeds
  are `true`.
- Everything asks `app.settings.library.has(Feature.X)`, a template too. The main page's body lists the Features that are
  on in `data-app-features`, as it does the Permissions, and `context.has(feature)` reads it.
- **Asking in the forms**: one partial, `includes/feature_fields`, draws a checkbox for each Setting of the group
  Features, with the label and the help of its `SettingDef`. Setup and New library include it. It opens on the Defaults.
  A hidden field says that the form asked, so a missing box then means off, and a request without that field means the
  Defaults.
- **Saving them**: what differs from the Defaults is stored as the new Library's overrides, in the transaction that adds
  it. `SettingsService` takes them into its state after the commit.

### What a request gets when its feature is off

- `decorators.requireLogin` refuses a path that a Feature owns, once the account's access to the Library is known, so
  nobody outside learns anything. The answer is a 409 in words ("Albums are turned off in this Library."), JSON for an
  API route. The page shows a 409's text as a warning, which a page opened before the change needs. A 404's text is not
  shown.
- The paths with no prefix of their own ask the same function: the Face corrections, the option lists, and
  `BatchOp.feature` for the two removals.
- `searchNamedIn` and `wholeSearch` refuse a search that names something of a Feature that is off, with the same 409. A
  filter is never dropped silently on the server, as the search would then match more.
- **Old links open.** The page drops the parameters of a Feature that is off as it seeds its search from the address, and
  `?view=triage` is redirected to Browse.
- `groupBy=location` groups nothing while Locations is off, as `groupBy=sequence` does outside Triage today.

### What "off" means, place by place

| Place | Triage | Albums | Locations | People |
|---|---|---|---|---|
| Nav | No Triage entry | | | |
| Explorer | "Show triaged items" has no effect left | No tab | No tab | No tab |
| Results toolbar | No sort button, Curate all or Curate Selected | No "Album" in Move to, no Remove from album | No "Location" in Move to, no Remove from location | No merge suggestions, no Person's title |
| Group menu | No Sequence (Triage's alone) | | No Location | |
| ⚙ View | No "Show triaged items", no "Triage To-dos" | | No "Location" | |
| Cells | | | No Location row | |
| Triage's own to-dos | | | "No Location" is left out of the summary, the badges and the subsets | "Unknown people" is left out likewise |
| Map | | | GPS positions alone; the rule in `plottedPoints` and in `bboxFilter` | |
| Advanced search | No "Search in" | | No Locations field | No People field |
| Search parameters | `view=triage`, `subset` are a 409. `triaged` changes nothing | `albumId` is a 409 | `locationId`, `subset=noLocation` are a 409 | `personId`, `subset=unknownPeople` are a 409 |
| Search text | | Album names are not searched | Names of Locations and Categories are not | People's names are not |
| Asset detail | No Curation row | No Albums row | No Locations row; Position stays | No People section, Face highlights toggle or key |
| Curation | Gone | as before | as before | No strip of people; frames are compared as wholes |
| Drops and shortcuts | Curation's keys do nothing | Rows are gone, so no drop | the same | the same |
| Import page, Watch folders | "To top folder" in place of "To Triage"; the history and the cards say "Top level" | | | |
| Library: Statistics | No Triage tile | | | |
| External folders | Nothing: always sorted | Nothing | Nothing | No faces on import or refresh |
| Trash, restore | As before: nothing in the Trash is triaged any more | Memberships are still kept aside and put back | the same | Counts and covers are still kept right |
| Export | As before | As before | As before | As before |
| Permissions | Curate own and Curate all have nothing to act on; recycling and restoring take Recycle | Organize has less to do | the same | the same; Edit metadata too |
| Guests | Everything is sorted, so they see it | | | |
| Settings | The Triage group stays, as the other Library may use it | | | Face groups stay |

The account form still lists every Permission, and User Preferences every shortcut: both hold for all Libraries.

### Data kept

- **Albums, Locations and People off write nothing.** Rows, memberships, names, Faces, corrections, covers and counts
  stay, and the library operations keep them right, so what comes back is current.
- **Triage off changes data** (D1). `LibraryService.endTriage` sorts all of Triage by `sortMatching`, then clears the mark
  on the assets in the Trash and on every Triaged folder and Location. A folderless asset in the Trash goes to the root
  folder. After it no asset, folder or Location of the Library is triaged, so nothing else has to know a rule, and
  nothing becomes unreachable. It runs in the request that saves the switch, and each start repeats it for a Library with
  Triage off and something triaged left, as after a crash.
- **An import that ends meanwhile**: the completion reads the switch in its transaction. One that read "on" and commits
  after the sweep looks again after its commit, and sorts its asset itself if the switch is off by then. So one of the two
  always sees the other, with no new lock.

### People: which assets are missing, and the job

- **`asset.is_face_scanned`** (false by default) says that faces were looked for in the file as it is now, whatever was
  found. The completion and the refresh write it with the measurements, in the statement that they run anyway. A partial
  index holds the rows where it is false. It does not touch Date Updated.
- **Off**: `DetectFacesFlow` passes the asset on with no detections, `RecognizeFacesFlow` stores nothing, and the mark
  stays false. An External asset whose picture changed keeps its former Faces, hidden, and loses the mark.
- **The job** (`FaceScanService`, one run a Library) reads the IDs of the live, complete, unmarked assets, oldest first.
  For each it stages a copy of the original (one way for images, Videos, External folders and Object stores), detects,
  measures the Faces' sharpness, and in one transaction locks the asset, sets the mark and calls
  `FaceRecognitionService.replaceFaces`. So a former Face of a changed picture goes as the new ones come.
- **It shares the import's threads**, several assets at once for the detection and one at a time for the recognition, in
  import order. It never adds memory to the budget of `ImportParallelism`.
- **When it starts**: People is turned on; the server starts; once a day; the Library's files are Reachable again; an
  import that completes unmarked while People is on. A run under way takes the request as "look once more at the end".
- **When it stops**: before each asset it asks the switch, the Library's state and the server's stop. What is done stays,
  and the mark is the only memory it needs, so the next run goes on where this one ended.
- **An original it cannot read** (a drive that is away, an Object store that is out) stays unmarked for the next run. A
  file at fault, such as a Video that cannot be decoded, is marked with a WARN, or it would be tried for ever.
- **Assets in the Trash and Recoverable assets are passed over**, and found by the next daily run once they are back.
- **Progress**: one Background task of a new class `people` and phase `finding_faces`, seen by every member, as the
  People tab is. The footer reads "Finding faces".

### While the server runs

| What | What happens |
|---|---|
| An import under way | Each stage reads the switch as it runs (Live settings do). Faces detected before People went off are stored and hidden |
| Another open page | Keeps its tabs until its next full load. The nav follows at its next reload. A click on what is off shows the 409's words |
| Several Libraries | Each reads its own switches. A save on Defaults reaches the Libraries that follow the Default: `SettingsService` compares each Library's Features before and after the save, and tells its listeners which changed |
| A server with People off everywhere | Never loads a face model. One that had loaded them keeps them until its restart |

## Room for the next card

- It adds one `SettingDef` to the group Features and one case to `Feature` with the paths of the Import page, uploads and
  Watch folders. Setup, New library, both settings pages, `data-app-features` and the 409 then work with no new markup.
- What is left for it is its own: `SceneEmbedder` opens its models at the start and has to become lazy or conditional, the
  download of the model files (`ModelFiles.ensure`) likewise, and the scans have to stop. `Altitude` has the Settings
  before the models, so the start can ask whether any Library needs them.
- Its text says "an instance", so it has to decide whether its switch is a Server setting. The group and both forms take
  one of either scope, but only Library ones can be stored as a new Library's overrides.

## Assumptions

- Turning a switch is an Admin's, as every Setting is. Whoever may create Libraries picks them for the new one.
- The switches are set per Library in Library overrides, and for all Libraries that follow in Defaults. No new page.
- In a Library with no Triage, the Import history says "Top level" for an Import with no destination, also for one that
  went to Triage before.
- The schema changes in both `all.sql`, with no migration. Dev databases have to be recreated.

## Left out

- Unloading face models from memory when People is turned off, and skipping their download.
- Skipping the measurements that only Sequences read while Triage is off: Describe needs SigLIP 2, and the next card
  decides about models.
- Telling open pages of a change by the feed.
- Hiding the Permissions, shortcuts and Settings of a Feature that is off.
- A confirmation dialog on the settings pages: the notice under the Triage switch does it.
- Deleting the albums, Locations or people of a Feature that is off.

## Tasks

Each group is one commit, test first where it has server code, and leaves the app working: a switch appears in Settings
only with the group that makes it work.

### Group A. The switch, with Albums as the first Feature

1. `models/Feature.scala`, the group Features in `models/Settings.scala`, `LibrarySettings.has`, the Albums seed in both
   `all.sql` and `TestSettings`. *One registry that every later group adds a line to.*
2. The refusal: `requireLogin` for a Feature's paths, `BatchOp.feature`, `searchNamedIn`, `wholeSearch`, and the message
   in `Const.Msg.Err`. *One rule for the server, so no route can be forgotten.*
3. `data-app-features`, `context.has`, and the seeding of the search that drops what is off
   (`js/stores/search-params.js`). *Old links open.*
4. Albums off: the tab, the two Batch op controls, Asset detail's row, the Search text's source, the counts that
   `after-change.js` asks for.

### Group B. Locations

5. The switch, and the tab, menu items, Location row, View switch, group option, panel field, Asset detail's row and
   Search text sources of the table above.
6. The map without pins: `plottedPoints` and `bboxFilter`, by one field of `SearchQuery` that the parser's callers set.
   *Both together, or a Crowded pin opens on other assets than it counted.*
7. The to-do "No Location": one list of the to-dos in force (`TriageSubset` by the Library's Features) for the summary, the
   badges and the subsets.

### Group C. People: hidden, and no search for faces

8. `asset.is_face_scanned` with its partial index in both `all.sql`, written by `markAsCompleted` and `setOfFile`.
9. The switch: `DetectFacesFlow`, `RecognizeFacesFlow` and `completeRefresh` without faces.
10. People off in the page: the tab, the panel field, Asset detail's section and highlights, the merge suggestions, the
    to-do "Unknown people", Curation's strip, the Search text's source, the Face corrections.

### Group D. People turned on: the background job

11. `SettingsService.onChange`: which Libraries' Features a save changed, told after the commit.
12. `FaceScanService` and its place at the start, in the daily tasks, in the Reachable listener and in `Altitude.cleanup`,
    beside the drains of the import and refresh queues, so a stop takes no longer.
13. The class and phase of its Background task, with the icon and words in `js/stores/background-tasks.js`.

### Group E. Triage

14. `completeImport` sorts into the root folder while Triage is off, and looks again after its commit.
15. `LibraryService.endTriage`, on the change and at the start.
16. The switch in Settings, with the notice that counts what it will move: for a Library its Triage, on Defaults the sum
    over the Libraries that follow. Shown by CSS while the box is unchecked, as the Watch folder's deletion notice is.
17. Triage off in the page: the nav, View, the panel's "Search in", the empty state's links, Curation's ways in, the
    redirect of `?view=triage`, the words of the Import page, its history and the Watch folders, the statistics tile.

### Group F. Asking at the start

18. `includes/feature_fields` in Setup and in the New library dialog.
19. `RepositoryService.addPrepared` stores the choices as overrides in its transaction, for `initializeSystem` and
    `addRepository` alike.

### Group G. Guides

20. `CONTEXT.md` (below), `docs/runtime.md` (Features under **Settings**), `docs/requests-and-access.md` (the 409),
    `docs/organizing.md`, `docs/faces.md`, `docs/import.md`, `docs/search.md`, `docs/progress.md`, `docs/concurrency.md`
    (the job's writer), the UI guides, `docs/ui/user-facing-messages.md` and `docs/guide.draft.md`.

## Tests

Integration tests run on both engines, controller tests over HTTP. At most five for each new file, table-driven.

| Group | Suite | Proves |
|---|---|---|
| A, B, C, E | `FeatureControllerTests` (new) | For each Feature that is off: every route it owns, taken from `App.allRoutes`, answers 409, and 200 or its usual answer in another Library where it is on; an account with no access still gets 404 |
| A, B, C, E | the same | A search, a Batch op and an export that name something of it are a 409; the main page has no tab, entry or control of it; `?view=triage` opens Browse |
| A, B, C | `SearchServiceTests` | A name of an album, a Location or a Person finds nothing by Search text while its Feature is off, and does again once it is on |
| B | `SearchMapTests` | With Locations off the map counts GPS positions alone, and a Map area holds just what its pin counted |
| B, C | `TriageControllerTests` | The summary and the badges leave out the to-do of a Feature that is off |
| C | `ImportPipelineServiceTests` | With People off a photo of a face is imported with no Face, no Person and no mark; with it on the mark is set, also where there is no face |
| C | `ExternalFolderRefreshTests` | A rewritten picture with People off keeps its former Faces and loses the mark |
| D | `FaceScanServiceTests` (new) | Turning People on finds the faces of what was missed, once, and leaves corrected Faces of marked assets alone |
| D | the same | Turned off in the middle it stops; a new start goes on with the rest |
| D | the same | An original that cannot be read stays for the next run, and one that cannot be decoded does not |
| D | the same | An asset recycled meanwhile gets no Face; the Background task ends at its total |
| D | the same (PostgreSQL alone proves it) | The job and a Face correction meet with no deadlock |
| E | `LibraryServiceTests` | Turning Triage off sorts Triage, the Trash's marks, folders and Locations, and the stats; another Library's Triage stays |
| E | the same | An import that completes around the change ends up sorted, whichever commits first |
| E | `StartupTests` | A start sorts what a crash left triaged |
| E | `ImportControllerTests` | An account with Import alone uploads into the top folder while Triage is off |
| F | `SetupFormControllerTests`, `LibraryActionControllerTests` | The choices are the new Library's from its first request; a refused form keeps them; a request that does not ask gets the Defaults |
| A | `scripts/test-js/search-params.test.mjs` | Seeding drops what is off, and only that |

The rest of the page is checked in the browser: each Feature off, in Browse, Triage, the Trash, Asset detail, Curation and
the settings pages, in both themes.

## Glossary updates

- **Feature** (new): One of Triage, Albums, Locations and People, which a Library can be without. An Admin turns it off and
  on for a Library, and whoever creates a Library picks its Features. Off, it is nowhere in the app and its data is kept,
  but for what was in Triage, which is sorted. _Avoid_: Module, Option, Capability.
- **Triage**: a Library can have it turned off; its imports then go to the root folder unless they have a destination, and
  it has no Sequences and no Curation.
- **Sort**: turning Triage off sorts everything in it.
- **Import**: lands in Triage, in the root folder of a Library without Triage, or in a chosen folder.
- **Background task**: adds the search for faces in the assets that were imported while People was off.
- **Setting**: a Feature's switch is a Library setting.

## Grilling session

Answered by the planner with its recommended answers, as the brief asks.

1. **Per server or per Library?** Per Library. The card asks for it when a Library is created, and Setup creates the first
   one. The Settings have that scope already. *Other options*: per server, simpler but it contradicts the card; both, which
   Defaults and overrides give for free.
2. **Settings, or columns of the Library?** Settings. Form, validation, cache and "takes effect at once" exist, and a
   Library is cached for good because nothing changes one. *Other option*: columns on `repository`, with a form and a cache
   of their own.
3. **How do the forms ask without repeating markup?** One partial over the group's registry entries. The next card then
   adds a line, not a field. *Other options*: a second Setup step, which is a new kind of page for four boxes; a link to
   Settings after creation, which is not asking.
4. **What does a request for a feature that is off get?** A 409 in words. The page shows those, and it is not a matter of
   access. *Other options*: 404, whose text the page does not show; 403, which means a missing Permission; dropping the
   filter, which would match more assets than asked for.
5. **Where is that checked?** Once, by path, after the login. *Other options*: a decorator on about 50 routes, which a new
   route can miss; a class decorator, which cask runs before the login, so it would tell outsiders that a Library exists.
6. **What becomes of the photos in Triage?** They are sorted (D1). The card says "disable triage as a concept", and then no
   photo may still be triaged. *Other options*: keep the mark and ignore it, at the price of a rule in every read; refuse to
   turn Triage off until it is empty, which is safe but leaves the user with the work; show them in Browse as triaged, which
   keeps the concept and hides them from Guests.
7. **Where do new photos go?** Into the root folder, where a sort puts folderless ones today. *Other options*: a folder
   named by date or Import, which nobody asked for; no folder, which breaks the rule that a sorted asset is in one.
8. **Confirm by a dialog?** No: a notice at the switch, with the count. The Watch folder form warns of deleted files the
   same way. *Other option*: a dialog on Save, new for these pages.
9. **Does Curation go with Triage?** Yes (D2). A sorted asset carries no Sequence. *Other option*: Sequences for sorted
   assets, a change of the model.
10. **Does the map go with Locations?** No (D3). It shows GPS positions without them. *Other option*: hide it, which would
    take away more than the card names.
11. **How does the job know what is missing?** By a mark on the asset. *Other options*: assets with no Face, which would
    search every landscape again at each switch; a list of what was imported while off, which a refresh and a crash can
    get wrong; the date of the switch, which breaks with several changes.
12. **A queue or a run?** A run that reads what is unmarked. The mark survives a restart by itself. *Other option*: a
    `QueuedPipeline`, which would hold a whole Library in the queue and needs a refill at the start all the same.
13. **Threads of its own?** No, the import's. Each thread holds a decoded image and a detector, which `ImportParallelism`
    budgets. *Other option*: a pool of its own, faster beside an import but over the memory budget.
14. **Names of people in Search text while People is off?** Not matched, likewise for albums and Locations: a result nobody
    can explain is worse than none. *Other option*: keep matching, no change of code.
15. **The to-dos of a Feature that is off?** Left out: nobody could do them. *Other option*: keep all four.
16. **Organize for uploads that arrive sorted?** No (D4). *Other option*: require it.
17. **Does the next card change the design?** It adds a case (**Room for the next card**). *Other option*: build a switch
    for it now, with nothing behind it.
