# Frontend wiring: pages, modules, events and the Selection

Read this before adding a page, partial, module, event, request or store, or changing how an action
uses the Selection. Paths under `js/` are relative to `altitude/static/`. Domain terms are defined in
[CONTEXT.md](../../CONTEXT.md).

## Do

Acting on assets:

- **Change the Selection through the `selectedAssets` store alone**, and ask its `isAll` before you read its IDs or its
  size. After Select all `toArray()` is empty and `size` is 0, though everything is selected (**Selection**).
- **Start an action on the Selection with `startBatchOp`** (`js/assets/batch-op.js`), which asks for a confirmation
  after Select all (**Batch ops**, `docs/ui/batch-ops.md`).
- **End an action on given IDs with `afterChange({ assetIds })`** (`js/assets/after-change.js`), never with the store's
  `deselect`. After Select all `deselect` turns every loaded cell into a picked one, and the next Batch op would take
  those with no confirmation.
- **Take an asset off the grid by telling `afterChange` that it `left`**, or with `removeAssetsFromGrid`
  (`js/search-results/cell-removal.js`) where only the grid is left to update. Either keeps the total, the group
  headers, the next page's cursor and the Selection right.
- **Describe the results on show by `shownParams()`**, never by the rest of the `searchParams` store, which can hold a
  newer search that is still out or has failed.
- **Search through `runSearch`** (`js/search-results/search.js`), and pass only what you know, such as a sort or a
  folder. The store supplies the rest.

Requests and events:

- **Follow HTMX 4 conventions on every element that issues a request.** Some htmx 2 markup still parses, and part of it
  is silently ignored.
- **Send a request by htmx, or through the HTTP client (`js/http/client.js`) where the caller must see the answer first**
  (**Requests and a refused session**). Never call `fetch()` on a route, which would miss the login redirect. The
  exceptions are originals requested as media, and the downloads of an Export (`js/fragments/export.js`).
- **Announce what happened by an event named in `Const.events`**, dispatched on `document.body`, and handle it in its
  domain's module of `js/listeners/`. Nothing is keyed on a request's URL. A template writes the event's string, so
  renaming one changes both.
- **Let a success event carry all that its listener needs**: the assets' IDs, or the search that matched them. By the
  time it fires, its dialog may be closed and other results on show.

Markup and modules:

- **Put no `<style>` and no module script in an HTMX partial.** A swap carries markup, which the page hydrates by its
  `data-app-*` attributes. What a partial would script, the page does once.
- **Find an element by a `data-*` attribute that says what it is**, never by its position or by a class that styles it
  (**DOM Addressing Convention**).
- **Write a hydrator that can run twice on the same nodes**, and call it from `js/fragments/index.js`. The page's first
  hydration and that of a swap can overlap.
- **Reach a store by its name in `Const`**, as `Alpine.store(Const.state.modal)`, never by the string. Only a template's
  binding and a `$watch` expression spell one out.
- **Never call `Alpine.initTree` on swapped markup.** Alpine's mutation observer initializes it.
- **Keep a module free of the DOM where its header says that the tests run it under Node** (`scripts/test-js/`,
  `make test-js`).

## Template Layout

`views/` holds the full pages, `includes/` what a template includes, and `htmx/` the partials, which the controllers of
`routes/web/partial/` answer through `BaseController.htmlResponse`.

| Page | Includes | Started by |
|---|---|---|
| The main page (`index`) and the style guide | `header_common`, the nav, `html_common` | `initApp()` (`js/app.js`) |
| The nav pages: Import (`pipeline`), Users, Custom fields, the settings pages (`settings`, `statistics`, `backup`, `preferences`) | the same | a module of its own, which calls `startNavPage()` (`js/nav-page.js`) |
| Login and setup | `header_common` alone | nothing on the login page; on the setup page `js/setup-page.js`, which starts its background and reports a failed submission |
| The migration page | `header_common` alone | `js/migration-page.js`, with Alpine and one component (**Migration page**, `docs/ui/pages.md`) |

- A page with the nav needs `html_common`, which holds the snackbar and the four dialog hosts, and `js/lib/json-enc.js`,
  since the nav's dialogs post JSON.
