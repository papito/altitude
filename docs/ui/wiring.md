# Frontend wiring: pages, modules, events and the Selection

How a page starts, how its modules and events fit together, the htmx 4 rules, and the Selection. `js/` paths are under
`altitude/static/`.

## Do

- **Change the Selection through the `selectedAssets` store alone**, and ask its `isAll` before you read its IDs or its
  size. In the all state `toArray()` is empty and `size` is 0, though everything is selected (**Selection**).
- **Start an action on the Selection with `startBatchOp`** (**Batch ops**, `docs/ui/batch-ops.md`).
- **End an action on given IDs with `afterChange({ assetIds })`** (`js/assets/after-change.js`), never with the store's
  `deselect`. After Select all `deselect` turns every loaded cell into a picked one, and the next Batch op would take
  those with no confirmation.
- **Take an asset off the grid by telling `afterChange` that it `left`**, or where only the grid is left to update, with
  `removeAssetsFromGrid` (**Do**, `docs/ui/results.md`).
- **Search through `runSearch`, and describe the results on show by `shownParams()`** (**Do**,
  `docs/ui/search-panel.md`).
- **Announce what happened by an event named in `Const.events`**, dispatched on `document.body`, and handle it in its
  domain's module of `js/listeners/`. Key nothing on a request's URL. A template writes the event's string, so renaming
  one changes both.
- **Let a success event carry all that its listener needs**: the assets' IDs, or the search that matched them. By the
  time it fires, its dialog may be closed and other results on show.
- **Write a hydrator that can run twice on the same nodes**, and call it from `js/fragments/index.js`. The page's first
  hydration and that of a swap can overlap.
- **Add a module that the tests run under Node to the DOM-free list of `eslint.config.js`.**

## Template Layout

- **A page with the nav** includes `html_common`, which holds the snackbar and the dialog hosts, and loads
  `js/lib/json-enc.js`, since the nav's dialogs post JSON. Login, setup and the migration page have `header_common`
  alone.
- The lists of the explorer's Folders, Albums, Locations and Fields tabs are rendered in the browser
  (`js/common/folder-tree.js`, `album-list.js`, `location-list.js`, `field-list.js`), and their partials are shells.
  The server renders the People tab's.

**A new nav page** outside the main app has a module that registers its own Alpine components, then calls
`startNavPage()` (`js/nav-page.js`), which starts Alpine, and then registers its listeners. What that starts is a small
app:

- It hydrates `modal` fragments and choice menus, and no other kind of fragment.
- A component that the nav or its dialogs use is registered twice, in `js/nav-page.js` and in
  `js/alpine/components/index.js`.
- Its `app` has `dispatch` and `hydrateFragments` alone. A listener that runs on every page, as those of
  `js/listeners/dialogs.js` do, allows for the rest of `FrontendApp` to be missing.

## JS Directory ↔ Template Mapping

- Put feature logic with the domain it serves, and hydrate swapped markup through `js/fragments/index.js`, whose order
  the hydrators depend on. In the results hydrator, bind infinite scroll before the page window, so that duplicate cells
  are gone before the window is calculated.
- `js/global.js` runs on every page, also without Alpine, so it imports no editing module: the Edit panel registers its
  keyboard access through `js/common/edit-keys.js`.
- Keep logic that can run without Alpine in a plain module beside its component, for the tests under Node.
- The theme and explorer dock boot scripts run before the first paint and cannot import. Keep their storage keys, sides
  and default shares equal to those of the modules that change these settings.
