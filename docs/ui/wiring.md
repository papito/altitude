# Frontend wiring: pages, modules, events and the Selection

`js/` paths are under `altitude/static/`.

## Do

- **Change the Selection through the `selectedAssets` store alone**, and check `isAll` before you read its IDs or size.
  In the all state `toArray()` is empty and `size` is 0, though everything is selected (**Selection**).
- **After an action on given IDs call `afterChange({ assetIds })`** (`js/assets/after-change.js`), with `left: true`
  where they leave the results. It unpicks those alone. Never call the store's `deselect` for this: after Select all it
  turns every loaded cell into a pick, and the next Batch op takes them with no confirmation.
- **To start a Batch op, search, or take cells off the grid**, follow the **Do** of the guide that owns it:
  `docs/ui/batch-ops.md` (`startBatchOp`), `docs/ui/search-panel.md` (`runSearch`, `shownParams()`),
  `docs/ui/results.md` (`removeAssetsFromGrid`).
- **Announce what happened by an event named in `Const.events`**, dispatched on `document.body` and handled in its
  domain's module of `js/listeners/`. Key nothing on a request's URL. Templates write the event's string, so rename
  both.
- **Put in a success event all that its listener needs** (the assets' IDs, or the search that matched them). By then the
  dialog may be closed and other results on show.
- **Write a hydrator that can run twice on the same nodes**, since the first hydration and a swap's can overlap. Call it
  from `js/fragments/index.js`.
- **Put logic that can run without Alpine in a plain module beside its component**, for the tests under Node. Add a
  DOM-free module that they import to the `no-restricted-globals` list of `eslint.config.js`.

## Template Layout

- A page with the nav includes `html_common` (the snackbar and dialog hosts) and loads `js/lib/json-enc.js`, since the
  nav's dialogs post JSON. Login, setup and the migration page have no `html_common`.
- A new nav page outside the main app has a module that registers its Alpine components, calls `startNavPage()`
  (`js/nav-page.js`, which starts Alpine), then registers its listeners.
  - It hydrates only `modal` fragments and choice menus.
  - Register a component that the nav or its dialogs use in both `js/nav-page.js` and `js/alpine/components/index.js`.
  - Its `app` has only `dispatch` and `hydrateFragments`, so a listener that runs on every page
    (`js/listeners/dialogs.js`) must cope without the rest of `FrontendApp`.

## JS Directory ↔ Template Mapping

- Put feature logic with the domain it serves, not in `frontend-app.js`.
- Hydrator order matters. In the results hydrator, bind infinite scroll before the page window, so that duplicate cells
  are gone before the window is calculated.
- `js/global.js` runs on every page, also without Alpine, so it imports no editing module. The Edit panel registers its
  keyboard access through `js/common/edit-keys.js`.
- The theme and explorer dock boot scripts run before the first paint and cannot import. Keep their storage keys, sides
  and default shares equal to those of the modules that change these settings.
- Only `js/common/content-urls.js` builds the URL of an asset's Preview or Display image. The server gives other content
  URLs (`Urls.Content`). Whoever keeps an External asset keeps its content key too (`data-content-key` on a cell's
  image, `contentKey` elsewhere): the URL of its unedited Preview needs it.
- A new drag source swallows the click of its release (`js/search-results/click-suppression.js`). One with inertia calls
  `suppressClickAfterRelease()` as the drag starts, since its `end` can come after the click.

## Alpine.js Stores

`js/stores/app-stores.js` registers them. Nav pages have only `modal`, `snackbar` and `imageDetailLoading`.

- `searchParams` alone holds what is searched.
- `resultsTotal` belongs with `shownParams()`. It can be capped ("10000+"), so word it by its `label`.
- Only `refresh()` sets `sequencesToCurate.count`, never arithmetic in the browser. It is null until the first answer.
- Only `js/listeners/background-tasks.js` writes `backgroundTasks`.
- Write the `modal` and `snackbar` stores only through `js/common/modal.js` and `js/common/snackbar.js`, and the
  `Const.context` stores through `js/context.js`.
- Modules that share a `Const.localStore` key each write only their own fields (`writeStoredFields`,
  `js/common/stored-state.js`).

Components:

- Alpine only keeps markup in step with state. Routing, and when a request is sent, stay with htmx and the events.
- Keep no flag for state that the browser owns, such as whether a menu is open.
- Give a grid cell no component: one listener serves them all, and the store paints them.
- Keep a template expression to a property read or one method call, since nothing lints it.

## DOM Addressing Convention

- A new attribute that templates and modules share goes in `Const.attributes` (`js/constants.js`). A module's own hooks,
  and a fragment's configuration (`data-app-dialog-*`, `data-app-success-*`), are read from `dataset`.
- `data-asset-id` belongs to the grid's thumbnail boxes, and a lookup by it finds every cell of an asset. Anything else
  that names an asset has its own attribute (`data-app-asset-id`, `data-frame-id`).

## Event Flow

- A dialog, or an element that issues a request, declares its success by `data-app-success-event` and
  `data-app-success-detail`. The `App-Success-Detail` header of a dialog's answer is merged over that detail.
- A drop and a dialog of the same action follow up through one function of `js/assets/asset-actions.js`
  (`assetsMoved`, `assetsAddedToAlbum`, `assetsAddedToLocation`).
- `hydrateAppFragments` runs on a swap's inserted nodes in the turn of the swap, before Alpine and htmx have processed
  them.

**The outcome of an htmx request** is settled in `js/listeners/htmx-requests.js`, or for one that opens or submits a
dialog in `js/listeners/dialogs.js`, so that a failure is reported once.

| Answer | What happens |
|---|---|
| 401 | The window goes to the login (**Requests and a refused session**) |
| A plain-text 409 | Its text, as a warning |
| A plain-text 403 or 503 | Its text, as an error |
| Any other 400 or above | Plain words, or the `fallback` of `reportFailure`, as an error. The text of a 400 or a 404 is not shown |
| A 404 of a search, with `App-Not-Found` | A warning, and the search runs again without the folder, album or Location that is gone (`js/search-results/not-found.js`) |
| A 200 with `HX-Retarget: this` | A refused form, swapped in with its errors. No success event, unless a dialog's answer also has `App-Success-Detail`: it was carried out, with more to say |
| Any other success | The declared event. A source with `role="tab"` is marked selected |
| None at all | Nothing is said, except for a dialog's submit |

`data-app-silent-failure` on the element suppresses the report. It is for a poll alone, whose next tick tries again.

**A change of People** announces `peopleChanged`: the People tab reloads its panes, and Triage its summary and every
loaded cell's TODO rows. Patch no cell's text, since a name can move a Person to another bucket.

- `afterChange` sends it with `detail.countsOnly`, for the People tab alone. Other listeners ignore that one.
- A merge announces `personMerged`. Search again only results that name one of the two people.
- A rename or merge in the Detail panel is a Face correction, and announces `peopleChanged` alone (**Detail panel**,
  `docs/ui/detail.md`).
- The name-taken refusal merges by `confirmPersonMerge` with `keepDirection: true`, so that the holder's ID survives.
  Without it the Person with fewer Faces is the source. Whoever includes `person_name_taken` gives it an `x-data` scope.

## Requests and a refused session

A 401 of any request, a silent poll's and a dialog's too, goes to the login, with a return to the page. For a background
read, such as the folder tree's poll, pass `isUnasked` to the HTTP client: the page then stays, keeping the user's work,
and the caller stops polling.

**Use the HTTP client** (`js/http/client.js`) for a JSON route. Use it for a partial (`readPartial`) only where:

- only the latest answer may show (a combobox's options, the Detail panel);
- the answer goes to several places (TODO rows go to every cell of an asset);
- the request's progress matters (an upload);
- a dialog only reads: an htmx request from inside a dialog is its submit, and its success closes the dialog.

Such a caller reports its own failure: a JSON refusal (`{"error": …}`) by `getHttpErrorMessage`, a plain-text one by
`reportHttpFailure`, a read the user did not ask for by `reportUnaskedReadFailure` (`js/common/request-failure.js`).
Override `validateStatus` (`allowHttpStatuses`) only where the call handles the status itself.

Requests have no default timeout, since a purge can take minutes. For a deadline use `Const.http.requestTimeoutMs`. With
`htmx.ajax`, set it on the request context at `htmx:config:request`, as `loadCurationShell` does.

## HTMX 4 conventions

The global config is the `htmx-config` meta of `includes/header_common`. Some htmx 2 markup still parses and is silently
ignored.

- Inheritance is explicit: give each element that issues a request its own `hx-target` and `hx-swap`.
- A form that posts JSON has the boolean `hx-json-enc`.
- An element has one request out at a time. By default the next one waits, and any after that is silently dropped.
  `hx-sync="replace"` aborts the one that is out, where only the latest load counts. `hx-sync="drop"` is for a submit
  that must not be sent twice. `#content` has `queue last`, or the last of several quick searches would be dropped.

`htmx.ajax`:

- With no `source` it is issued from its target, so all such calls into one target take turns.
- **Name a `source` for a POST or a PUT**, with `hx-json-enc` for a JSON body and no named field in it. Without one htmx
  sends every named field inside the target beside the `values`, and a dialog host keeps its last fragment.
- Each of `values` arrives as text, a null as "null". Spread `viewVals()` and `triagedVals()` of `js/context.js`, which
  are empty where there is nothing to say.

Events (read the request's context through `js/common/htmx-events.js`):

- `htmx:after:request` comes before the swap, and `preventDefault()` on it drops the swap. With no answer `htmx:error`
  fires instead. `htmx:finally:request` fires for both.
- An element that has left the DOM dispatches on `document`. A listener that must hear of such a late answer, as the
  dialogs' must, goes there and not on the body.
- `htmx:after:settle` fires on the target once per swap, with the inserted nodes in `detail.newContent`. A 204 swaps
  nothing, so it has none.

Swaps:

- **Keep `defaultSettleDelay` at 0.** A settle copies each old element's attributes onto the new one with its ID after
  Alpine has initialized it: an `x-show` element hides again, and a focused field shows its old value.
- A 204, 304, 4xx or 5xx is never swapped in (`noSwap`), so an error body shows only where a listener shows it.
- htmx's Alpine extension is not loaded, so morph only markup that has no Alpine in it.

**WebSocket feeds** (`hx-ws.js`): `js/import-status.js`, `js/listeners/background-tasks.js`, `js/migration-page.js`.

- Give the `hx-ws:connect` element no `hx-target`. A message is JSON, and one with `content` is swapped into the
  `target` that it names. `hx-ws` would swap in a message that is not JSON as it is, so each module drops it.
- `hx-ws` retries a refused handshake for ever, unless the page cancels `htmx:ws:before:connection`.
- It reconnects after close code 1013 (the account has changed), not after 1008 (its sessions were revoked). After a
  change of its own password the page swaps the element for a copy, which connects (`js/listeners/account.js`).
- It closes a hidden tab's socket with code 1000, which can arrive after the tab's return. So `htmx:ws:close` means a
  lost connection only in a visible tab and with another code, and `reconnectCodes` includes 1000.
- A reopened feed has missed messages: read again what it keeps current, and forget the state of the Library's files
  (`js/listeners/library-files.js`), which may have changed twice meanwhile.
- The migration page's `hx-config` turns off reconnecting, which the page does itself, and closing on a hidden tab, as
  the tab's title shows the progress.

## Selection

The `selectedAssets` store (`js/search-results/selection.js`) holds the IDs of the picked assets, or after Select all
the **all state** (`isAll`): everything the results hold, in the grid or not, but the Exclusions.

- **The all state has no IDs to send.** A request names the search (`shownParams()`) and the Exclusions
  (`excludedIds()`, as `exceptIds`). Its number is the results' total, which can be capped, so word it by the store's
  `label`, `allLabel` or `countLabel`. `isAllExcluded` says whether nothing is left to act on.
- **Listed matches** (`mayIncludeUnseen`) are picks that Select strong listed in a Describe search. Many can have no
  cell, so every op on them is confirmed (**Do**, `docs/ui/batch-ops.md`). They stay listed as assets are unpicked or
  added, until the Selection is emptied or replaced.
- To leave an asset out of the all state use `toggleExclusion` or `exclude`. `deselect` (also `deselect([])`) and a
  `toggle` that unpicks end the state: the assets with a cell in the grid are then the picks.
- Only the store paints the cells (`selected`, `excluded`, `masked`). Never read those classes to learn what is
  selected.
- Code that puts cells into a grid calls `paintCells`, as the server renders them unpainted. Code that adds or removes
  cells calls `noteGridChange()`, which updates the group checkboxes and the Visible button.
- When you change a loaded cell, leave its thumbnail box in place, or its paint is lost.
- Every results fragment that lands clears the Selection, the crowded-pin panel's too. So a search that the user starts
  goes through `leaveSelection` (`js/search-results/leave-selection.js`), which asks first. One that a script starts,
  such as `searchAgain()`, does not.
- Accept Ctrl or Cmd for a modifier on every platform: a Mac turns Ctrl+click into its context menu.

### Select all

The button and the shortcut dispatch `selectAllRequested`. It always enters the all state, also when every match is
picked or loaded already, so that what follows is always confirmed.

A Describe search has no Select all, and the key only warns: its matches could change before an op. Select strong picks
the ones that the server lists at the press (`js/search-results/select-strong.js`). The list is dropped if, before it
arrives, the results or the Selection change, or a dialog on the Selection is asked for or opens. Other dialogs leave it
alone.

- A listener that handles `selectAllRequested` calls `preventDefault()`, or the browser gets the key too (`global.js`).
- The key is the browser's while anything is open over the page. Add a new menu or panel that is no popover to
  `isSomethingOpen` in `global.js`.