- `page_title` names the Library in the tab's title. Login, setup and the migration page have no Library and write their
  own `<title>`.
- The partials of the explorer's tabs are shells, whose lists the browser renders (`js/common/folder-tree.js`,
  `album-list.js`, `location-list.js`, `field-list.js`). Only the People tab's come from the server.

**A new nav page** has a module that registers its own Alpine components, then calls `startNavPage()`, which starts
Alpine, and then registers its listeners. What that starts is a small app:

- It hydrates `modal` fragments and choice menus, and no other kind of fragment.
- It registers only the components that the nav and its dialogs use. One added to either is registered twice, in
  `js/nav-page.js` and in `js/alpine/components/index.js`.
- Its `app` has `dispatch` and `hydrateFragments` alone, so a listener that runs on every page, as those of
  `js/listeners/dialogs.js` do, allows for the rest of `FrontendApp` to be missing.

## JS Directory ↔ Template Mapping

Keep `frontend-app.js` as the composition root. Place feature logic with the domain it serves and hydrate
swapped markup through `js/fragments/index.js`. Preserve the ordering that hydrators depend on. Within the
results hydrator, bind infinite scroll before calculating the page window so duplicate cells are removed first.

- `js/global.js` runs on every page, including pages without Alpine. The Edit panel registers its keyboard
  access through `js/common/edit-keys.js` so that global shortcuts can run without loading the editing modules.
- Keep logic that can run without Alpine in a plain module alongside its component. The Curation modules
  use this pattern to test input handling, read-ahead, stage state and write outcomes under Node.
- The theme and explorer dock boot scripts set attributes before the first paint. They cannot import the
  shared modules, so keep their storage keys, supported sides and default shares in sync with the modules
  that change those settings later.

### Key Files

What these hold, or which other file they have to match, does not show in their names.

| File | What to know |
|---|---|
| `js/context.js` (`window.ctx`) | The Library's ID, the Permissions held, and the view as request values. Spread `viewVals()` and `triagedVals()` into a request: they are empty where there is nothing to say, since a null would go out as the text "null" |
| `js/common/content-urls.js` | The one place the browser builds the URL of an asset's content, as `Urls.Content` is on the server. An External asset's original and unedited Preview need the key of their content, which the server gives with the asset. Whoever keeps the asset keeps it too: a cell's image as `data-content-key`, Asset detail and a map cell as `contentKey` |
| `js/common/context-menu-markup.js`, `includes/menu_ctrl` | Two builders of one menu markup, in the browser and on the server. Change both together (**Context menus**, `docs/ui/dialogs.md`) |
| `js/common/name-key.js`, `js/common/clipping.js` | Mirrors of the server's `NameKey.of` and of the sampling in `ImageMeasurement`. Change both sides together |
| `js/common/failed-images.js` | Marks every image of the Library that does not load, on every page (`js/global.js`), for the grey tile, and requests them again (**Files that cannot be reached**, `docs/ui/results.md`) |
| `js/common/anchored-panel.js` | Places the panels of the `contextMenu` component alone, which close on scroll. A panel that follows its trigger uses CSS anchor positioning, as the popover dialog and the comboboxes do |
| `js/search-results/click-suppression.js` | How a drag swallows the click that its release fires. A new drag source uses it. One with inertia arms `suppressClickAfterRelease()` as the drag starts, since its `end` can come after the click |
| `includes/html_common` | Holds Asset detail's toolbar too. The asset's fragment swaps in below it |

## Alpine.js Stores

`initializeFrontendStores()` (`js/stores/app-stores.js`) registers all of them. The nav pages have only what
`registerHtmlCommonBindings()` does: `modal`, `snackbar`, `imageDetailLoading` and the focus plugin. A page registers
them once, before `Alpine.start()`.