- `js/common/content-urls.js` alone builds the URL of an asset's Preview or Display image. The server gives the URL of
  any other content (`Urls.Content`). Whoever keeps an External asset keeps its content key too (`data-content-key`
  on a cell's image, `contentKey` elsewhere): the URL of its unedited Preview needs it.
- A new drag source swallows the click of its release by `js/search-results/click-suppression.js`. One with inertia arms
  `suppressClickAfterRelease()` as the drag starts, since its `end` can come after the click.

## Alpine.js Stores

`js/stores/app-stores.js` registers the stores. The nav pages have only those of `registerHtmlCommonBindings()`:
`modal`, `snackbar` and `imageDetailLoading`.

- `searchParams` is the only place that holds what is searched (**Do**, `docs/ui/search-panel.md`).
- `resultsTotal` belongs with `shownParams()`. It can be capped ("10000+"), so word it by its `label`.
- `sequencesToCurate`: only `refresh()` sets its `count`, never arithmetic in the browser. It is null until the first
  answer.
- `backgroundTasks`: only `js/listeners/background-tasks.js` writes it.
- `modal` and `snackbar` are used through `js/common/modal.js` and `js/common/snackbar.js`, never written to, and
  the stores of `Const.context` through `js/context.js`.

**View state that is no store.** State of one component or module is its own data, remembered in `localStorage` under a
key of `Const.localStore`. Modules that share a key each write only their own fields of it (`writeStoredFields`,
`js/common/stored-state.js`).

**What a component is for.** Alpine keeps markup in step with state. Routing, and when a request is sent, stay with htmx
and the events.

- Repeat no state that the browser owns, such as whether a menu is open, in a flag of a component.
- Give a cell of the grid no component. One listener serves them all, and the store paints them.
- Keep an expression in a template to a property read or one method call, since nothing lints it.

## DOM Addressing Convention

`Const.attributes` (`js/constants.js`) names the attributes that templates and modules share, and says where each sits
and who reads it. A new shared one goes there. A module's own hooks, and what configures a fragment
(`data-app-dialog-*`, `data-app-success-*`), are read from `dataset` directly.

- **`data-asset-id` belongs to the grid's thumbnail boxes**, and a lookup by it finds every cell of an asset. Anything
  else that names an asset has an attribute of its own, such as `data-app-asset-id` or `data-frame-id`.
- Two controls whose clicks are both heard on the body need two attributes, as the two Dock side menus have.

## Event Flow

**A declared outcome.** A dialog, or an element that issues a request, says by `data-app-success-event` and
`data-app-success-detail` what its success means. What only the server knows comes in the `App-Success-Detail` header of
a dialog's answer, and is merged over that detail.

**The outcome of an htmx request** is settled in `js/listeners/htmx-requests.js`, but for one that opens or submits a
dialog, which is left to `js/listeners/dialogs.js`, so that a failure is reported once:

| Answer | What happens |
|---|---|
| 401 | The window goes to the login (**Requests and a refused session**) |
| A plain-text 409 | Its text, as a warning |
| A plain-text 403 or 503 | Its text, as an error |
| Any other 400 or above | Plain words, or the `fallback` of `reportFailure`, as an error. The text of a 400 or a 404 is not shown |
| A 404 of a search, with `App-Not-Found` | No failure: the page searches on without the folder, album or Location that is gone (`js/search-results/not-found.js`) |
| A 200 with `HX-Retarget: this` | A refused form, swapped in with its errors. No success event, unless a dialog's answer has `App-Success-Detail` too: it was carried out, and has more to say |
| Any other success | The declared event. A source with `role="tab"` is marked selected |
| None at all | Nothing is said, except of a dialog's submit |

`data-app-silent-failure` on the element suppresses the report. It is for a poll alone, whose next tick tries again.

**Hydration.** `hydrateAppFragments` runs on the nodes that a swap inserted, in the turn of the swap: before Alpine has
initialized them and before htmx has processed them.

**An action with a dialog takes two events**: one asks for the dialog, whose form is the request, and the other is the
dialog's success event. An action by a drop and from a dialog follows up through one function of
`js/assets/asset-actions.js` (`assetsMoved`, `assetsAddedToAlbum`, `assetsAddedToLocation`).

**A change of People** announces `peopleChanged`, after which the People tab reloads its panes and Triage its summary
and every loaded cell's TODO rows. Patch no cell's text, since a name can move a Person to another bucket.

- After a change to assets, `afterChange` announces it, with `detail.countsOnly`, for the People tab alone.
- A merge announces `personMerged`. Only results that name one of the two people are searched again, with the
  destination in the source's place.
- A rename or a merge in the Detail panel is a Face correction, and announces `peopleChanged` alone (**Detail panel**,
  `docs/ui/detail.md`).
- **A name that is taken** offers to merge the renamed Person into the one who has it, by `confirmPersonMerge` with
  `keepDirection: true`, so that the holder's ID survives. Without the flag the Person with fewer Faces is the source.
  Whoever includes `person_name_taken` gives it an `x-data` scope.

## Requests and a refused session

A 401 of any request, a silent poll's and a dialog's too, redirects to the login with a return to the current page. Pass
`isUnasked` to the HTTP client for a background read, such as the folder tree's poll: the page then stays, with its
Selection, scroll position and form inputs, and the caller stops polling.

**Use the HTTP client** (`js/http/client.js`) **for a JSON route**, and for a partial (`readPartial`) only where:

- Only the latest answer may show, as with a combobox's options or the Detail panel.
- The answer goes to several places, as the TODO rows do to every cell of each asset.
- The progress of the request matters, as an upload's does.
- A dialog only reads something. An htmx request from inside a dialog is its submit, and its success closes the dialog.

Such a caller reports its own failure: a JSON refusal (`{"error": …}`) by `getHttpErrorMessage`, a plain-text one by
`reportHttpFailure` (`js/common/request-failure.js`), and a read that the user did not ask for by
`reportUnaskedReadFailure`. Override `validateStatus`, with `allowHttpStatuses`, only on a call that handles the status
itself.

Requests have no default timeout, because operations such as a purge can take minutes. A caller that needs a deadline
sets `Const.http.requestTimeoutMs`. With `htmx.ajax`, set it on the request context at `htmx:config:request`, as
`loadCurationShell` does.

## HTMX 4 conventions

The global config is the `htmx-config` meta of `includes/header_common`. Some htmx 2 markup still parses and is silently
ignored.

Attributes:

- **Inheritance is explicit**: give each element that issues a request its own `hx-target` and `hx-swap`.
- A form that posts JSON has the boolean `hx-json-enc`.
- **An element has one request out at a time.** By default the next one waits for it, and any after that is silently
  dropped until it lands. `hx-sync="replace"` aborts the one that is out, for a load of which only the latest counts,
  and `hx-sync="drop"` is for a submit that must not be sent twice. An `htmx.ajax` call with no `source` is issued from
  its target, so all such calls into one target take turns. `#content` has `hx-sync="queue last"`, or the last
  of several quick searches would be dropped.

`htmx.ajax`:

- **Name a `source` for a POST or a PUT**, with `hx-json-enc` for a JSON body and no named field in it. Without one htmx
  uses the target as the source, and sends every named field inside the target beside the `values`: a dialog host keeps
  its last fragment, so the fields of the dialog last opened there would go along.
- Each of `values` arrives as text, a null as "null". Spread `viewVals()` and `triagedVals()` of `js/context.js`, which
  are empty where there is nothing to say.

Lifecycle events:

- Read the request's context through the helpers of `js/common/htmx-events.js`.
- `htmx:after:request` comes before the answer is swapped in, and `preventDefault()` on it drops the swap. With no
  answer at all `htmx:error` fires instead. `htmx:finally:request` fires for both.
- **An element that has left the DOM dispatches its events on `document`.** Register a listener that must hear of such a
  late answer, as the dialogs' must, there and not on the body.
- `htmx:after:settle` fires on the target once per swap, with the inserted nodes in `detail.newContent`. A 204 swaps
  nothing, so it has none.

Swaps:

- **Keep `defaultSettleDelay` at 0.** A settle would copy each old element's attributes onto the new one with its ID after
  Alpine has initialized it: an `x-show` element would go back to `display: none`, and the focused field of a form that
  swaps itself would show its old value.
- A 204, a 304, a 4xx and a 5xx are never swapped in (`noSwap`), so an error body is seen only where a listener shows
  it.
- htmx's Alpine extension is not loaded, so morph only markup that has no Alpine in it.

**A WebSocket** (`hx-ws.js`) carries three live feeds: the import status (`js/import-status.js`), the progress feed
(`js/listeners/background-tasks.js`) and the migration feed (`js/migration-page.js`).

- Give the element with `hx-ws:connect` no `hx-target`. A message is JSON, and one with `content` is swapped into the
  `target` that it names. `hx-ws` would swap in a message that is not JSON as it is, so each module drops it.
- `hx-ws` tries a refused handshake again for ever, unless the page cancels `htmx:ws:before:connection`.
- It connects again after a close with 1013 (the account has changed), and not after one with 1008 (its sessions were
  revoked). After a change of its own password the page swaps the element for a copy, which connects
  (`js/listeners/account.js`).
- It closes the socket of a hidden tab, with the code 1000, which can arrive after the tab's return. So `htmx:ws:close`
  means a lost connection only in a visible tab and with another code, and `reconnectCodes` includes 1000.
- A feed that reopens has missed messages: read again what it keeps current, and forget the state of the Library's files
  (`js/listeners/library-files.js`), which may have changed twice meanwhile.
- The migration page's `hx-config` turns off the reconnecting, which it does itself, and the closing of a hidden tab's
  socket, as the tab's title shows the progress.

## Selection

The `selectedAssets` store (`js/search-results/selection.js`) holds the IDs of the **picked assets**, or after Select
all the **all state** (`isAll`): everything the results hold, in the grid or not, but the
Exclusions.

- **The all state has no IDs to send.** A request names the search (`shownParams()`) and the Exclusions
  (`excludedIds()`, as `exceptIds`). Its number is the results' total, which can be capped, so word it by the store's
  `label`, `allLabel` or `countLabel`, and ask `isAllExcluded` whether nothing is left to act on.
- **Listed matches** (`mayIncludeUnseen`) are picked assets that Select strong listed in a Describe search. Many can have no cell in the grid, so `startBatchOp` has every op on them confirmed first (**Batch ops**,
  `docs/ui/batch-ops.md`). They stay listed as assets are unpicked or added, until the Selection is emptied or replaced.
- Unpicking an asset ends the all state, and so does `deselect([])`: the assets with a cell in the grid are then the
  picked ones.
- **The store alone paints the cells** (`selected`, `excluded`, `masked`). Never read those classes to learn what is
  selected.
- **Code that puts cells into a grid has the store paint them** (`paintCells`), as the server renders every cell
  unpainted. Code that adds or removes cells calls `noteGridChange()`, by which the group headers count again.
- Leave the thumbnail box in place when you change anything else of a loaded cell, or its paint is lost.
- Every results fragment that lands clears the Selection, that of the map's crowded-pin panel too. So a search that the
  user starts goes through `leaveSelection` (`js/search-results/leave-selection.js`), which asks first. One that a script
  starts, such as `searchAgain()`, does not.
- An action unpicks the assets it took, shown in the grid or not. What was picked while it ran stays, and so do the
  assets that the answer names as left where they were.
- A modifier counts as Ctrl or Cmd on every platform, since a Mac's browser turns Ctrl+click into its context menu.

### Select all

The button beside the total and the shortcut dispatch one event, `selectAllRequested`. It always enters the all state,
also when every match is picked or loaded already, so that what follows is always confirmed.

A Describe search has no Select all, and the key only warns. Its matches could change before an op, so Select strong picks
the ones that the server lists at the press (`js/search-results/select-strong.js`). The list is dropped if, before it
arrives, the results or the Selection change, or a dialog on the Selection is asked for or opens. Any other dialog leaves
it alone.

- `global.js` keeps the key from the browser only where a listener cancelled the event. No other event here is answered.
- The key is the browser's while anything is open over the page. A new menu or panel that is no popover has to be added
  to `isSomethingOpen` in `global.js`.