| Store | What to know |
|---|---|
| `selectedAssets` | **Selection** |
| `searchParams` | What is searched, and the only place it lives. The URL seeds it as the page loads, and is never read again. Beside it is the search whose results are on show, `shownParams()` (**Search parameters**, `docs/ui/search-panel.md`) |
| `currentView` | Written once, as the page loads: the view changes only by going to another page |
| `resultsTotal` | The total of the results on show, so it belongs with `shownParams()`. A capped one ("10000+") says only that there are more than the cap, so `decrement` leaves it alone. Word it by its `label` |
| `sequencesToCurate` | `count` is null until the first answer, and only `refresh()` sets it, never arithmetic in the browser |
| `backgroundTasks` | The progress feed's latest `message`, null while nothing is known, and what the footer shows of it. Only `js/listeners/background-tasks.js` writes it: `receive` replaces the message, `turn` puts the next task on the line, and `forget` clears the store once the connection is lost |
| `modal`, `snackbar` | Used through the functions of `js/common/modal.js` and `js/common/snackbar.js`, never written to |
| `Const.context.repoId`, `gridMetadataFields` | Used through `js/context.js` alone, as `getRepoId()` |

**View state that is no store.** State that one component or module uses is its own data, remembered in `localStorage`
under a key of `Const.localStore`, whose comments say what each holds. Modules that share a key each write only their
own fields of it (`writeStoredFields`, `js/common/stored-state.js`), as the Detail and Edit panels do under
`assetDetailView`.

**What a component is for.** Alpine keeps markup in step with state. Routing, and when a request is sent, stay with htmx
and the events.

- What the browser owns, such as whether a menu is open, no component repeats in a flag of its own.
- A cell of the grid has no component. One listener serves them all, and the store paints them.
- A component may render data it already holds with `x-for`, as the Edit panel does its sliders.
- Keep an expression in a template to a property read or one method call, since nothing lints it.
- Alpine cannot reuse a template, so a repeated card or row is a Twirl block. Twirl owns `@`, so write `@@click`.

## DOM Addressing Convention

`Const.attributes` ([constants.js](../../altitude/static/js/constants.js)) names the attributes that templates and
modules share, and says where each sits and who reads it. A new shared one goes there. A module's own hooks, and what
configures a fragment (`data-app-dialog-*`, `data-app-success-*`), are read from `dataset` directly.

- **`data-asset-id` belongs to the grid's thumbnail boxes**, and a lookup by it finds every cell of an asset: a Location
  grouping shows one once per Location, so a cell is never looked up by its element's ID. Anything else that names an
  asset has an attribute of its own. The Detail panel and the TODO and Location rows have `data-app-asset-id`, and a
  frame in Curation's rail `data-frame-id`.
- Two controls whose clicks are both heard on the body need two attributes, as the two Dock side menus have.
- A key of `Const.attributes` need not match its attribute: `loupeLevel` is `data-level`, and `sequenceId` is
  `data-app-sequence-id`, which `dataset` reads as `appSequenceId`.

## Event Flow

Custom events say what was done or asked for, and htmx's own how a request went. Both are handled on `document.body`,
but for the dialogs' (**HTMX 4 conventions**).

**A declared outcome.** A dialog, or an element that issues a request, says by `data-app-success-event` and
`data-app-success-detail` what its success means (`readSuccessEvent`, `js/fragments/helpers.js`). What only the server
knows comes in the `App-Success-Detail` header of a dialog's answer, and is merged over that detail.

**The outcome of an htmx request** is settled in `js/listeners/htmx-requests.js`. A request that opens or submits a
dialog is left to `js/listeners/dialogs.js`, so that a failure is reported once, by the same rule, unless the dialog
reports its own refusals (**What a dialog submits**, **A dialog that goes stale**, `docs/ui/dialogs.md`):

| Answer | What happens |
|---|---|
| 401 | The window goes to the login (**Requests and a refused session**) |
| A plain-text 409 | Its text, as a warning |
| A plain-text 403, or 503 (a read past its time limit, files that cannot be reached) | Its text, as an error |
| Any other 400 or above | Plain words, or a message the caller of `reportFailure` passes, as an error. The path and status go to the console. The text of a 400 or a 404 is not shown |
| A 404 of a search, with `App-Not-Found` | No failure: the header names the parameter, of a folder, an album or a Location no longer in the Library. The page says so in the server's words, searches on without it and reads the explorer's list again (`js/search-results/not-found.js`) |
| A 200 with `HX-Retarget: this` | A refused form, swapped in with its errors. No success event, unless a dialog's answer has `App-Success-Detail` too: it was carried out, and has more to say |
| Any other success | The declared event. A source with `role="tab"` is marked selected |
| None at all | Nothing is said, except of a dialog's submit |

`data-app-silent-failure` on the element suppresses the report. It is for a poll alone, whose next tick tries again: the
Import page's would raise an error every 5 s while the server restarts.

**Hydration.** `hydrateAppFragments` runs on the nodes that a swap inserted, in the turn of the swap: before Alpine has
initialized them and before htmx has processed them.

### Shared events

The comments of `Const.events` say what each event means and carries. These have several sources or followers:

| Event | Announce it when | What follows |
|---|---|---|
| `peopleChanged` | A Person's count, name or People bucket may have changed. After a change to assets, `afterChange` announces it, with `detail.countsOnly` | The People tab reloads its panes. Without `countsOnly`, as after a change of a Person, Triage reloads its summary and every loaded cell's TODO rows, and the merge suggestions are read again too |
| `mergeSuggestionBack` | The Undo of a "Not the same person", on the merge suggestions' host | The suggestions are read again, and `detail.personId`'s is shown |
| `personNameEdited` | A Person was renamed in the Results title or the People tab | `peopleChanged`, since a name can move the Person to another bucket. No cell's text is patched |
| `personMerged` | The Merge people modal's merge is done | `peopleChanged`. Only results that name one of the two are searched again, with the destination in the source's place |
| `folderAdded` | Folders were added in `detail.parentId`, by the explorer's Add folder, or by a move that made one, which announces it last | The tree reloads and opens down to that parent. The Triaged folders adopted instead (`adoptedNames`, empty for none) are named |
| `fieldValueDropped` | An asset was dropped on a value or a field of the Fields tab, or a value on an asset | **Fields tab** (`docs/ui/explorer.md`) |
| `batchOpDone` | Only the Batch op confirmation does | **What follows** (`docs/ui/batch-ops.md`). The dialogs that choose a folder, an album or a Location have events of their own |

- A rename or a merge in the Detail panel is a Face correction, and announces `peopleChanged` alone (**Detail panel**,
  `docs/ui/detail.md`).
- **A name that is taken** offers to merge the renamed Person into the one who has it, by `confirmPersonMerge` with
  `keepDirection: true`, so that the holder's ID survives. Without the flag, as after a drop, the Person with fewer
  Faces is the source. The offer's button is Alpine's, so whoever includes `person_name_taken` gives it an `x-data`
  scope.

### From a gesture to the grid

1. A drop, a button or a menu item dispatches its event, with IDs alone.
2. The domain's listener acts through `app.assetActions`, whose requests go through the HTTP client, or asks for a dialog with
   `htmx.ajax`. A drop is of one thumbnail, or of a value of a Custom field on one. The listener passes its asset to
   `startBatchOp` as `droppedId`: if the store `contains` it, the whole Selection goes. An asset that is excluded, or
   not selected, goes alone, with no dialog but that of a field whose values are typed.
3. One function per action does all that follows: the message, then `afterChange` with what the action knows of the
   change, which updates the cells, the Selection and the counts (**Nav refresh**, `docs/ui/pages.md`). A move and an
   add of picked assets come by a drop and from a dialog: `assetsMoved`, `assetsAddedToAlbum` and
   `assetsAddedToLocation` follow up both ways.

An action with a dialog takes two events: one asks for the dialog, whose form is the request, and the other is the
dialog's success event.

## Requests and a refused session

A 401 redirects to login with a return to the current page. The shared htmx listeners handle it even for
silent polls and dialog submissions. The HTTP client does the same for interactive requests.
[Request Lifecycle](../requests-and-access.md#request-lifecycle).

Pass `isUnasked` to the HTTP client for background reads such as folder-tree polling. The caller stops polling on
401 and leaves the Selection, scroll position and form inputs in place.
[External folders in the explorer](explorer.md#external-folders-in-the-explorer).

**Use the HTTP client for a JSON route**, as the actions on assets do, and for a partial only where:

- Only the latest answer may show, as with a combobox's options or the Detail panel.
- The answer goes to several places, as the TODO rows do to every cell of each asset.
- The progress of the request matters, as an upload's does.
- A dialog only reads something. An htmx request from inside a dialog is its submit, and its success closes the dialog.

`readPartial` (`js/http/client.js`) answers a partial's root element.

Such a caller reports its own failure: a JSON refusal (`{"error": …}`) by `getHttpErrorMessage`, and a plain-text one by
`reportHttpFailure` (`js/common/request-failure.js`), which is the rule of the table above, or by
`reportUnaskedReadFailure` for a read the user did not ask for. For any other failure,
`getHttpErrorMessage` answers plain words for its kind (an answer with no reason, a timeout, no connection, a script
error) and writes the details to the console. Override `validateStatus`, with
`allowHttpStatuses`, only on a call that handles the status itself.

Requests have no default timeout because operations such as purge can take minutes. A caller that needs a
deadline sets `Const.http.requestTimeoutMs`. With `htmx.ajax`, set the timeout on the request context at
`htmx:config:request`, as `loadCurationShell` does.

## HTMX 4 conventions

The global config is the `htmx-config` meta of `includes/header_common`.

Attributes:

- **Inheritance is explicit.** Each element that issues a request has its own `hx-target` and `hx-swap`. A parent's
  counts only when written with `:inherited`, which nothing here does.
- **A trigger's filter follows the event's name with no space**: `every[document.visibilityState === 'visible'] 5s`,
  `click[!event.shiftKey]`. The htmx 2 form `every 5s […]` parses, and its filter is silently dropped.
- **Extensions start by their script being on the page.** There is no `hx-ext`. A form that posts JSON has the boolean
  `hx-json-enc`.
- **An element has one request out at a time.** By default the next one waits for it, and any after that is silently
  dropped until it lands. `hx-sync="replace"` aborts the one that is out, for a load of which only the latest counts,
  and `hx-sync="drop"` is for a submit that must not be sent twice. An `htmx.ajax` call with no `source` is issued from
  its target, so all such calls into one target take turns.

`htmx.ajax`:

- **A POST or a PUT names a `source`.** Without one htmx takes the target for it, and sends every named field inside the
  target beside the `values`. A dialog host keeps its last fragment, so the fields of the dialog last opened there would
  go along. The source has `hx-json-enc` for a JSON body, and holds no named field. The one such call is for the dialog
  of a Batch op, a folder's Export included, and names the main page's footer (**Batch op confirmation**,
  `docs/ui/batch-ops.md`).
- Each of `values` arrives as text.

Lifecycle events:

- The request's context is `event.detail.ctx`. Read it through the helpers of `js/common/htmx-events.js`.
- `htmx:after:request` comes before the answer is swapped in, and `preventDefault()` on it drops the swap. With no
  answer at all `htmx:error` fires instead. `htmx:finally:request` fires for both.
- **An element that has left the DOM dispatches its events on `document`.** A listener that must hear of such a late
  answer, as the dialogs' must, is registered there and not on the body.
- `htmx:after:settle` fires on the target once per swap, with the inserted nodes in `detail.newContent`. A 204 swaps
  nothing, so it has none.

Swaps:

- **Nothing settles** (`defaultSettleDelay` is 0). A settle would copy each old element's attributes onto the new one
  with its ID, then restore the new ones after Alpine has initialized it. An `x-show` element would go back to the
  server's `display: none`, and the focused field of a form that swaps itself would show its old value. A `settle:0` in
  a swap only restates this.
- A 204, a 304, a 4xx and a 5xx are never swapped in (`noSwap`), so an error body is seen only where a listener shows
  it.
- An `innerHTML` or `outerHTML` swap that replaces the focused element focuses the new one of its ID, with a plain
  `focus()`. `js/common/focus.js` puts its ring back as it was (**Keyboard focus**, `docs/ui/themes.md`).
- htmx's Alpine extension is not loaded, since the one morph swap here is of plain text
  (`includes/files_unreachable`).

**A WebSocket** (`hx-ws.js`) carries a live feed to three pages:

| Page | Feed | Module |
|---|---|---|
| Import | The import status feed (**Import page**, `docs/ui/pages.md`) | `js/import-status.js` |
| Main, but not for a Guest | The progress feed (**The progress feed**, `docs/progress.md`) | `js/listeners/background-tasks.js` |
| Migration | The migration feed (**The migration feed**, `docs/migrations.md`) | `js/migration-page.js` |

- The element with `hx-ws:connect` has no `hx-target`. Each message is JSON. An Import status names the element it
  replaces (`target`, `swap`, `content`). A message with no `content`, as all of the other two feeds', swaps nothing.
  One that is no JSON would be swapped in as it is, so each module drops it.
- A refused handshake is tried again for ever, unless the page cancels `htmx:ws:before:connection`, as the Import page
  does after `MAX_RECONNECTS` failures.
- It connects again after a close with 1013 (the account has changed), and not after one with 1008 (its sessions were
  revoked). After a change of its own password the page swaps the element for a copy, which connects
  (`js/listeners/account.js`).
- The migration page turns off two things in its element's `hx-config` (`ws`): reconnecting, which it does itself, and
  closing a hidden tab's socket, as the tab's title shows the progress.
- `hx-ws` closes the socket of a hidden tab. That close has the code 1000 and can arrive after the tab's return, so
  `htmx:ws:close` means a lost connection only in a visible tab and with another code. The `htmx-config` meta adds 1000
  to the codes after which `hx-ws` connects again. When the socket reopens, the Import page reads its history again, and
  the progress feed sends its whole state. `js/listeners/library-files.js` forgets the state of the
  Library's files with a lost connection and at each `htmx:ws:after:connection`, as it may have changed twice meanwhile
  (**Files that cannot be reached**, `docs/ui/results.md`).

## Selection

The `selectedAssets` store ([selection.js](../../altitude/static/js/search-results/selection.js)) holds one of two
forms:

- **Picked assets**: the set of their IDs.
- **The all state** (`isAll`), after Select all: everything the results hold, in the grid or not, but the Exclusions. It
  has no IDs to send: a request names the search (`shownParams()`) and the Exclusions (`excludedIds()`, as `exceptIds`).

Unpicking an asset ends the all state, and so does `deselect([])`. The assets with a cell in the grid are then the
picked ones, without those unpicked and the Exclusions. How many the all state holds is the results' total, which can be
capped, so word it by the store's `label`, `allLabel` or `countLabel`, and ask `isAllExcluded` whether nothing is left
to act on.

**Painting the cells.** The store alone sets `selected`, `excluded` and `masked` (while a drag takes them) on the
thumbnail boxes, and nothing reads those classes to learn what is selected.

- The server renders every cell unpainted. Code that puts cells into a grid has the store paint them, and them alone
  (`paintCells`), as a page that arrives does.
- The DOM is not reactive. Code that adds or removes cells calls `noteGridChange()`, by which the group headers count
  again (**Group headers**, `docs/ui/results.md`).
- Any other change to a loaded cell, such as a new TODO row, folder path or Preview, leaves its thumbnail box in place,
  and the paint with it.

What else changes the Selection:

- Every results fragment that lands clears it, that of the map's crowded-pin panel too.
- An asset whose cells leave the grid by an action leaves the Selection with them, picked or excluded (`forget`). The
  next Batch op would otherwise take one that is no longer shown, or the total would no longer fit the Exclusions.
- An action unpicks the assets it took, shown in the grid or not. What was picked while it ran stays, and so do the
  assets that the answer names as left where they were. The answer of the Move to folder dialog only counts those, so
  there the page tells the External ones by their cells.
- A modifier counts as Ctrl or Cmd on every platform, since a Mac's browser turns Ctrl+click into its context menu.

### Select all

The button beside the total and Ctrl/Cmd+A are two ways to one event, `selectAllRequested`. It always enters the all
state, also when every match is picked or loaded already, so that what follows is always confirmed.

- `global.js` reads no store to decide. It dispatches the event, and keeps the key from the browser only where a
  listener cancelled it. The one in `js/listeners/assets.js` does so where the server rendered the button and the
  results hold something. No other event here is answered.
- The key is the browser's while anything is open over the page (`isSomethingOpen` in `global.js`). A menu or panel that
  is a popover is covered. One that is none has to be added there.
