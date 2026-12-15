# Frontend – Agent Guide

## Do

The rules of [altitude/AGENTS.md](../AGENTS.md) **Do** apply here too. For frontend work:

- For UI work, if localhost:8080 is unreachable or the repo is not initialized (setup form shown, or no assets), prompt
  the developer to run `make db` and `make watch`.
- A browser check needs the login out of the way: every page redirects to `/login` unless `dev.user` and `dev.password`
  are set in `application-dev.conf` (project root, gitignored). A form login is lost on each dev server restart (every
  CSS or Scala change under `make watch`).
  - If the two lines are commented out, uncomment them for the check without asking, and comment them out after.
  - They are read once at startup and `make watch` does not watch the file, so the server must restart: make a real
    edit to a watched source (CSS or Scala; touching a timestamp does not count). The gate is gone once `/` redirects to
    `/r/<repoId>`.
  - Never repeat the two values anywhere: doc, log, commit or reply. If the file or the lines are missing, ask the
    developer. See **Config & Environments** in `altitude/AGENTS.md`.
- A template takes a route's URL from `Urls` (`hx-get="@Urls.Album.tab()"`), never from a path written in it (**Route
  Layout** in `altitude/AGENTS.md`).
- Use the fewest properties, tags and CSS/HTML features that do the job. Always prefer CSS Grid and Flexbox.
- Do not assume aesthetic preferences (color, spacing, padding) unless specified. The style guide
  (`views/style_guide.scala.html`, dev only, `/style-guide/r/:repoId`) records the design conventions: read its usage
  notes before choosing a color, spacing or component, and keep it current in the same change (see **Style guide**).
- CSS is one bundle: `static/css/app.css` `@import`s, in cascade order, `core.css`, `tabs.css`, then one file per
  template under `pages/`, `includes/` and `htmx/`, named after it. The build inlines it into one content-hashed file
  served from `/assets/`, so CSS URLs are absolute or `data:`.
  - A template's styles go in its own file (the folder tree's in `htmx/folders.css`), never in a `<style>` block.
  - The bundle applies on every page: scope a rule by an element only its template renders (usually an ID), and a
    page's own rule by its body class at zero specificity (`:where(body.setup) main`).
  - A Scala value reaches CSS as a custom property the template sets on the container (`style="--preview-box: ...px"`).
  - A nested rule extends its parent only by a pseudo-class or pseudo-element (`&:focus-visible`, `&::picker(select)`);
    a descendant gets its own rule, because the design tweaks panel's element picker matches with `closest()`, which
    cannot match a nested descendant selector (`& option`).
- Reuse `core.css`'s `:root` variables. Strongly prefer CSS variables over hard-coded values, especially repeated ones.
- Colors (detail under **Themes**):
  - No color literal in a stylesheet, named colors included. A rule writes a theme color (`--theme-*`: primary,
    secondary, accent, a neutral step, an on-color), a semantic color (`--success-color`, `--warning-color`,
    `--error-color`, `--info-color`) or `--shadow-color` by its token; a shadow by its token; an edge by a border token
    (width and style, no color) plus the color (`border: var(--border-hairline) var(--theme-neutral-3)`). Never restate
    a value a token holds.
  - Every theme and semantic color is a literal `light-dark(light, dark)` pair of two hex values (a swatch per line in
    an editor). The setup page's `--setup-*` palette is its own: literals with no `light-dark()` pair, so the page keeps
    its look in either theme, on `body:where(.setup)` in `pages/setup.css`, which the style guide's scan skips (see
    **Setup background**).
  - `core.css`'s only other color tokens: the Histogram channels (`--histogram-red`, `-green`, `-blue`, literal pairs);
    the veils (`--scrim-color`, `--popover-background-color`, `--panel-border-color`, …), each a theme color or
    `--shadow-color` at an alpha in relative color syntax; shadow tokens, whose color is a theme color or one of those
    at an alpha; the `--edit-track-*` gradients, whose stops are theme and semantic colors and `--shadow-color`; and the
    four semantic fills (`--success-background-color` etc.), each a `light-dark()` pair of HSL relative-color recipes
    over its semantic color, the only derived colors. No other token aliases a color or mixes one.
  - A color scoped to the elements it marks is declared by their rule from a theme or semantic color: `--view-tint` and
    `--view-stripe` on a view's panes, `--account-type-color` on `[data-account-type]` (Admin `--error-color`, User
    `--success-color`, Guest `--info-color`), `--edit-slider-track` on `.edit-slider`, `--todo-color` (with the
    lightness steps its name takes, `--todo-step-light` and `--todo-step-dark`) on a Triage to-do's badge
    (**TODO row**), `--action-color` on the general modal while it holds a dialog that confirms a Batch op
    (**Batch op confirmation**).
  - A new color is a theme color written in the rule; a new `--theme-*` hex pair when no role fits; a new veil token
    when it must be translucent.
  - Keyboard focus is one ring, `--border-heavy` in `--theme-primary`, drawn on every control by `core.css`'s
    `:focus-visible` rule. No rule removes an outline, except fields that draw their own focus indicator instead: a
    text-like field's accent edge and ring, the nav quick search field's glow, and a field in a box (the advanced search
    panel's and the Move to folder dialog's filter box), which draws the edge and ring around its icon, chips and input.
- Spacing and sizes:
  - Paddings, margins, gaps and insets use a `--space-*` step of `core.css` or a role token over one (`--panel-padding`,
    `--viewport-gap`, `--list-row-gap`, …). Steps and size tokens (widths, heights, radii) are in rem; border widths,
    shadow offsets and server-set pixel sizes (`--face-box`, `--preview-box`) stay in px. A token JS reads as pixels is
    registered with `@property` as a `<length>`, so it computes to px (`--viewport-gap`).
  - Radii: `--radius` for a rectangular box or control; `--radius-large` for a floating surface (a menu panel, the
    popover dialog, the Batch op confirmation), a button and a toggle group's track (a segment inside it
    `calc(var(--radius-large) - var(--space-1))`); `--radius-small` for a badge; the pill
    `--chip-border-radius` for a chip and a switch's track, except a chosen filter's chip (advanced search panel,
    filtered results title), a rectangular box with `--radius`; `--radius-xl` for the advanced search panel. Only a
    circle, a switch's knob or an avatar writes a radius in a rule, as a percentage.
  - The only literals: 0 and auto; centering offsets (`50%`, a negative half size); offsets beyond the scale (the 100 px
    of the general modal host and the unanchored popover dialog, the snackbar's top); `.visually-hidden`'s 1 px, and the
    nav's, which repeats it for the brand's name and the entries' labels in a narrow window; and
    the em offsets and padding of a Locations category's +/− badge and of the eye of an External folder
    (`.external-icon`), which belong to their glyphs.
- Type:
  - A font size is a step of `core.css`'s type scale (`--font-size-xs`, `-small`, `-base`, `-medium`, `-large`, `-xl`,
    `-display`, in rem), never a px or em literal, `smaller` or a parent-relative size. `--font-size-base` is the
    body's; a control that does not inherit it (a button, a menu action) writes it. One size stands above the scale,
    `--font-size-empty-state`, the empty state's headline, which no other text takes.
  - Weight: `--font-weight-bold`, `--font-weight-semibold` (buttons, what the Batch op confirmation and the Move to
    folder dialog set off) or `--font-weight-medium`; `normal` resets one.
    Tracking: `--letter-spacing-wide`, `--letter-spacing-medium` (the brand) or `--letter-spacing-band` (the view band).
    Wrapping text's leading: `--line-height-text`; a large headline's: `--line-height-tight`.
  - Font: `--font`, set by `body`, or the monospace `--font-nav`, written only by the brand (nav and login page), the
    nav's entries and quick search field, and text that reads as an identifier (a path, a username, an account type, an
    Edit panel number field).
  - A glyph's own size and leading stay in its rule: an em size for an icon glyph (spinner, merge arrow, account info
    avatar, a category's +/− badge, an External folder's eye), `line-height: 1` for an icon-only control (menu trigger, close
    button, remove and clear controls, toolbar toggles, …) and the vertical view band. Font Awesome's solid weight 900 selects its face.
- Menus and dialogs (detail under **Modals**, **Context menus**, **Explorer action dialogs**):
  - Folder, Album and Location actions, Add controls and category actions included, open popover dialogs through
    `static/js/common/modal.js`, anchored below and centered on the row's ⋯ trigger or the Add button. Add location
    instead opens a centered modal, with room for its map editor. Their context menus stay action lists.
  - Two popover panels hold an inline dialog: View settings, in its menu's panel, and the advanced search panel under
    the nav's quick search (**Advanced search panel**).
  - A control that picks one of several values (the grid toolbar's Group and Sort, any dropdown added later) is a
    **choice menu**: the same native popover panel, built by `buildChoiceMenuCtrl`
    (`static/js/common/context-menu-markup.js`) from a server-rendered host of option buttons. Never a `<select>`,
    which stays a form field.
  - Every menu panel wears the popover dialog's frosted surface.

## Stack

- **HTMX 4** — server-driven HTML fragments, no SPA routing
- **Alpine.js** — reactive state and UI behavior
- **No bundler** — JS is native ES modules (`<script type="module">`, `import`/`export`), served as written
- Libraries are vendored in `static/js/lib/`; its `README.md` lists versions, sources and patches, and how to add one
  (**Adding a library**). They are htmx, Alpine and its focus plugin, axios, interact.js (drags, the Crop tool),
  Split.js (People tab), Viselect (box selection), Leaflet (Location pin editor, map), supercluster (map clustering),
  media-chrome (video player), Flatpickr (advanced search date ranges) and tokentweak (the dev-only design tweaks
  panel, loaded on no page: **Design tweaks**)
- Only htmx blocks the first render. Other plain library scripts are `defer`; htmx is not, so it starts on
  DOMContentLoaded after its deferred extensions and the modules (deferred, it would start before them). Libraries
  only some views need (Leaflet, supercluster, media-chrome, Flatpickr, with their stylesheets) are never linked by a
  page: the first view that needs one loads it through `js/common/vendor-loader.js`

## Template Layout

```
views/
  *.scala.html          ← full pages
  includes/             ← fragments included into a page or another template
  htmx/                 ← HTMX partials returned by routes/web/partial/**
```

Every page includes `@includes.html.header_common()` (HTMX, Alpine, the stylesheet bundle). The pages with a nav also
include `@includes.html.html_common()`: the snackbar's stacks and announcers, and the four dialog hosts. Login and setup
have neither the nav nor `html_common`, and write their own `<title>`; every other page titles its tab with
`@includes.html.page_title(page)`, which names the request's Library, so each tab names its own.

Import (`pipeline.scala.html`), Settings and Users carry the nav outside the main app. Each loads `lib/json-enc.js`, since
the nav's dialogs post JSON, and a page module that starts with `startNavPage()` of `js/nav-page.js`
(**JS Directory ↔ Template Mapping**). How the nav's Library menu survives a nav reload there: **Nav refresh**.

HTMX partials (`views/htmx/`):

- Their controllers return them through `BaseController.htmlResponse` (`"<!doctype html>" + template(...)`).
- No `<style>`: a partial's styles are `static/css/htmx/<template>.css` (an include's in `css/includes/`, a page's in
  `css/pages/`), part of the one bundle (**Do**), so a swap carries markup only.
- No module scripts. Prefer declarative `data-app-*` attributes, hydrated centrally from `js/frontend-app.js`, over
  inline `<script type="module">`. What a partial would script the page does once: `index.scala.html` sets the
  repository ID, and `js/listeners/htmx-requests.js` marks the explorer tab that issued a load selected
  (`htmx:after:request`).
- The explorer tabs' partials are shells. `htmx/folders`, `albums` and `locations` hold action hosts and an empty list
  host (`data-app-fragment="folder-tree"`, `"album-list"`, `"location-list"`) that `js/fragments/explorer.js` renders
  client-side once the tab has settled; rows and their actions are in `js/common/folder-tree.js`, `album-list.js` and
  `location-list.js`. `htmx/people`'s `peopleTab` component loads each pane's list itself. See
  **Folder tree expansion and viewed scope**, **Albums**, **Locations** and **People tab**; Curation's partials are
  under **Curation**, and every template under **Key Files**.
- The styles the explorer's menus and rows share (`.menu-ctrl`, `.context-menu`, `.asset-count`) live in `core.css`.

**Advanced search panel fragments** — `SearchPanelController` renders the panel's form and its comboboxes' options
(`../AGENTS.md`, **Advanced search panel**); the browser side is **Advanced search panel** below, the styles
`static/css/htmx/search_panel.css`.

- `htmx/search_panel` (`GET /htmx/search/r/:repoId/panel`) is the form, filled in from a search's parameters. Every
  filter is a field named after its search parameter (`Api.Field.Search`) holding the value a search takes, so the
  form's entries are the search. Every ID opens with `idPrefix` (`searchPanel` in the nav); the style guide's specimen
  passes its own, so both can be on one page. The "Search in" row and its `view` and `triaged` inputs are a member's
  alone.
- `includes/filter_combobox` is the one combobox field (`filterCombobox`): the panel's Folder, People and Locations, and
  the Import page's destination folders (**Import page**). The typed input has no `name`; only the hidden input of
  comma-separated IDs submits. Attributes configure the component: `data-options-url`; on a field of several
  `data-multiple`, `data-max-chosen` (`SearchRequestParser.MAX_IDS`) and `data-max-chosen-message`; and
  `data-options-params`, the form inputs an options request carries (a member's Folder, People and Locations fields
  name `view` and `triaged`, so the options follow the pick; a Guest's name none, and follow Library). A field that
  picks a destination folder says so in its options URL (`picksDestination=true`, `Api.Field.Search.PICKS_DESTINATION`)
  and names none: it is offered every folder, an empty one too, but a Triaged folder and an External folder's. The
  People label's row is as tall as the people match switch, so nothing moves when the switch appears.
- `includes/search_chip` is the one chip, the panel's and a filtered search's results title's (**Results title**);
  scripts find its parts by `data-option-name` and `data-chip-remove`. `includes/search_filter_icon` is the one place a
  filter kind's icon is named. The server names the chips: an ID that names nothing in the Library has no chip and no
  place in its input.
- `htmx/search_options_folders`, `_people` and `_locations` (`…/options/folders|people|locations?q=`) are bare
  `li[role="option"]` elements, at most `Const.Search.MAX_FILTER_OPTIONS`, matched and ordered by the server; the
  combobox marks the matched word starts. An option has no element ID: the combobox gives it `<listbox ID>-<option ID>`,
  so two comboboxes on a page offering the same folder never share one. A folder's and a Location's option is
  `includes/search_path_option`. A Person's count is `ListedPerson.visibleCount` under the request's `view` and
  `triaged`, and no Person, folder or Location a search there finds nothing for is offered.

The explorer tabs (`index.scala.html`, in `#explorerHeader`) are the links themselves (`<a role="tab">`, selected by
`aria-selected="true"`). The initial tab is loaded through `htmx.ajax` with the tab as `source`, so it is selected as a
click would select it. The URL fragment names the tab to open; none, or one naming no tab of the view (`#albums` in
Triage), opens Folders. The server leaves the Albums tab out of Triage. The Trash hides the explorer through CSS. Placement against the results:
**Explorer dock**.

**Triage's and the Trash's look** — Triage is marked by the accent (`--theme-accent`), the Trash by `--warning-color`,
each at an alpha in relative color syntax, so it holds in either theme:

- The results pane (`#content:is(.triage, .trashbin)`, `core.css`) is diagonal stripes of `--view-tint` and
  `--view-stripe`, painted by the scroll container so they stay put while the results scroll. Bars that stick inside the
  pane (results title, toolbar, Triage's row, group headers, the map's surfaces) paint `--view-tint` alone over
  `--theme-neutral-2`.
- Triage tints its explorer flat (`pages/index.css`).
- A Triaged folder's or Triaged Location's icon in the explorer takes the accent, in Triage and in Browse alike (**Folder
  tree expansion and viewed scope**, **Locations**). Browse also follows its name with a muted "(triage)".
- The **view band** (`main::after`, `pages/index.css`) names the view down the left edge of the results. It sits in the
  `content` grid area, so it follows the results on every Dock side, and its top is anchored to the toolbar
  (`#searchControl`'s `--results-toolbar`), so it follows a results title and a wrapping toolbar with no script. Its
  text has an empty alternative (`"Triage" / ""`), since the nav already names the view. The striped pane pads its left
  by `--view-band-width` so nothing scrolls under the band, and the results title and toolbar take the same negative
  margin to span above it. Triage's row takes none: it sticks inside the padding, beside the band, which starts at the
  toolbar's bottom. The band's borders make it wider than the gutter, so its edge lies over the row's left edge: its
  `z-index` is the row's (1) and it is later in the tree, so it paints over the row, and under the results title, the
  toolbar, Asset detail, Curation and the dialogs.
- The nav's Triage entry stays `--success-color`, and its Trash entry `--warning-color`.

**The explorer in Triage** — In Triage the explorer still manages what it lists, but a search finds only triaged assets
(the glossary's **Triage**). Its tabs differ from Browse's in six ways, none of them in the tabs' markup or renderers:

- A search trigger naming a folder (its name, a leaf's icon, a Results title crumb), a Person or a Location searches
  Triage scoped to it, and one with no triaged asset (a folder's own or its subfolders') shows the empty state
  (**Results title**); the root folder does nothing (`routeOf` in `js/search-results/search-triggers.js`, the rule:
  **Triggers** under **Search parameters**). What never searched acts as in Browse: a branch's expand
  control, a Category's row, the ⋯ menus, the add buttons, a Person's rename pencil, every drag and drop. A Person
  dropped on another merges and searches only if the results show one of the two (**Event Flow**).
- No count is displayed: one rule of `pages/index.css` hides `.asset-count` in the explorer and a People cell's
  `.count`. The cells stay and the code that patches them runs as in Browse; the Triage summary says what Triage holds.
- Everything keeps its Browse cursor except the root folder's name and icon, which do nothing: `pages/index.css` sets
  `cursor: default` over `folders.css`'s pointer.
- The **Triage summary** is not the explorer's: it sits in Triage's row under the results toolbar (**Triage summary**).
- What is added there is triaged: a folder is a Triaged folder, a Location or a Category a Triaged Location (the
  glossary's terms), also a folder made with a move. The add dialogs and the **Move to folder dialog** carry the page's
  view to the server, which decides (**Explorer action dialogs**); the page sends it in every view, and no control
  differs. Its row then wears the triaged marker, the accent on its icon, as it does in Browse (**Folder tree expansion
  and viewed scope**).
- The folder tree and the Location list hold the Triaged folders and Triaged Locations whatever "Show triaged items"
  says, as the People tab lists everyone: `context.triagedVals()` answers `triaged=true` in Triage (**Folder asset
  counts**, **Locations**).

## JS Directory ↔ Template Mapping

Paths are under `static/js/`. File names say what each module does; this list gives the owner of each concern, the
templates it serves, and the contracts a directory listing does not show.

- `app.js`, `frontend-app.js` — the main app. `index.scala.html` and `style_guide.scala.html` call `initApp()`
  (`app.js`), which registers `alpine/components/index.js` and starts `FrontendApp`, the composition root that wires
  the asset, dragdrop, fragment, listener and search modules. The style guide imports `style-guide.js` first, so its
  `styleGuide` component exists before Alpine starts.
- `global.js` — document-level keys and the nav's theme switch, on every page (`includes/header_common`). Its header lists
  every key. Ctrl/Cmd+A is tested under Node with the listener that answers it (`scripts/test-js/select-all.test.mjs`).
- `fragments/` — hydration of what a swap inserts, by `data-app-fragment="..."`, all from `hydrateAppFragments`
  (`fragments/index.js`). Its order matters: `location-editor` after `modal` (the map is sized once its host shows),
  `map-view` (`map/map-view.js`) after `search-results` (which disposes of the previous map). `dialog-operations.js`
  owns the operation lifecycle every dialog shares. `add-to-album.js`, `add-to-location.js` and `move-to-folder.js`
  (**Move to folder dialog**) are the scripts of the dialogs a Batch op's target is chosen in, and `dialog-subject.js`
  says what any Batch op's dialog is of. The Move to folder dialog has three modules more: `folders-on-show.js`, its
  tree's branches and the filter box over it, `new-folder-row.js`, the row a new folder is named in, and
  `recent-destinations-list.js`, the Recent destinations above the box.
- `listeners/` — `document.body` event registration, one module per domain (`listeners/index.js`). Two are generic:
  `htmx-requests.js` is the one rule for every htmx request's outcome (failures to the snackbar, declared success
  events, tab selection, fragment hydration), and `dialogs.js` is the `document`-level dialog wiring (open requests, a
  204 to an open handed back to its search trigger, the popover dialog host's dismissals). `account.js` runs on every
  page with the nav.
- `assets/` — what an operation on assets does in the page: `asset-actions.js`, the axios flows on assets given by ID
  (**Nav refresh**) and the words every operation is reported in, `batch-op.js`, where a Batch op on the Selection
  starts (**Batch ops**), and `recent-destinations.js`, the Recent destinations as `localStorage` keeps them (**Move to
  folder dialog**), which is DOM-free and tested under Node (`scripts/test-js/recent-destinations.test.mjs`), so it
  stays free of DOM access. `batch-op.js` is tested under Node (`scripts/test-js/batch-op.test.mjs`) through the
  listeners that call it, on a stand-in for the page's body. Its dialog against a page that changes meanwhile has a
  suite of its own (`scripts/test-js/batch-op-dialog.test.mjs`), which runs the dialogs' lifecycle too, on stand-ins for
  the general modal, the grid and the explorer's tree, and so covers what follows a confirmed op: its words, the
  Selection, the search, the cells, the counts, the folder a move made and the Recent destination a move makes. The Move
  to folder dialog's own script runs there as well, with its Recent destinations.
- `search-results/` — the search, the grid and Asset detail, one behaviour per module. `search.js` is the single entry
  point for every search request: a caller passes only what it knows and the `searchParams` store supplies the rest.
  `cells.js` is tested under Node on stand-ins for the grid's elements (`scripts/test-js/grid-cursor.test.mjs`), so its
  cursor helpers read nothing but the elements they are given. So are `selection.js` and the group headers' checkbox
  over it (`scripts/test-js/selection.test.mjs`, with Alpine itself): they reach the cells through `cells.js` and a
  header's siblings alone; the same suite runs `assets/asset-actions.js` against a stand-in for axios, for what each
  action leaves of the Selection, and a move of the grid and of the Recent destinations. `metadata-fields.js` (the shown
  fields as `localStorage` keeps them) and `todo-refresh.js` (the TODO rows' refresh queue) are DOM-free and tested
  under Node (`scripts/test-js/triage-todos.test.mjs`), so they stay free of DOM access; `todo-rows.js` reads the rows
  and swaps them into the cells (**TODO row**). `folder-paths.js` writes the cells' folder paths, and the eyes of External
  assets' cells, from each folder tree the page reads (**Folder path row**, **The badge of an External asset**). It is tested
  under Node with `common/folder-tree.js` and a move's follow-up (`scripts/test-js/folder-paths.test.mjs`); its `foldersOf`,
  which turns the tree into paths, reads no DOM and stays so. `empty-results.js` searches again once such a tree says that
  results with nothing in them would find something (**Results title**; `scripts/test-js/empty-results.test.mjs`).
  `not-found.js` takes the 404 of a search in a folder that is no longer in the Library: the page searches on without it
  (**HTMX 4 conventions**; `scripts/test-js/search-not-found.test.mjs`).
- `edit/` — Image editing in Asset detail (`htmx/view_image_detail_modal`, `includes/edit_panel`,
  `includes/edit_stage_tools`); see **Edit panel**. `recipe.js`, `geometry.js`, `tone.js`, `adjust.js` and
  `edit-session.js` are DOM-free and tested under Node (`scripts/test-js/`, `make test-js`), so they stay free of DOM
  access. `edit-panel.js` is the Edit panel's coordinator.
- `import/` — the Import page's upload (no DOM of its own) and the Watch folders' cards; see **Import page**.
- `map/` — the map layout of `includes/search_results` and `htmx/map_view`; see **Map view**.
- `dragdrop/` — interact.js bindings, bound by the account's Permissions in `dragdrop/index.js`, with shared
  `helpers.js`. `assets.js` (the thumbnails, and the Trash to drop them on), `folders.js` and `people.js` each bind what
  is dragged and a drop zone; `albums.js` and `locations.js` bind drop zones alone.
- `stores/` — the Alpine stores (**Alpine.js Stores**). `html-common.js`'s
  `registerHtmlCommonBindings()` registers everything `html_common` binds, the focus plugin included.
- `common/` — modules shared across features. The ones with a contract:
  - `modal.js` owns the four dialog hosts: the general modal, the popover dialog, Asset detail and Curation.
  - `edit-keys.js` is the Edit panel's part in `global.js`'s keys, registered by `edit/edit-panel.js`
    (`registerEditKeys`), so `global.js`, which every page loads, imports no edit module.
  - `held-key.js` is `dropRepeat`, by which a held key presses a control once: Triage's button that moves assets out of it,
    and Enter in every dialog.
  - `stray-press.js` is `isStrayPress`: whether a press was made for the dialog that it lands in (**Modals**).
  - `text-editing.js` decides whether focus is in a field that takes typed keys, for `global.js` and Curation's keys.
    A slider, checkbox, radio, color or file input or a button-like input is not one, so the shortcuts keep working
    on the Edit panel's sliders.
  - `stored-state.js` is a remembered object under one localStorage key: `writeStoredFields` sets some fields and keeps
    the rest. Asset detail's view is shared by `detail-panel.js` and `edit-panel.js`, each with fields of its own (a
    dock's through `dock.js`), and the Recent destinations have a field per Library (`assets/recent-destinations.js`).
  - `dock.js` is the factory of every docked panel (the explorer's, the Detail panel's, the Edit panel's);
    `explorer-dock.js` is the explorer's configuration of it.
  - `clipping.js` classifies pixels in the browser the way the server's measurement does; `name-key.js` mirrors the
    server's name fold (`nameKey`, `partialMatchKey`).
  - `external-follower.js` is when the folder tree is read again with nobody asking (**External folders in the
    explorer**). It reads no DOM but whether the page is hidden, and is tested under Node
    (`scripts/test-js/external-follower.test.mjs`).
  - `folder-filter.js` is which folders of a tree a typed text shows (`createFolderFilter`, **Move to folder dialog**).
    It is DOM-free and tested under Node (`scripts/test-js/folder-filter.test.mjs`), so it stays free of DOM access.
  - `request-failure.js` is how a failed htmx request reads in the snackbar (a 401 nowhere); `session.js`'s
    `goToLogin` handles the 401.
- `models/folder.js` — DOM wrapper for the explorer's folder tree elements and the owner of their expansion state. The
  tree of the **Move to folder dialog** has `fragments/folders-on-show.js` for that.
- `alpine/components/` — Alpine components, referenced by name from templates' `x-data`. `index.js` registers the
  main app's; `nav-page.js` registers those the nav needs on other pages (`contextMenu`, `localTime`, `searchPanel`,
  `filterCombobox`, `dateRange`); the Users and Import pages' own are registered by their page modules.
  `curation-stage.js` is no component: Curation's stage rule (`stageOf`) and the view a recycling's Undo reads its set
  in (`viewAfterUndo`), DOM-free and tested under Node (`scripts/test-js/curation-stage.test.mjs`), so it stays free of
  DOM access; so is `curation-input.js`, how Curation names a key press (`curationKeyOf`) and which later clicks of a
  double click on a write it drops (`createRepeatedClickGuard`), tested by `scripts/test-js/curation-input.test.mjs`;
  `curation-writes.js`, which failed write may have been saved (`isOutcomeUnknown`), given the requests' timeout
  (`Const.http.requestTimeoutMs`), tested by `scripts/test-js/curation-writes.test.mjs`; and `curation-read-ahead.js`, the next set read ahead
  (`createReadAhead`, `scripts/test-js/curation-read-ahead.test.mjs`).
- `upload-form-page.js`, `settings-page.js`, `users-page.js` — the page modules of `pipeline.scala.html`,
  `settings.scala.html` and `users.scala.html`, pages with the nav outside the main app. Each calls `startNavPage()`
  (`nav-page.js`): the `html_common` bindings, the nav's components, the htmx request rule, the dialog wiring and the
  account listeners on a minimal app that hydrates only `modal` fragments and choice menus, then `Alpine.start()`. A
  page module registers its own Alpine components before `startNavPage()` and its listeners after. The Import page
  also starts `import-status.js` (the Import history's status feed) and `import/watch-folders.js`. See **Settings
  screen** and **Users page**.
- `setup-page.js`, `setup-background/` — `setup.scala.html` only starts the background scene; its form submits
  through htmx and `json-enc.js`. The scene draws in a module Worker on an OffscreenCanvas; see **Setup background**.
- `theme-boot.js`, `explorer-dock-boot.js` — plain blocking head scripts (`includes/header_common` on themed pages;
  `index.scala.html`) that set the remembered theme, and the Dock side and explorer share, on `<html>` before the
  first paint. Each reads its storage key from its `data-key`, which matches `Const.localStore`; `common/theme.js` and
  `common/explorer-dock.js` own the key after that. See **Themes** and **Explorer dock**.
- `design-tweaks.js` — the adapter of the dev-only design tweaks panel over the vendored `lib/tokentweak.js`, loaded on
  no page (**Design tweaks**).

## Alpine.js Stores (initialized in `js/stores/app-stores.js` and `js/stores/html-common.js`)

`initializeFrontendStores()` registers every store below on the main page and the style guide (`js/frontend-app.js`).
What `html_common` binds (`modal`, `imageDetailLoading`, `snackbar`, and the focus plugin for the modal hosts' `x-trap`)
comes from `registerHtmlCommonBindings()`, which the nav pages (Import, Settings, Users) call alone through
`startNavPage()` (`js/nav-page.js`). Each page registers exactly once, before `Alpine.start()`.

| Store key | Purpose |
|---|---|
| `Const.state.selectedAssets` | The Selection: the picked assets' IDs, or Select all's all state with its Exclusions; the one place it changes (see **Selection**) |
| `Const.state.searchParams` | The complete search parameter set, the single source of truth for what is searched, and beside it the search whose results are on show (`shownParams()`; see **Search parameters**) |
| `Const.state.currentView` | `repository`, `triage` or `trashbin`. Derived from `searchParams.view` and written once at page load: the view changes only by navigating |
| `Const.state.resultsTotal` | The toolbar total, set from the results fragment's `data-results-total` / `data-results-total-capped`. A capped total reads "10000+" and `decrement` leaves it alone, since it says only that there are more than the cap. The search it counts is the `searchParams` store's `shownParams()`, set with it, never the rest of that store, which may describe a newer search (**Search parameters**) |
| `Const.state.sequencesToCurate` | Sequences in Curation's queue (`js/stores/sequences-to-curate.js`). `count` is null until the first answer; only the count endpoint sets it (`refresh`), never client arithmetic, and an older answer never replaces a newer one (see **Curation**) |
| `Const.state.modal` | The active dialog host, its title and the identity of the displayed open (`js/common/modal.js`, see **Modals**) |
| `Const.state.imageDetailLoading` | `value`: whether asset detail is loading, which shows its spinner (`js/search-results/detail-navigator.js`) |
| `Const.state.snackbar` | The snackbar's messages (`js/common/snackbar.js`). Producers call the module's three `show*SnackBar` functions, never the store (see **Snackbar**) |
| `Const.context.repoId` | Active repo ID, set once from Twirl via `window.ctx.setRepoId(...)` |
| `Const.context.gridMetadataFields` | Reactive `Set` of metadata field names shown in the grid, persisted in `localStorage` as a JSON array, but for the TODO row's, which is kept as an opt-out (**Metadata field visibility**) |

A JS module reaches a store only through `Alpine.store(Const.state.*)` / `Alpine.store(Const.context.*)` or the
`window.ctx` helpers, never by its key string; only a `$watch` expression names one (`"$store.modal.activeHost"`), as a
template binding does. Read the repo ID through `getRepoId()` of `js/context.js` (`window.ctx` on the page), never from
the store directly.

Some view state is deliberately **not** a store: one component or module owns it as its own data and remembers it in
`localStorage` under a key nothing else reads.

- The People tab (`peopleTab` component): each pane's buckets, Split view and the Split.js sizes, under
  `Const.localStore.peopleView` (see **People tab**).
- Curation (`curation` component, see **Curation**): the Loupe level (`Const.localStore.loupeLevel`), the Bundle kinds
  whose details show (`curationDetails`), the Histogram strips (`curationHistogram`) and the Sequence rail
  (`curationSequenceRail`).
- Asset detail: `Const.localStore.assetDetailView` is shared by two writers, each writing only its own fields.
  `js/search-results/detail-panel.js` writes the Detail panel's open state, Face highlights and dock (see **Detail
  panel**); `js/edit/edit-panel.js` writes `editOpen` and `editDock` (see **Edit panel**).
- The Recent destinations (`js/assets/recent-destinations.js`): `Const.localStore.recentDestinations` holds a list under
  each Library's ID, the IDs of the folders last moved into, the latest first, five at most, and nothing else of a
  folder (see **Move to folder dialog**).

## DOM Addressing Convention

JS reads an element's identity from `data-*` attributes, **never** from positional or class-based selectors.
`Const.attributes` (`constants.js`) names the identity and state attributes that templates, the client-side renderers
and modules share, with a comment on each saying where it sits and what reads it; a new shared attribute goes there. JS
reads one with `getAttribute(Const.attributes.x)` or through `dataset` by its camel-cased key. A module's own hooks and a
fragment's configuration (`data-app-dialog-*`, `data-app-success-event`, `data-app-image-detail-*`) are read straight
from `dataset`.

Traps:

- A key need not match its attribute: `Const.attributes.loupeLevel` is `data-level`, and a `data-app-*` name reads as
  `dataset.app…` (`Const.attributes.sequenceId` is `data-app-sequence-id`, `dataset.appSequenceId`).
- `data-asset-id` belongs to the grid's thumbnail boxes: lookups by it find every cell of an asset
  (`js/search-results/cells.js`, see **Group headers**). Anything else that names an asset uses its own attribute, so
  those lookups never match it: a Curation frame in the rail carries `data-frame-id` (the grid sits beneath Curation),
  and the Detail panel's fragment, its People section and the TODO rows' answer (**TODO row**) carry `data-app-asset-id`.
- Near-twins stay distinct for the same reason: `data-rail-sequence-id` (a row of Curation's Sequence rail) against
  `data-app-sequence-id` (a group header's Curate), and `data-app-detail-dock-side` against `data-app-dock-side`, since
  both docks listen on the body.
- The one attribute without the `data-` prefix is `alt-has-no-date` on a result cell; the controller tests assert on it,
  so it keeps its name.

Curation's stage elements (each pane's image, lens, Histogram strip and Clipping canvas) are addressed by ID; see
**Curation**. Asset detail's fragment (`#imageDetailView`) carries the asset's Edit as JSON (`data-app-image-detail-edit`,
absent for an asset never edited), `data-app-image-detail-editable`, for a holder of Edit images the refusal
(`data-app-image-detail-edit-refusal`), `data-app-image-detail-original-unavailable` (**Detail navigation**), and the measurement's `data-clipped-level`, `data-crushed-level` and
`data-measurement-box`, which the Edit panel's Clipping blink reads as Curation's reads them from a set's root (the
header comment of `htmx/view_image_detail_modal`; see **Edit panel**). The folder tree's node IDs and `Folder` model are
under **Folder tree expansion and viewed scope**.

## Event Flow

Two event layers, both on `document.body`. There is no router keyed on request URLs.

1. **Custom DOM events**: business-level actions (e.g. `FOLDER_MOVED_EVENT`), named in `Const.events` and handled by
   the domain modules in `js/listeners/`. A request element or a dialog announces its outcome declaratively
   (`readSuccessEvent` in `js/fragments/helpers.js`): `data-app-success-event="FOLDER_ADDED_EVENT"` (the event's string
   verbatim, not its `Const.events` key), `data-app-success-detail` (JSON), and
   `data-app-success-detail-target-attr-<key>="<attribute>"` for a value read from the element that issued the request.
2. **HTMX lifecycle events**: `js/listeners/htmx-requests.js` applies one rule to every request: a 401 goes to the
   login (**Requests and a refused session**); 400 and above goes to the snackbar (`reportRequestFailure`, which
   applies `reportFailure`, the rule the TODO rows' axios requests share,
   `js/common/request-failure.js`) with its path and status, except a plain-text 403 or 409 (`BaseController.answering`)
   or 503 (`BaseController.timedOut`, a read past the time limit), which shows its text, a 409 as a warning (a 503 with
   no text, a stopping server's, names its path and status); a 404 of a search whose `App-Not-Found` header names
   `folderId` is no failure there: the folder is no longer in the Library, deleted for good from another tab or account or
   by the daily sweep, or named by a link. The page says so in the server's words, as a warning, searches on without the
   folder, its other filters kept, and reads the folder tree again, which lists it no more (`searchWithoutWhatIsGone`,
   `js/search-results/not-found.js`). Where a newer search has dropped the folder already, nothing is said. A validation
   replacement (a 200 with `HX-Retarget: this`) is swapped in and announces nothing; any other success dispatches the
   declared success event and selects a `role="tab"` source; every swap hydrates the `data-app-fragment` roots it
   inserted. Modal opens and dialog operations are skipped there and settled by `js/listeners/dialogs.js` on `document`,
   so a failure is reported once.

Domain event chains:

- `assetMoved` and `assetTrashed` (`js/listeners/assets.js`), `assetAddedToAlbum` (`js/listeners/albums.js`) and
  `assetAddedToLocation` (`js/listeners/locations.js`) are each a drop of one thumbnail. With its asset in the Selection
  the drop is a Batch op on the whole Selection, which the listener starts (`startBatchOp`, **Batch ops**), but for
  `assetTrashed`'s, which dispatches the Recycle button's `batchAssetsRecycled`. An excluded asset is not in the
  Selection, so a drop of one moves, recycles or adds that asset alone, with no dialog.
- A recycle bin purge announces `trashPurged`, which clears the Selection, as its message takes the results' place, and
  refreshes the counts.
- `selectAllRequested` is a click on "Select all" or its key. Its listener cancels the event where the page takes it,
  the one event here that is answered, and `global.js` keeps the key from the browser by that answer (**Selection**).
- The batch events, the buttons' (`batchAssets…`) and the Move to menu's (`batchMoveToFolderRequested`,
  `batchAddToLocationRequested` and `batchAddToAlbumRequested`), are handled by their domain's listener through
  `startBatchOp`, which acts on picked assets at once and after Select all asks for the op's dialog. On picked assets
  a purge and a restore ask for theirs too, and the menu's three for the dialog their target is chosen in (**Batch
  ops**).
- `sortOutOfTriageRequested` is a click on Triage's "Move … out of Triage" button; `js/listeners/triage.js` sorts the
  picked assets, or with none picked requests the Sort dialog for everything the results hold but the Exclusions
  (**Results title**, **Sort dialog**).
- `batchOpDone` is the one success event of the **Batch op confirmation**, whatever the op, which `detail.op` names. A
  move's detail names its folder by ID as well (`detail.targetId`). One listener in `js/listeners/assets.js` ends every
  op, as that topic says. The dialogs a target is chosen in announce events of their own, over a whole search too:
  `assetsMovedToFolder` (**Move to folder dialog**), `assetsAddedToAlbum` (**Albums**) and `assetsAddedToLocation`
  (**Locations**).
- `folderAdded` has two sources. The explorer's Add folder dialog declares it, and the listener of `assetsMovedToFolder`
  dispatches it, last, after a move that made its own folder (**Move to folder dialog**). Either says which folder was
  added to (`parentId`) and names the Triaged folders that were adopted instead (`adoptedNames`, empty for none). Its
  listener (`js/listeners/folders.js`) reloads the tree, expands it down to that parent (**Folder tree expansion and
  viewed scope**) and says the adopted ones in one message (**Explorer action dialogs**). Folders added are not said:
  the tree shows them.
- `peopleChanged` means a person's count or bucket may have changed. A merge, a hide, a show, a discard, a rename,
  every Detail panel Face correction and every asset mutation through `refreshCounts()` (`js/assets/asset-actions.js`)
  announce it, since a person's number follows their assets. The People tab reloads its panes (**People tab**) and
  `js/listeners/triage.js` the Triage summary (**Triage summary**) and the TODO rows (**TODO row**), both through
  `app.reloadTriage`. Only the triage listener reads a detail: an asset mutation names the assets it touched (`detail.assetIds`, from `refreshCounts`), whose
  rows alone are read again; a Person or Face change names none, since any asset's Unknown people may follow it, so
  every loaded cell's are.
- Person events live in `js/listeners/people.js`. A rename (`personNameEdited`, from the inline editor or a People
  cell's rename dialog) patches no cell text: it can move the person from Unmatched to Matched, so it announces
  `peopleChanged` and the server's list puts them in the right bucket; it also reads the results title again
  (`reloadPersonTitle`) unless `titleShowsName` says the editor's own response shows the name. A cover-face change is
  the only one that patches cells, every cell of the person under `#people`. A merge (`personMerged`) runs no search of
  its own, in Browse and Triage alike, and results naming neither person stay. A search naming the source gets the
  destination in its place (`replaceId`, every other filter kept) and runs again; one naming the destination runs again.
- `confirmPersonMerge` sends its whole detail as the Merge people modal's request values. `keepDirection: true` (a
  name-conflict offer) keeps the requested direction; without it (a drop) the person with fewer faces is the source.
  The rename dialog's offer also sends `pane`, and the modal returns focus to `#personRenameCtrl-<pane>-<personId>`: it
  replaces the rename dialog, whose button goes with it, so a cancelled merge would otherwise leave focus on the body.
- A name or a merge of a Face's Person from the Detail panel's Change is a Face correction, neither `personNameEdited`
  nor `personMerged` (**Detail panel**).

### HTMX 4 conventions

- Lifecycle events carry the request context under `event.detail.ctx`. Read it through the helpers in
  `js/common/htmx-events.js`, not the detail directly.
- `htmx:after:request` fires when the response has arrived but **before** it is swapped in; `preventDefault()` drops
  the swap. Once the issuing element has left the DOM, htmx dispatches lifecycle events on `document`, so listeners
  that must see such late responses (dialog operations) go on `document`, not `document.body`. `htmx:after:settle`
  fires on the swap target once per swap, with the inserted nodes in `detail.newContent`.
- No swap settles (`defaultSettleDelay: 0` in the `htmx-config` meta). htmx's settle copies each old element's
  attributes onto the new one with the same ID and restores them after Alpine has initialized it, undoing what Alpine
  set (an `x-show` element back to the server's `display: none`; the Edit panel's tabs, whose IDs repeat across
  assets), and, skipping the focused element's `value`, shows the old value in a self-swapping form's focused field. An
  explicit `settle:0` in a swap is redundant.
- Attribute inheritance is explicit: every element that issues a request declares its own `hx-target` / `hx-swap`. Do
  not rely on a parent's (add `:inherited` if you ever must).
- Extensions activate by script inclusion; there is no `hx-ext`. JSON forms carry the boolean `hx-json-enc`.
- An `htmx.ajax` call that is no GET names a `source`. Without one htmx takes the target for it and sends, beside
  `values`, every named field inside the target: a dialog host keeps its last fragment, so the fields of the dialog last
  opened there would go with the request. The source declares `hx-json-enc` for a JSON body, which `json-enc.js` reads
  off it, and holds no named field itself. Each of `values` arrives as text. The one such call is the **Batch op
  confirmation**'s, whose source is the page's footer.
- No Alpine compatibility shim is loaded: Alpine's mutation observer initializes swapped-in markup; nothing calls
  `Alpine.initTree` on it.
- A trigger's filter goes right after the event's name, with no space: `every[document.visibilityState === 'visible'
  && …] 5s` (the import page's nav poll, `views/pipeline.scala.html`; **Nav refresh**), `click[!event.shiftKey]`. The
  htmx 2 spelling `every 5s […]` parses, and its filter is silently dropped.
- The boolean `data-app-silent-failure` on an issuing element suppresses the snackbar for its 4xx/5xx. Only the nav
  poll declares it: the next tick retries, and a restarting server would otherwise raise an error every 5 s. A request
  with no response at all fires `htmx:error`, never `htmx:after:request`, so it is not reported either way.
- **Requests and a refused session**: any 401 sends the window to the login, to come back to the page (`goToLogin`,
  `js/common/session.js`): first thing in `htmx-requests.js` for every htmx request (a silent poll and a dialog's submit
  included), and in the axios interceptor of `js/http/client.js`. Nothing is reported and no success event fires. A request
  that the page makes with nobody asking opts out with `isUnasked` in its axios config, and its caller then asks no more: the
  folder tree's (**External folders in the explorer**). The server answers an htmx request with no login with a 401 plus `HX-Redirect` (`decorators.requireLogin`), never a
  redirect, which htmx's fetch would follow and swap in.
- A refusal the server words reaches the user as its words: an htmx plain-text 403 or 409 as **Event Flow** says
  (modal opens too), as does the TODO rows' axios plain-text one, which goes through the same `reportFailure`, and any
  other axios JSON `{"error": ...}` through `getHttpErrorMessage`. A read past the time limit, a plain-text 503, is
  shown as its words by the same rule.
- Global config is the `htmx-config` meta in `views/includes/header_common.scala.html`. `noSwap` holds 204, 304, 4xx
  and 5xx: error bodies are never swapped, listeners report them.
- The Import page's status feed is `hx-ws:connect` to `/import/r/:repoId/status`, with no `hx-target`: each message is
  JSON naming the element it replaces (`target`, `swap`, `content`); one with no `content` (`{"connected": true}`,
  `{"watchFolders": true}`) swaps nothing (**Import page**; the handshake's refusals and the server side: **Request
  Lifecycle** and **Import history and the status feed** in `altitude/AGENTS.md`).
  - The server closes an account's sockets with 1013 when the account changes (`hx-ws` reconnects, and the handshake
    checks the login and Permission again) and with 1008 when its sessions are revoked (no reconnect). After its own
    password change the page reconnects itself: `js/listeners/account.js` swaps each `hx-ws:connect` element for a
    copy, which htmx processes again.
  - `hx-ws` retries a refused handshake forever, so `js/import-status.js` cancels `htmx:ws:before:connection` after
    `MAX_RECONNECTS` failed reconnects in a row and shows `#importStatusLost` (the vendored library stays unpatched).
  - `hx-ws` closes the socket while the tab is hidden and reopens it on show; every reopening reads the history again.
- **Not** HTMX requests: these go through the axios client because the caller must see or track the answer first, and
  each reports its own failure: an upload (`js/import/upload-run.js`, for `onUploadProgress`; **Import page**); a
  Curation set's fragment and the Sequence rail's rows (`curation`; a 204 passes over a Sequence; **Curation**); the
  advanced search panel's form and its comboboxes' options (`filterCombobox`; only the latest opening's or latest
  text's answer may show; **Advanced search panel**); the Change combobox's options (`faceCombobox`), the Detail panel's
  sections and the Face corrections (only the latest opening's, or the shown asset's, answer may show; **Detail
  panel**); the Watch
  folder dialog's deletion notice (`watchFolderForm`: an htmx request inside a dialog is a dialog operation, whose
  success closes it; **Import page**); the TODO rows (`js/search-results/todo-rows.js`: one answer is parsed apart and spread
  over every cell of each asset it names, so it has no target; **TODO row**). Some of those readers are Alpine
  components and some plain modules, as `todo-rows.js` and the Detail panel's are; `peopleTab`, an Alpine component,
  loads its panes with `htmx.ajax` (**People tab**).

### Full action flow (drag-and-drop example)

```
interact.js ondrop
  → dispatch CustomEvent on document.body
    → js/listeners/<domain>.js listener
        → shared axios client (`js/http/client.js`) or, where a dialog confirms it, htmx.ajax() to server
          → on success: direct DOM mutation + snackbar + optional nav reload
```

- For a thumbnail in the Selection the listener calls `startBatchOp` (**Batch ops**), after a drop on the Trash by way
  of the Recycle button's event. Picked assets go on as above, all of them, and after Select all the dialog is asked
  for.
- An action with a dialog takes two events: the listener of the first asks for the dialog, whose form is the request, and
  the listener of the dialog's success event does what follows. A move of picked assets comes both ways: by a drop on a
  folder, as above, and from the **Move to folder dialog**. One function follows up either (`assetsMoved`, **Nav
  refresh**).
- The person name editor's response is the one the client inspects: a saved name and the re-rendered editor both
  arrive as a 200 with no header, so `js/listeners/people.js` parses it and dispatches `personNameEdited` only when it
  holds no editor. The rename dialog (**People tab**) needs none: it is a dialog operation declaring
  `PERSON_NAME_EDITED_EVENT`, whose refusals are validation replacements.
- A name another live person holds re-renders the editor or the dialog's form with `conflictingPerson`: the error row
  (`includes/person_name_taken`) offers `Merge into X…`, dispatching `confirmPersonMerge` with `keepDirection: true`, so
  the renamed person merges into the holder, whose ID survives. The button is Alpine's, so the row needs an `x-data`
  scope (`#person`'s for the editor; a bare `x-data` on the dialog's form, the popover host having none). The editor
  stays open behind the modal and keeps its error after the modal closes.
- The editor's field is `#editPersonNameField`, not the dialog's `#field-name`: the dialog can be open over the editor,
  and two fields would share the ID.

## Alpine.js Integration

Alpine serves four distinct roles in this codebase:

### 1. Global shared state (stores)
The stores and how a module reaches them: **Alpine.js Stores**.

### 2. Selection
An asset cell has no Alpine component. The `selectedAssets` store (`js/search-results/selection.js`) is the one place
the Selection changes: its methods update what it holds and paint every cell of the asset, found through
`js/search-results/cells.js` (a Location grouping holds an asset once per Location). The grid's delegated click
listener, box selection, the group headers' checkboxes and drags all change it through the store. The DOM is not
reactive, so code that adds or removes cells calls `noteGridChange()`, the counter the group headers read. The server
renders every cell unpainted, so code that adds cells has the store paint them too, and them alone (`paintCells`): a
page arriving is the one case (**Infinite scroll + lazy load**), since a new search's grid starts with nothing selected.
Everything else that changes a loaded cell (a TODO row read again, a folder path written anew, an Edit's new Preview, a
metadata field shown or hidden) leaves its thumbnail box, and so its paint, in place.

It holds one of two forms (the glossary's **Selection**):

- **Picked assets**: a reactive `Set` of their IDs.
- **The all state** (`isAll`), which `selectAll()` enters: everything the results hold, shown in the grid or not, but
  the Exclusions. `selectAll()` clears the Exclusions, also when called in it.

| | Picked assets | The all state |
|---|---|---|
| `contains(id)` | It is picked | It is not excluded, whether the grid holds it or not |
| `toArray()`, `size` | The picked IDs, and how many | Empty and 0, so whoever sends IDs or counts them asks `isAll` first |
| `excludes(id)`, `excludedIds()`, `excludedCount` | None | The Exclusions, whose IDs go with the search as `exceptIds` |
| `isEmpty` | Nothing is picked | Always false |
| `canSelectAll`, whether Select all has something to do | While the total is above zero | The same, and while there are Exclusions, which it clears |
| `label` | "12 selected" | "All 1234 selected", "All 1234 but 3 selected", "All 10000+ selected": the total is the `resultsTotal` store's |
| `allLabel`, what follows "all" in `label` and on Triage's button (**Results title**) | "1234", the total | "1234", "1234 but 3", "10000+ but 3" |
| `countLabel`, the drag's badge | "12" | "1234", "1231" with three Exclusions, "10000+" |
| `isAllExcluded`, whether nothing is left for an op to take | False | Whether the Exclusions are as many as the total; false for a capped one, more matching than it counts |
| `toggle(id)` | Picks or unpicks | Ends the all state, or puts an Exclusion back |
| `deselect(ids)` | Unpicks them | Ends the all state, with no ID given too |
| `select(id)` | Picks | Puts an Exclusion back; anything else is selected already |
| `toggleExclusion(id)` | `toggle`: there is nothing to exclude from | Marks or clears an Exclusion |
| `exclude(ids)` | Nothing | Marks them as Exclusions, one marked already staying so, and paints the grid in one pass (**Box selection**) |
| `forget(ids)` | No longer picked | No longer excluded; the all state stays |

- **Select all** is the `#selectAll` button beside the total (**Results title**) and Ctrl/Cmd+A, two ways to one event
  (`Const.events.selectAllRequested`), whose listener in `js/listeners/assets.js` calls `selectAll()`. It always enters
  the all state, also when every match is picked or in the grid already, so what follows is always confirmed.
  - The key is `global.js`'s, which loads on pages with no Alpine and no grid, so it reads no store: it announces the
    event and keeps the key from the browser only if the listener cancelled it. The listener does so where the page has
    the button and the results hold something.
  - Once everything is selected the key does nothing, and neither do the repeats of a held one, but the browser gets
    none of them: its own Select all would highlight the page's text.
  - The key is the browser's in a text field, with Shift or Alt, and with anything open over the page: a dialog host,
    the map's crowded-pin panel, or any popover but the snackbar's (`isSomethingOpen`), so a new menu or panel made as a
    popover is covered.
  - The listener tells a screen reader the `label` (`announcePolitely`, **Snackbar**), for the button and the key alike:
    the bar that says it comes up in silence, and the button goes as it is pressed.
- What ends the all state leaves the assets with a cell in the grid picked (`loadedAssetIds()`), without those unpicked
  and without the Exclusions. `reset()` leaves nothing.
- The thumbnail box wears `selected` or `excluded`, never both. A change of the whole Selection paints the grid in one
  pass (`loadedThumbnails()`), not by a query per asset: the grid holds up to 600 cells. `setDragging` dims (`masked`)
  the cells the drag takes, so no excluded one. The store holds that a drag is on, and the dim is painted with the rest,
  so it follows a Selection that changes under the drag and reaches a page landing meanwhile. Every drag ends it, whatever
  the Selection is by then.
- An asset whose cells leave the grid by a user action leaves the Selection with them: `removeAssetsFromGrid` calls
  `forget` for the assets it takes off the total. A picked one no longer shown (its Face corrected out of a Person's
  results) would otherwise be counted and taken by the next Batch op, and an excluded one (dragged to the Trash) would
  leave the label one short.
- What an action on given IDs leaves of the Selection is one function's, `unpickTaken` (`js/assets/asset-actions.js`),
  for every action: the assets it took are unpicked, shown in the grid or not, and what was picked while it ran stays. A
  move's duplicates, which stay in the Trash, were not taken and stay picked, shown or not, and so do the External
  assets a move or a recycle left where they are: the answer names both (**Nav refresh**). From the **Move to folder
  dialog**, whose answer names none, the External assets that have a cell stay picked, and every other asset it was of is
  unpicked, also one the move left out. An add its dialog confirmed goes through it as well (`unselectAdded`, which ends
  the all state instead after an add of a whole search: **Batch op confirmation**). After Select all it changes nothing:
  the action took an excluded asset alone, or assets picked before Select all and settled after it, and unpicking those
  would turn every loaded cell into a picked one, which the next Batch op, any but a purge, takes with no confirmation.

What a click on a cell's thumbnail box (`.drag-drop`) does, decided by one listener for the grid (`bindAssetSelection`),
but for the detail:

| Click | Picked assets | The all state |
|---|---|---|
| On the image | Opens Asset detail, by the image's own `hx-trigger`, which Shift turns off | The same |
| On the image with Shift, or on the check | `toggle` | `toggle`: ends the all state, or puts an Exclusion back |
| On an excluded cell's minus | There is none | `toggle`: puts the asset back |
| Anywhere on the box with Shift and Ctrl or Cmd | `toggleExclusion`, which toggles the pick | `toggleExclusion` |

- Either modifier counts on every platform. On a Mac the gesture is Shift+Cmd+click: a browser there turns Ctrl+click
  into its context menu and reports no click.
- The check and the minus are one element, `.checkmark`, drawn by `includes/search_results.css` under `selected` and
  `excluded` (by those classes alone, so the style guide can draw them with no `drag-drop` box): one disc in one place,
  `--theme-primary` with a check or `--warning-color` with a minus, the sign in `--theme-on-primary` (the minus reads
  4.9:1 on its disc in the light theme, 9.5:1 in the dark one). It is at the top right of the thumbnail. Each other mark has a
  place of its own: the badge of an External asset at the top left, "TRIAGE" at the bottom right, the one for no Date Taken at the
  bottom left and a Video's play badge in the middle. Neither has a label or a title: a cell has no selection
  by keyboard. A drag hides the dragged thumbnail's, and a move in flight (`move-pending`) an excluded cell's, or the
  minus would blink back on a cell about to leave the grid.

### 3. Coordination around native UI
The `contextMenu` component (`alpine/components/context-menu.js`) wraps the ⋯ menus, the Move to menu, the ⚙ View panel
and the choice menus. The browser owns visibility (`popovertarget`, light dismiss); the component only places, focuses,
closes and cleans up. Nothing binds `x-show` or an `open` flag to a menu. See **Context menus**.

### 4. Rendering a page's own data
A page that renders data it already holds may use `x-for` over one component, so its markup stays in Twirl: the style
guide (`styleGuide`, `js/style-guide.js`, registered by the page's module import before `initApp()`) and the snackbar's
stacks in `html_common`.

- Keep template expressions to property reads and single method calls: nothing lints them.
- Alpine has no template reuse: a repeated card or row is a Twirl block (`@tokenCards` in `style_guide.scala.html`).
- Twirl owns `@`, so write `@@click`.

The explorer lists are rendered by their JS modules. `peopleTab` and `curation` render nothing: the server renders the
markup, and the component holds the state its bindings read.

Alpine is **not** used for routing or HTMX trigger logic; those stay with HTMX and the event bus. A component that must
check an answer before showing it reads through the axios client; which ones do is listed under **HTMX 4
conventions**.

## UI Patterns

**Modals** — `js/common/modal.js` is the single owner of the four dialog hosts in `includes/html_common.scala.html`,
named by `ModalHost`: the general modal (`#modalContent`), the popover dialog (`#popoverContent`), Asset detail
(`#imageDetailModalContent`) and Curation (`#curationModalContent`). A request opens a host by targeting its content
element. `modal.js` owns:

- One active host at a time: a new open replaces the active dialog, whatever its host. Switching hosts releases the
  old one in its own reactive flush first, so the new host's `x-trap.inert` marks are not undone; during that tick the
  new open already counts as displayed (`activatingOpenId`), so a cached image that loads in it is still its own.
  Opening any dialog closes an open context menu first.
- Close guards: `setCloseGuard(host, guard)` lets a host hold a `closeModal()` and close later; `takeHeldClose()`
  hands the caller the promise of whether it closed. Asset detail's guard holds while the Edit panel has a change
  pending (**Edit panel**).
- Initial focus: the fragment's autofocus selector, else the host's `.close-modal`, else the host; never a destructive
  action.
- Focus on close: the fragment's `data-app-dialog-return-focus` selector, else the control focused when the open was
  requested, whatever element is the request's source. When the open takes that control away, `openerOf` substitutes the
  one that stands for it: a menu action's visible ⋯ trigger, or, for a control inside the open popover dialog that the new
  dialog replaces, the control that popover would have returned to. Where that control has left the page by the close,
  the one of its ID takes the focus (`restoreFocus`): a read of the folder tree that nobody asked for builds the rows
  again under a dialog opened from one, the Add folder dialog among them, which names no selector
  (`scripts/test-js/modal-focus.test.mjs`).
- Identity: each displayed open has an `openId`. Asynchronous work checks `isModalOpenActive(openId)` before touching
  the modal, and `onModalClosed(openId, callback)` runs what follows its close. The latest open request (any
  htmx request targeting a host) is tracked, and a slower response for an earlier open is cancelled before it swaps.
- An open that depends on the page: `htmx.ajax` options may hold `isStale`, which answers whether what the dialog was
  asked for has changed since. It is asked as the response lands, which is then cancelled too and `onStale` told, and
  while the dialog is open (`isOpenStale`, in an Alpine effect of `js/listeners/dialogs.js`, so `isStale` must read the
  stores that decide it on every call): the dialog then closes, with a warning that says why. Every dialog on the
  Selection has one (**Batch op confirmation**).
- One dialog fragment: a host keeps its last fragment after it closes, so opening the general modal or the popover
  dialog empties the other once it has faded out; two dialogs never share a field ID (a `<label for>`, an autofocus
  selector). A validation replacement empties nothing and keeps the original return-focus control. Curation's
  component empties its own host as it closes.
- Every close (`releaseActiveHost`) unloads the host's videos, clears the Media Session and leaves fullscreen.

The modal hosts bind visibility to the Alpine `modal` store (`x-show`) and trap focus with
`x-trap.inert.noscroll.noreturn.noautofocus` (vendored `@alpinejs/focus`, registered by `registerHtmlCommonBindings()`
in `js/stores/html-common.js`, local patches in `js/lib/README.md`); `noreturn` and `noautofocus` leave focus to
`modal.js`. A general dialog that needs more room overrides `--modal-content-width` in its own CSS. One alone restyles the
host around it, the **Batch op confirmation**. The **Move to folder dialog** shares its width, its padding, its darker
scrim, the line under its title and the band behind its buttons (`#modalContainer:has(#batchConfirm, #moveToFolder)`), and
caps the box at the window's height, so that its tree gives way before its buttons leave the window.

A dialog of the general modal whose buttons stand on a band is two parts, a `.dialog-body` and then its `.actions`. The
body's padding, `--modal-content-padding` on every side (`core.css`), is the only room around what the dialog says: the
content has none, and the band has no margin, so the room under the title's line and the room over the band are one
declaration and cannot differ. Never space the two parts by a margin on either, nor by a padding of one side. A dialog with
no action is the body alone.

Escape (`global.js`, whose header documents the order) closes one thing per press and consumes the key, so the
browser's own Escape handling of the popover and menus never runs a second time and a background inline edit
survives. What sits on top closes first: a combobox listbox or a context menu before the dialog holding it (focus back
on the menu's trigger), and in Asset detail the Edit panel's warning, its tools and the selected Face before the
dialog (**Edit panel**, **Detail panel**). In fullscreen Escape is the browser's (**Detail navigation**). With nothing
to close it broadcasts `Const.events.escapeKeyPressed` for an inline edit to cancel. An open select picker keeps its
Escape and closes only itself.

The popover dialog (`#popoverDialog`) is a native `<dialog popover="auto">`: no scrim, no focus trap, the page stays
live. The browser owns its visibility (`:popover-open`); `modal.js` changes it only through `showPopover()` and
`hidePopover()`, never `x-show`. The store still names it as the active host, for the shared title and the
one-active-host rule.

- CSS anchor positioning places it (`#popoverDialog` in `core.css`); no JS measures. A popover request names its
  trigger's ID in `data-app-dialog-anchor`, the trigger carries `anchor-name: --<its id>`, and `openModal` sets the
  host's `position-anchor` to `--<that id>`. `js/common/context-menu-markup.js` sets the anchor name on the triggers it
  builds; server-rendered triggers set it inline (**People tab**). Trigger IDs are
  stable, so a list rebuild re-anchors an open popover with no observer.
- `openModal` also passes the trigger as `showPopover({ source })`, so Tab out of the popover continues from the
  trigger. That implicit anchor references one element, which a rebuild leaves behind, so the named
  `position-anchor` overrides it. With the trigger gone or hidden, the host is `data-unanchored`, placed like the
  general modal.
- An outside click light-dismisses it, dropping what was typed. The `beforetoggle` listener (`bindPopoverHost()`)
  does the close bookkeeping synchronously, before that click can request another dialog, so it never cancels the
  click's open; focus is restored only if it was still inside. The `focusout` listener closes it when Tab moves focus
  to a control outside, leaving focus there; a focusout with no related target (a click, a validation swap removing
  the focused field) is left to light dismiss. Escape, the × and a completed operation close it through
  `closeModal()`, restoring focus unless it already sits on a control outside.
- The host has `tabindex="-1"`, as a context menu panel does, so a click on its title, a label or its padding focuses
  the host rather than the body and never reads as focus leaving.
- A form inside fills `--popover-form-width`, with its action `--space-5` below its fields (`core.css`). The Add folder
  dialog's is `--space-6` below them (**Explorer action dialogs**).

A **dialog** is a server-rendered form that completes one user action, hydrated from its `data-app-fragment` kind; a
**modal dialog** is shown in a modal host, a **popover dialog** in the popover host. What describes the dialog is
`data-app-dialog-*` on the fragment root, whatever the presentation: autofocus selector and select-on-focus,
return-focus selector (a control that survives the page update the dialog triggers), `kind`, for wiring beyond the form
(Add to album, Add to location, Move to folder, the Batch op confirmation), and `search-again` (`"true"`), for a dialog
that found nothing to act on, whose close runs the search of the results on show again (**Batch op confirmation**). The
host's one attribute is `data-app-modal-title`. The success event is declared like any request element's
(`data-app-success-event`, `-detail`, `-detail-target-attr-*`); an outcome only the server knows arrives as JSON in the
`App-Success-Detail` header (`BaseController.dialogSuccessResponse`; `Const.http.successDetailHeader` is the client's
copy of `Api.Field.SUCCESS_DETAIL_HEADER`), merged over the declared detail. Single-field actions and small
confirmations tied to a control (folder, album, Location and category actions, People rename, password and delete
dialogs) are popover dialogs; dialogs that need room (Add location's map, Add to album, Move to folder's tree, merge,
the user, Watch folder and External folder forms, an External folder's dialog and the decisions on its Removal hold) and
the confirmations of what acts on a whole set (Purge recycle bin; a Batch op on everything the results hold, a purge and a
restore of picked assets: **Batch op confirmation**) are modal. View settings is the one **inline dialog** fragment (**Inline dialogs**); the advanced search panel is no fragment kind (**Advanced
search panel**).

A dialog the page already holds needs no request: a button with `data-app-open-dialog="#id"` names a `<template>`
holding a `modal` fragment, which `js/fragments/dialog-openers.js` copies into the general modal and hydrates like a
fetched dialog. It takes the place of a dialog still on its way (`dropPendingOpen`), as the latest open asked for does,
so it takes over nothing of that one's: not its opener, nor the `isStale` that would close it. The confirmation of Purge
recycle bin (`htmx/trashbin_header.scala.html`) is the app's one; `hx-confirm` is not used.

`js/fragments/modal.js` hydrates a `data-app-fragment="modal"` fragment by opening the host it was swapped into, so
presentation follows the request's target and the template does not say which. `js/fragments/dialog-operations.js`
runs the operation lifecycle for every dialog kind (`registerDialogKind`):

- `htmx:before:request` captures the dialog's handle (for a modal or popover dialog, the open that displayed the
  fragment) and success metadata while the fragment is still in the DOM; a request the fragment issues while one is
  pending is dropped, and so is one of a dialog that has closed or given way to another, which the browser draws a
  moment longer. A second submit of the same form or button gets there only once the first has settled, since htmx
  queues it behind that one (its default `hx-sync`): dropped if the first closed the dialog, and after a refusal an
  operation of its own. A dialog whose operation must not be sent again by a press made while it is out declares
  `hx-sync="drop"` on the element that issues it (**Batch op confirmation**).
- **No operation is sent by a press that was not made for the dialog** (`isStrayPress`, `js/common/stray-press.js`). A dialog
  opens where the control was that asked for it, so its Delete can lie where the menu's "Delete…" was: near the bottom of
  the window both open above the ⋯. So a later click of a double click is dropped, whatever it lands on, and so is any press
  in the first half second that the dialog is on show. Return in a field is let through, as whoever has typed there has seen
  the dialog. It is one rule for every `modal` fragment, whatever its operation does, so a new dialog that deletes something
  needs nothing for it. The repeats of a held Enter press nothing in a dialog either (`js/listeners/dialogs.js`,
  `dropRepeat`). The Edit panel's warning, which is no fragment, asks `isStrayPress` for its Discard (**Edit panel**).
- While an operation is out its fragment is `aria-busy`, and in the general modal a spinner shows in the toolbar once it
  has been out a second, as in Curation's header (`#modalContainer .busy`, `core.css` alone).
- The response dispatches the success event exactly once and lets page updates through even if the dialog was closed
  or replaced, but closes the initiating dialog only if it is still active.
- A validation response (`HX-Retarget: this`, `HX-Reswap: outerHTML settle:0`,
  `BaseController.dialogFormValidationResponse`) replaces the active form in place, values and errors kept, no success
  event; once the dialog is gone it goes to the snackbar. Its `settle:0` restates the no-settle config (**HTMX 4
  conventions**), which keeps the submitted value in the focused field.
- A response that has both, the replacement and the success detail (`BaseController.dialogOutcomeResponse`), is of an
  operation that was done and left something to read, as a removal that kept some files. The success event is
  dispatched, and the answer takes the form's place in the dialog, which stays open. With the dialog closed by then
  only the event is left, so its detail has to say the main thing (`scripts/test-js/dialog-operations.test.mjs`).
- `htmx:finally:request` clears an operation left pending by a network failure, reports it, and allows resubmission.
- `js/listeners/dialogs.js` registers all of this on `document` (why: **HTMX 4 conventions**).

Asset detail (`js/fragments/image-detail.js`) opens its host at once and hands the load to the detail coordinator.
Its navigation starts from the cell whose thumbnail issued the request (`getModalOpenSource()`), and an open from no
cell (a map pin, an asset's URL) has no previous or next (**Detail navigation**). Its keys are `global.js`'s.

**Context menus** — A folder's, album's or Location row's ⋯ button (its **trigger**, `.menu-trigger`) is a real
`button` with `popovertarget` pointing at a `popover="auto"` panel (`.context-menu`), both built client-side by
`buildContextMenuCtrl` in `js/common/context-menu-markup.js`, so opening a menu sends no request. Trigger and panel IDs
(`folderMenuCtrl-<id>`, `menu-<id>`, and the album and Location equivalents) must stay stable across rebuilds:
rebuilds restore focus by ID, and dialogs name the trigger as their return-focus control.

- An action requests its dialog into `#popoverContent`, naming the trigger in `data-app-dialog-anchor`, or with
  `host: ModalHost.general` into the general modal; `openModal` closes the menu. An action may `run` a script instead,
  which closes the menu itself, and `{ separator: true }` is an `hr` between groups. Panels hold only action buttons,
  never an inline form or dialog host.
- An action that can do nothing now is disabled, not left out: it keeps its place, dimmed (**Control states**), and can be
  neither clicked nor focused. Its `isDisabled`, a function, is asked each time the menu opens (the panel's
  `beforetoggle`) and sets the button's native `disabled`. So what it asks may change under a menu that stays, as a
  folder's count does, and what changes it needs no knowledge of menus. A menu already open stays as it opened.
- Two actions run a script: an External folder's Scan now (**External folders in the explorer**), and a non-root
  folder's **Search here**, first and set apart by a separator. Search here opens the advanced search panel with the
  folder chosen (`openSearchPanel({ folderId })`) and searches nothing until the panel's Search. Anyone who sees the Library can search, so it follows no Permission (a Guest's folder menu is Search
  here alone). It is disabled while the folder is empty (`Folder.isEmpty()`, **Folder asset counts**), where the search
  could find nothing. The root folder has none, so without Organize its cell is empty (`buildNoMenuCell`).
- `buildModalTriggerCtrl` builds the Add buttons, empty-state ones included: into the popover host anchored to the
  button (`ModalHost.popover`, the default), or into the general modal unanchored (`ModalHost.general`, Add
  location); any other host throws.

The server renders the same markup with `includes/menu_ctrl`: an account card's and a Watch folder card's ⋯ menus, and
the Batch ops' Move to menu (**Batch ops**). It takes the IDs of the trigger and the panel, what the trigger shows and
the actions.

- `label` names a trigger that shows ⋯ alone, in its `aria-label` and `title`. A trigger that says in words what it opens
  takes none, since it would be read in place of those words.
- `triggerClass` is the trigger's class, `menu-trigger` unless given. A trigger in words wears the class of the button it
  looks like (`action-button success` for the Move to menu) and ends with the caret of a choice menu's trigger,
  `.menu-caret` (`core.css`), hidden from a screen reader.
- `align`, where it is "center", centers the panel under its trigger.
- An action that dispatches an event in place of a request calls `handleActionClick($event)` first, which closes the menu
  and puts the focus on the trigger. A dialog the event asks for then returns the focus there.

The ⚙ View button (`js/search-results/view-settings-control.js`) uses `buildDialogTriggerCtrl`: a `dialog-only` panel
holding an inline dialog host, cleared on close. It stays invisible until the settings arrive and Alpine has bound
their switches (the reveal waits a microtask behind the mutation observer's, so no switch slides into its state). The
component drops a load response that arrives after the panel closed or reopened, and listens on its root because htmx
dispatches request events on the issuing button, not the panel. The host is emptied as a load starts and on close
(`clearDialog`), so a load never swaps over a leftover fragment.

A **choice menu** picks one of several values: the toolbar's Group and Sort (`includes/search_results.scala.html`).
The server renders a `data-choice-menu="<name>"` host holding one button per option, each a literal search trigger,
the effective one `aria-checked="true"`. Sort lists Similarity first for a described search and Relevance for one
with Search text, and neither otherwise, since the server refuses them. `ensureChoiceMenus`
(`js/common/choice-menus.js`, run on every hydrated root) hands each unbuilt host to `buildChoiceMenuCtrl`, which
turns the options into the `menuitemradio` items of a `role="menu"` panel under a trigger showing the checked choice.
Picking an option closes the menu (focus on the trigger) and runs its search; the results come back with a new
control showing the choice, so the client never updates the label, a failed search leaves the old choice shown, and
the search funnel knows nothing of the control. Host variants:

- **Compact choice menu** (`data-choice-menu-compact`): the trigger shows the checked option's `.glyph` alone, with
  the name and choice in its `aria-label` and `title`. A `.glyph` carries `width`/`height="16"` so an unstyled one
  never draws at 300×150. The one is the explorer's Dock side menu, whose options are dock-side picks rather than
  search triggers, so `js/common/explorer-dock.js` re-checks the options and updates the trigger itself (**Explorer
  dock**).
- Links and actions (the nav's Library menu, **Nav**): options may be links (`a[href]`). An `hr` ends the options;
  each element after it is a never-checked `menuitem` with its own `hx-get` into `#popoverContent`, anchored to the
  trigger, so focus returns there as from a ⋯ action. `data-choice-menu-trigger-class` replaces the trigger's class,
  and `data-choice-menu-choice-only` drops the icon and name, leaving the choice and caret.

Until a host is built, `core.css` hides its children (`[data-choice-menu] > :is(button, a, hr)`, which only an
unbuilt host has). The page's hosts are built by the first hydration, before `initExplorerDock` checks the current
side, so the compact trigger is corrected in the same task, before any paint.

The `contextMenu` Alpine component (`js/alpine/components/context-menu.js`) runs every menu, View settings and the
choice menus included:

- The browser owns visibility: it toggles the panel from its trigger, closes it on any outside click, and keeps one
  open, because the component root is the small menu cell and no panel is a descendant of another entity's panel.
- A menu opens focused on its checked action, else its first; Down/Up wrap, Home/End jump. A disabled action is passed
  by. With every action disabled (a Guest's menu of an empty folder) the panel takes the focus, and those keys and Space
  do nothing: left to the browser they would scroll the explorer, which closes the menu. No type-ahead.
- Unlike the popover dialog, a menu is placed by JS (`placeAnchoredPanel`, `js/common/anchored-panel.js`) and never
  tracks a moving trigger: it closes when focus leaves and on scroll outside the panel, window resize or explorer
  resize.
- Placement briefly sets inline `display: grid` on the hidden panel to measure it. CSS sets `display` only under
  `:popover-open`, because the hidden state relies on the browser's `display: none`; keep the `.context-menu`
  `margin: 0` and `inset: auto` resets so the viewport coordinates apply.
- `closeContextMenu` / `closeOpenContextMenu` close a menu from outside: Escape in `global.js`, the folder model when
  an ancestor collapses, the Location list when a category collapses, and `openModal`. The trigger is found as the
  `[popovertarget]` button in the panel's cell (`getContextMenuTrigger`), not by ID.
- `.menu-ctrl` and `.expand-ctrl` are excluded from folder dragging (`ignoreFrom` in `js/dragdrop/folders.js`).
- A panel lives inside whatever container holds its trigger, so no stylesheet may reach into one with a descendant
  selector: an ID selector outranks `.context-menu:popover-open` and would leave a closed panel displayed. That is why
  `#searchControl .controls > div:not(.toggle-group)` in `includes/search_results.css` targets direct children only, and
  why the rules of `includes/batch_ops.css` go from child to child: the panel of the Move to menu, inside the bar, holds
  an `.actions` of its own.

**Folder tree expansion and viewed scope** — `js/common/folder-tree.js` renders the tree from one JSON fetch that holds
every folder it lists (**Folder asset counts** says which), so expansion sends no request; `js/models/folder.js` is the single owner of expansion state. A **branch**
is a non-root folder with child folders, and only branches carry expansion state. Root is always expanded, has no
gestures, and its name and icon do nothing in Triage. In a non-root row the name and the icon have separate jobs:

- The name (`#folderName-{id}`) is a search trigger for the folder; Triage and the trash reroute its click
  (**Search parameters**, **The explorer in Triage**). A folder drag arms `suppressClickAfterRelease()` at its start,
  so the click its release produces on the name never searches.
- The icon sits in a native `button.expand-ctrl` (`#expand-folder-children-{id}`). A branch's button only toggles. A
  leaf keeps a plain `fa-folder` icon even when it holds assets, and its button is a search trigger like the name.

| Target and starting state | Single-click | Double-click |
|---|---|---|
| Collapsed branch icon (`fa-folder-plus`) | Reveal direct children only | Expand all levels in this branch |
| Partly or fully expanded branch icon (`fa-folder-minus`) | Close the branch and reset descendants | Close the branch and reset descendants |
| Folder name | Navigate to the folder (in Triage: nothing for the root) | No expansion action |
| Plain root or leaf icon (`fa-folder`) | Navigate to the folder (in Triage: nothing for the root) | No expansion action |

Enter and Space are single-click activations. `collapse()` also collapses every descendant branch (the
**reset invariant**: a reopened branch shows one level, and hidden descendant expansion never lingers), and moves focus
that was inside to the branch's button. `_bindBranchGestures` ignores the later clicks of a pointer multi-click and
applies the double-click from the state captured before the first click; its comment explains why. Branches start
collapsed, and nothing is persisted.

`Folder` (`js/models/folder.js`) is the one DOM abstraction for a node of the explorer's tree (`#folder-{id}`, with
`#children-{id}` and `#folderName-{id}`). `Folder.find(id)` returns `null` when a rebuild removed the node
mid-interaction, so a caller handles `null`. The renderer writes the tree JSON's `numOfChildren` and `numOfAssets`
(**Folder asset counts**) on the node and builds each folder's ⋯ menu (`#folderMenuCtrl-{id}` opening `#menu-{id}`). The IDs are
stable, so a rebuild restores focus and re-anchors an open dialog, and a dialog returns focus to its trigger.
`reloadFolderTree(repoId)`:

- Fetches nothing while another explorer tab is shown: the folders tab fetches its tree when it opens.
- Drops a superseded response, and snapshots the expanded folder IDs and the focused control only immediately before
  replacing the DOM, so a gesture made, or focus a dialog returned, during the fetch is not undone. A superseded reload
  ends when the one that replaced it does, so what its caller does next to a row it does to the tree on show. A reload
  also stands down, its failure too, once a count refresh asked for after it has answered before it: that one's tree is on
  show, and is as new or newer.
- Gives the grid's cells their paths from the answer, before it renders it (**Folder path row**). So a rename or a move of
  a folder shows in the cells of every folder below it.
- Re-expands a surviving branch only under an expanded parent, so a folder moved beneath a collapsed parent comes back
  collapsed. A folder the new tree leaves out (deleted, or a Triaged folder once "Show triaged items" is off) loses its
  expansion: listed again, it is collapsed. It reapplies the latest viewed scope independently of the snapshot, so a viewed
  folder left out is marked again once it is back.
- Calls `htmx.process(container)`; Alpine's mutation observer initializes the new subtree. Never also call
  `Alpine.initTree`: it initializes every component a second time and duplicates their listeners.

The listener of `folderAdded` brings a folder just added into view: after the reload it expands the folder's parent and
every branch above that. The explorer's own Add folder opens from a row on show, but a move can make a folder under
collapsed branches, since its dialog has a tree of its own.

An expanded branch and its visible descendants form a **group**: the space between two visible rows is the row gap
(`--list-row-gap`, shared with the albums and the Locations), or twice that where a group starts or ends, never more.
Root is not a group. `static/css/htmx/folders.css` implements it in CSS alone, from `data-expanded`. Indentation: each
non-root node's `--depth` times `--list-indent` (`core.css`, shared with the Location list) sizes the `.trace` grid cell
(`folders.css`), which indents the icon and name while `.menu-ctrl` stays flush left; the root row has no trace cell.
Keep the renderer's markup and these grid rules in sync. The rules of the icons and the branch button
draw the rows of the **Move to folder dialog** too (`:is(#rootFolderList, #moveToFolder)`), whose template writes the same
classes. Its rows have no trace and no `--depth`: there a level is indented by its nesting.

Green marks the **viewed scope**: the folder whose results are displayed and all its descendants, because the results
cover that subtree. It has nothing to do with expansion. `js/common/viewed-folder-scope.js` marks that one node with
`data-viewed-scope`, and one `folders.css` rule colors every `.folder-icon` beneath it. Root is never marked: its scope
is the whole repository. The scope follows what is displayed, never the `searchParams` store: the results fragment
carries the scope the server resolved (`data-results-repo-id`, `data-results-view`, `data-results-folder-id`), and
`js/fragments/search-results.js` (`syncViewedScope`) applies it on hydration. So a superseded or failed navigation never
moves the highlight, it is absent in Triage and the trash, and every tree rebuild reapplies it. Deleting the viewed
folder removes it without selecting the parent.

Triage's accent (`--theme-accent`) marks a **Triaged folder** (the glossary's) on its own row's icon, in either view,
since the tree lists one only where triaged assets are in scope (**Folder asset counts**). `markTriagedRow`
(`js/common/triaged-row.js`, shared with the Location list) sets `Const.attributes.isTriaged` (`data-is-triaged`) on the
node from the tree JSON's `isTriaged`, and one `folders.css` rule colors the icon of that node's own `.controls`, never
a child's. The root is never triaged. The viewed scope's green wins on a row that is both, a Triaged folder in the
viewed subtree: the marker's rule is as specific as the viewed scope's and comes before it. Color alone says nothing to
a screen reader, so the row also ends with ", Triaged folder" in `.visually-hidden` text, after the count and outside
the name, whose text the dialogs and snackbars read. Browse, which lists the triaged rows beside the sorted ones, also
follows the name with " (triage)", muted like the count: `Iceland (triage) (12)`. It is generated text, one
`pages/index.css` rule over both lists' names and those of the **Move to folder dialog**, in its tree and among its
Recent destinations (`main:has(> #content.repository)`), so the name element's text stays the name, and its alternative
is empty (`" (triage)" / ""`), since the hidden term already says it to a screen reader. Triage shows none: the icon's
accent is its marker there. A drop target's fill keeps the icon's color, the marker's as the green's. No other list colors
an icon for it. The Move to folder dialog's tree keeps the accent for the folder chosen, so that the choice stands out; the
advanced search panel's options list paths with no icon, and a native `<option>` of the Location dialogs' selects has none
either.

**Folder asset counts** — Every non-root row shows its folder's recursive asset count in an `.asset-count` cell
(`#folder-count-{id}`, `js/common/asset-count.js`, shared with the albums and the Locations) directly after the name:
`NYC (47)`. It counts the folder's own assets plus those of every folder beneath it, never a recycled one: what clicking
the folder finds in Browse. The tree request's `triaged` decides whether triaged assets count, with the People list's
meaning: without it the count is of sorted assets (Browse with "Show triaged items" off), with `triaged=true` of the
triaged ones too. The tree's fetches send it as the People list's do (`context.triagedVals()`): in Triage and with
the switch on, so a count is what clicking the folder finds in Browse with the switch where it is, and the tree holds
the Triaged folders exactly then. A zero is an empty cell, never `(0)`. The root row shows no count (the nav carries the
repository total), though the tree JSON reports `numOfAssets` for it. The count is not a search trigger, and Triage hides it
(**The explorer in Triage**). The row's node holds the number too (`data-num-of-assets`, none on the root's), so nothing
parses the text. An **empty** folder (`Folder.isEmpty()`, `js/models/folder.js`) has no assets in it or in any folder
below it, as the tree last counted them, in Triage as in Browse, whatever it holds that is not counted (assets in the
Trash, and triaged ones the tree was not asked for). The folder's menu goes by it (**Context menus**, **Controls follow
Permissions**). `FolderService.getTree` computes the counts on every fetch; nothing is stored.
`refreshFolderCounts` re-fetches the tree JSON after an asset mutation (`refreshCounts`, **Nav refresh**), with the
same `triaged` as the reload, and patches each `#folder-count-{id}`, and the number on its node, in place, keeping
expansion, focus and open menus.
It stands down where a reload of the tree, or another refresh, starts before its answer is in, since that brings the
counts too, and settles with that one, so what its caller does next goes by the latest tree.
The answer also gives the grid's cells their folder paths and their eyes (**Folder path row**), and has empty results searched
again (**Results title**), so it is read and used whichever explorer tab is on show. With another one there are no rows to
patch, and the results are all it changes.
It renders in full instead when the answer differs from the one the tree was rendered from in more than its counts
(`shapeOf` in `js/common/asset-count.js`): a folder come or gone, as after a restore un-recycles one, a flag cleared,
as when a sort or a move of a sorted asset takes a Triaged folder into Browse with the folders above it, or the status of
an External folder changed. So a sort needs no reload of its own, and every other mutation patches counts alone.
A folder of an External folder names it in the tree JSON (`externalFolderId`), and its top folder has its status there
(`externalFolderStatus`: `available`, `scanning`, `paused`, `unavailable` or `on_hold`; **External folders** in
`altitude/AGENTS.md`). How the rows show both, and when the tree is read again for them with nobody asking:
**External folders in the explorer**.
Assets also come with no mutation of the page's own: by a Watch folder, or from another tab or account. So results that
land for a folder with something found while its row counts nothing ask for the counts too (`recountIfEmpty`, called by
`js/fragments/search-results.js`), or its Search here would stay disabled over the assets on screen. It is once per
results, after a reload of the tree under way, and never where the folder has a count or no row. Any other count can be
behind until the next refresh.

The tree follows the switch: `js/fragments/explorer.js` watches `context.triagedVals()` (`onTriagedValsChange`, set
once the first of the folders and Locations tabs is shown) and reloads the tree and the Location list when its answer
changes, as the People tab reloads on the store's `triaged`. Only the tab shown fetches; the other fetches when it
opens. The answer changes in Browse alone: a page keeps its view, and a view change is a page load, whose tabs fetch
with the new view's answer. It follows the store, so the lists also reload when a search brings a triage filter of its
own (an advanced search's "Search in" pick) and when a later search drops that one, or a URL's, for the remembered
choice (**A pick lasts one search**).
A viewed folder the tree leaves out loses its highlight and keeps its results, as one deleted does: the results title
of a Triaged folder stays over no results (Browse refuses no folder).

**External folders in the explorer** — An External folder (the glossary's) is a row of the folder tree. An Admin adds one
with "Add External folder" (`#addExternalFolderBtn`, beside Add folder) and manages it from its row. For anybody else it
is a folder to look into.

The rows (`markExternalRow`, `js/common/external-row.js`):

- Every folder of it has the eye over its glyph (`.external-icon`, `core.css`), slashed while the directory is
  unavailable. The folders below the top one have it too, since nothing else tells that none of them can be changed. The
  eye is `::after` on the glyph's own `<i>`, so whatever else shows an External folder's glyph adds the same class
  (`externalIconClasses`). It lies on a disk in the page's color. An External asset's thumbnail has the eye by itself
  (**The badge of an External asset**).
- The top folder's name is followed by what the External folder is doing: "(scanning now)", "(paused)", "(unavailable)" or
  "(on hold)", and nothing while it is available. It is generated text, as " (triage)" is, from `data-external-state` on the
  name. The words tell the states apart. The last two, which wait for somebody, are in `--warning-color` as well.
- The row ends with ", External folder" and those words in `.visually-hidden` text.
- It has neither the `drag-drop` nor the `dropzone` class, so it is not dragged and takes no drop.
- Its menu has Search here. The top folder's has an Admin's actions too: Scan now (disabled while it scans or is paused),
  External folder… (the dialog below, in the general modal) and Delete… (a popover dialog). Pause, Read again and Edit
  are in the dialog, not in the menu.

**The tree follows the scans.** The server tells a page nothing of them: the status feed is the Import page's, for holders of
Import, and tells of Imports. So the page reads the tree again by itself while it lists an External folder
(`js/common/external-follower.js`): every 5 seconds while one scans and for 2 minutes after an action, and once a minute
otherwise. A hidden page asks nothing and catches up once it is shown. Such a read (`refreshFolderCounts` with `isUnasked`)
patches the counts. It builds the rows again only where more than a count changed, never under an open menu or a drag,
and without moving the explorer's scroll. It fails in silence.

- It is not sent while a read is out that somebody's doing asked for, and is tried again after it. What follows an action goes
  by the tree that is read after it, so that read is not to be overtaken.
- The answer of a read sets the time of the next, and one that a later read overtook is dropped. So a read that somebody's
  doing asked for and that fails has the next one a minute later, as a failed read that nobody asked for has
  (`_followAfterFailure`). Only while a tree with an External folder is followed: the follower's `retry` does nothing
  before one was read, after one without, or after it was told to stop.
- Once the session has ended it stays on the page, which keeps the Selection, the scroll and what was typed: its 401 does not
  lead to the login (`isUnasked` in the axios config, **HTMX 4 conventions**), and no further read is sent. What somebody does
  next leads there.

Once the folders tab has been on show the page goes on reading with another explorer tab open, as the cells follow the tree too:
their paths, and whether their External folder is unavailable (**The badge of an External asset**), as does the icon of the
folder that the results are of (**Results title**). The results do not: new assets come with the next search, as those of a
Watch folder do. Only results with nothing in them are searched again by themselves (**Results title**).

`EXTERNAL_FOLDERS_CHANGED_EVENT` (`js/listeners/external-folders.js`) follows every action: the message, and the tree at once.
Where assets left the Library the search runs again with every count. A folder that went with the change is taken out of
the search first, as a search in it would fail.

The dialogs, each an Admin's:

- **The form** (`htmx/external_folder_form`) has the path first, as the name is proposed from its last part until one is
  typed (`externalFolderForm`, `js/alpine/components/external-folder-form.js`). An edit proposes nothing. Both say that the
  files are never changed.
- **The dialog** (`htmx/external_folder_dialog`, `#externalFolder`) shows what was so as it opened. An action closes it, and
  the row says what follows. A Removal hold comes first in it: what is gone or changed, why the scans ask, what to do if
  the files are only away, the first files, and then the buttons of the decisions. Each opens a confirmation. Why the scans
  ask is worded once for each `HoldReason`, and where the reason is not known the dialog claims none (`Unknown`). Under
  Changes it says where the directory cannot be watched, or some of it, so that the scans alone notice what changes. While all
  of it is watched the dialog does not say so: a network mount may tell nothing of a change.
  - Under Files it counts the files of each kind. Of those that are gone it says "on hold" during a hold, and otherwise that
    the next scans decide what becomes of them. It promises no removal: some may be no asset's, and many at once go on hold.
    To say more it would need the gone originals counted apart from the other files, which `ExternalFileDao.countsOf` does
    not do.
  - Read again (the `retry` route) has the files that failed and those that are unsupported read again, so it names neither
    kind, and nor does its message ("2 files of Archive are read again"). It shows while there is one of either.
  - Under Not read it lists the directories that could not be read where there are two or more. The note names one alone, and
    the first of several (`DIRECTORY_UNREADABLE`, `DIRECTORIES_UNREADABLE`).
- **The confirmations** (`htmx/external_folder_removal_dialog`, `htmx/external_folder_acceptance_dialog`) and **Delete**
  (`htmx/delete_external_folder_dialog`) say what people made of the assets, all of which goes (`includes/asset_work`), or
  that there is nothing of the kind. They leave the initial focus on the close control (**Modals**). Their words are in
  `MESSAGES.md` with those of the other confirmations.
- A count and what it counts is `Util.counted` ("1 asset", "1,234 assets"), in these templates as in the messages of the
  routes. A sentence whose other words change with the number keeps a form for one and one for several.
- The two confirmations and the dialog are no taller than the window has room for. Their text scrolls under the title bar,
  which stays (`external_folder_dialog.css`, with the Move to folder dialog's rule for the box).
- Everything returns focus to the row's ⋯, and Delete to `#addExternalFolderBtn`.

Tests: `ExternalFolderControllerTests` (the routes, what the dialogs say, and a file that shows in the tree with nobody
asking) and `ExternalFolderDialogTests` (unit: the words of each reason); under Node `folder-menu.test.mjs` (the rows),
`external-follower.test.mjs`, `external-folders.test.mjs` (what follows an action) and `external-folder-form.test.mjs`.

**Albums** — The Albums tab (`views/htmx/albums.scala.html`) is a flat list rendered by `js/common/album-list.js` from
the JSON list endpoint: one `.album` row (`#album-{id}`) per album, menu | icon | name | `.asset-count`. Icon and name
are `data-app-search-album-id` triggers; the row's `.controls` is a drop zone (`js/dragdrop/albums.js`) for a thumbnail,
alone or carrying the Selection.

- Albums hold pointers only (**Albums** in `altitude/AGENTS.md`). A drop adds memberships
  (`assetActions.addAssetsToAlbum`) and the grid does not change. The counts are patched in place by
  `refreshAlbumCounts`, which `refreshCounts` also calls after every asset mutation, because recycling drops an asset
  from its albums.
- The viewed album follows `data-results-album-id` on the results fragment, as the folder scope does, and colors its
  row's icon green. Remove from album is in **Batch ops**.
- Add to album, the Move to menu's Album (**Batch ops**; `batchAddToAlbumRequested` → `add_to_album_dialog` in the modal
  host): `js/fragments/add-to-album.js` fills the hidden `assetIds` field (`dialogSubject`, shared by every dialog on
  the Selection) and keeps the success detail naming the chosen album, whose row may not be rendered. "New album…", the
  last option, has an empty value: the server then creates the album and adds the assets in one transaction
  (`AlbumService.addAssetsToNewAlbum`).
- Over a whole search the same template renders another form (its `over` parameter), served by the dialog route of every
  Batch op (**Batch op confirmation**): it says how many assets it adds, carries the search's filters and the Exclusions
  in place of `assetIds`, and names its select `targetId`, since `albumId` is a filter. The option shown is the album
  the request named, if any. The hydration finds the select by its tag, so it is the same for both, and the success
  event and its detail are too, but for what is added: picked assets' IDs (`assetIds`) or the `search`
  (`dialogSubject`). Return in the name field submits either form.
- The server's detail adds `added` and `created`. The `assetsAddedToAlbum` listener, the same for both forms, reports
  the server's number through `assetActions.reportAddedToAlbum`, the report a drop makes too ("Already in album" when
  nothing was new, and "No assets added" for an album just created, whose search matched nothing by then), takes what
  was added out of the Selection (`unselectAdded`, **Batch op confirmation**), and reloads the list for a created album
  (it needs a row) or refreshes the counts otherwise.
- Add album opens from `#addAlbumBtn`, or from `#addFirstAlbumBtn` while there are no albums; the renderer builds both
  and shows one. Deleting the viewed album searches back to the whole repository. `albumAdded` / `albumRenamed` /
  `albumDeleted` reload the list, which restores focus by ID, or focuses the visible add button when the change hid the
  dialog's return control (`focusAddAlbumControlIfFocusLost`).

**Locations** — The Locations tab (`views/htmx/locations.scala.html`) is rendered by `js/common/location-list.js` from
the JSON list endpoint, in path order (**Locations** in `altitude/AGENTS.md`). It works like **Albums** (pointers only,
drops, count patching by `refreshLocationCounts`, the viewed row, focus recovery by
`focusAddLocationControlIfFocusLost`), with one level of nesting and the triaged rows:

- A category node (`.location.category`, `#location-{id}`) holds its row and its Locations' `.child` rows, indented by a
  `.trace` cell like a folder. A category holds no assets: no count, no drop target, no search trigger, never green.
- A category with Locations wraps its icon and name in one native button (`#location-expand-{id}`) that only expands or
  collapses. A double-click toggles once (later clicks of a pointer multi-click are ignored), and there is no recursive
  action. A category with no Locations is plain.
- Categories start collapsed. Expansion survives every rebuild (snapshotted immediately before it) but not a page load.
  Collapsing moves focus that was inside to the category's button. Expanded categories get the folder tree's
  **group** spacing.
- A Location's icon and name are search triggers (**The explorer in Triage**).
- The viewed Location follows `data-results-location-id` on the results fragment, as the viewed album does. An advanced
  search of several marks no row, since their IDs together name none. Only its own icon turns green, never its category's.
- A Triaged Location's row and a triaged Category's take the folder tree's marker (**Folder tree expansion and viewed
  scope**): `data-is-triaged` from the list JSON's `isTriaged`, Triage's accent on the row's own icon (a Category's
  marker never reaches its Locations), ", Triaged Location" or ", Triaged Category" in hidden text, and in Browse the
  " (triage)" after the name. Its
  `locations.css` rule is less specific than the viewed Location's and comes before it, so a viewed Triaged Location is
  green.
- Add to location, the Move to menu's Location, works like Add to album without creating, its form over a whole search
  included. Its options read `Category › Location`, so the success detail takes the bare name from the option's
  `data-name`. The detail also holds the picked assets the form adds (`assetIds`, off the hidden field), whose TODO rows
  alone are read again; over a whole search it names none, and every loaded cell's are (**TODO row**).
- Add location is a modal dialog in the general modal host, sized for the **Location pin editor**; the other Location
  dialogs are popovers. Delete returns focus to `#addLocationBtn`, because the row goes away.
- Every dialog event reloads the list; `locationDeleted` also reloads the Triage summary, since the Location's assets
  may now be in no Location. After an add the listener expands the category the new Location went into
  (`expandLocationCategory`, from the success detail's `categoryId`, an adopted Location's own: **Explorer action
  dialogs**); a move into a collapsed category leaves it collapsed, as moving a folder under a collapsed parent does.
- Deleting a Location the search names drops it from the search (`replaceId("locationId", id, null)`) and searches
  again, keeping the other filters. Deleting a category leaves its Locations at the top level.
- The list holds the Triaged Locations and the triaged Categories where triaged assets are in scope: the reload and the
  count refresh both send `context.triagedVals()`, and the list reloads when its answer changes, as the folder tree does
  (**Folder asset counts**). A Location's count is of all its members either way. `reloadLocationList` fetches nothing
  while another tab is shown. `refreshLocationCounts` renders in full when the answer differs in more than its counts,
  as when a sort or an add of a sorted asset takes a Triaged Location into Browse with its Category. A viewed Location
  the list leaves out loses its highlight and gets it back once listed again; a category left out comes back collapsed.

**Location pin editor** — A Location's pin is placed on a map, never typed. The Add location form nests a
`data-app-fragment="location-editor"` root, and `js/fragments/location-editor.js` builds a Leaflet map in it.

- The form's hidden `latitude` / `longitude` inputs are all the server sees. A validation replacement re-renders them
  with the submitted values, so the re-hydrated editor opens on that pin; otherwise it opens on the displayed results
  map's view (`getDisplayedMapView()`) or the world.
- `#locationEditorMap` has `tabindex="-1"` so that Alpine's focus trap leaves Leaflet's keyboard handling alone.
- One editor exists at a time: hydrating disposes of the previous map. It hydrates after the modal hydrator. Leaflet
  measures its container on creation, while the modal host is still hidden, so the map is sized again once the
  container is displayed and on every resize.
- The pin is an `L.divIcon`, so Leaflet's marker images are not vendored. Leaflet is a plain script (`window.L`), loaded
  with its stylesheet on first use (`loadLeaflet` in `js/common/vendor-loader.js`); the hydrator waits for it and skips
  a fragment removed meanwhile.
- The optional place search (geocoder flag) goes through `/api/map/r/:repoId/geocode`, and the newest search wins.

**People tab** — The People tab (`views/htmx/people.scala.html`, `static/css/htmx/people.css`) is a shell the browser
fills. `#people` (`x-data="peopleTab"`, `js/alpine/components/people-tab.js`) holds the **Main pane** and, in
**Split view**, the **Duplicate pane** (glossary terms), each a `section.pane[data-app-people-pane]` with bucket
switches over an empty `.list` host. Nothing of the tab is server state.

- Each pane's switches are the three disjoint **People buckets** (Matched, Hidden, Unmatched; `CONTEXT.md`), in the
  View dialog's switch pattern with the pane name in their IDs. A pane lists the union of those switched on; a first
  visit shows Matched alone.
- `loadPane` asks `GET /htmx/people/r/:repoId/list` (`PeopleActionController.listPeople`) with `pane` and `buckets`,
  through `htmx.ajax` into the pane's `.list`: on init, on a switch flip, on `peopleChanged`, and when "Show triaged
  items" flips (a `$watch` on the store's `triaged`). The host's `hx-sync="replace"` aborts the pane's load still in
  flight, so the latest bucket set lands.
- `triaged=true` is added only when `searchParams.showsTriaged()` or the view is Triage (`context.triagedVals()`). Never forward the store's value
  as is: the `null` it holds for a Guest and outside Browse would go out as `triaged=null`, a 400.
- In `htmx/people_list` a cell is found by `data-person-id` and has no id, since a person may be in both panes. Its
  number is `ListedPerson.visibleCount`; a person with nothing to find is left off (**People** in `docs/faces.md`).
- The face link and the name link are both search triggers.
- The rename pencil (Edit metadata's) is a sibling after the name link, not inside it, so it is no search trigger.
  `people.css` shows it on hover and on `.cell:has(:focus-visible)`, not `:focus-within`, so focus a click left in a
  cell shows no second pencil.
- The pencil anchors its dialog (**Modals**), and its ID carries the pane (`personRenameCtrl-<pane>-<personId>`)
  because a person can be in both panes and two pencils with one ID would be one anchor. That is why `loadPane` sends
  `pane`. The dialog's return focus is a selector, so it finds the pencil the list renders again, and its hidden `pane`
  field lets a refusal's replacement name the same pencil. A name another person holds offers the merge
  (**Event Flow**).
- In Triage the buckets and Split view are Browse's (**The explorer in Triage** for the hidden numbers and drops).
- The component listens on `document.body` for `peopleChanged` (each displayed pane reloads with its own buckets) and
  `dockSideChanged`, from `init()` to `destroy()`: the events are dispatched on the body, an ancestor of the shell, so a
  listener on the shell never sees them. Lookups start from `this.$root`, because in a `@click` handler `$el` is the
  button.
- `localStorage` `Const.localStore.peopleView` holds the split, each pane's buckets and each axis's pane sizes, written
  on every change and read once in `init()` (`rememberedView` validates it).

**Split view** renders the Duplicate pane under `<template x-if="split">`, and a Split.js instance made in `$nextTick`
divides the panes along the axis the **Dock side** calls for (`effectiveSide()`, `js/common/explorer-dock.js`): stacked
under a left or right dock, side by side under a top or bottom one, each axis with its own sizes. `dockSideChanged`
remakes the instance on the new axis. Turning Split view off destroys the instance, removing its gutter and inline sizes,
before `split` drops the pane, and `destroy()` does the same when another tab replaces the fragment. The Duplicate pane
copies the Main pane's buckets the first time only; from then on the two are remembered apart.

`js/dragdrop/people.js` binds cells in both panes, so a drop across panes merges like any drop. Drag start arms
`suppressClickAfterRelease()` (`click-suppression.js` under **Key Files**), so the release's click on the link under the
pointer does nothing, and points `autoScroll` at the cell's `.pane .list` (the pane is `overflow: hidden`).

The lists scroll only through a height chain across files: `#explorerViews` (`static/css/pages/index.css`) is an
`auto 1fr` grid at full height, `#explorerPanelContent` scrolls every tab, `#people` is a full-height flex column or row
by `html[data-dock-side]`, and a pane is an `auto 1fr` grid with both minimums reset whose `.list` scrolls.

**Triage summary** — `#triageSummary`, in `#triageRow` under the results toolbar (`includes/search_results`,
**Results title**), hosts the Triage summary. The server renders the row in Triage alone, and the host only for the
whole of Triage (`isNarrowed`, **Results title**): it counts the whole of Triage, which narrowed results do not show, so
their row holds the Triage-only notice instead (**Results title**), as it holds no Curate All. Either row starts with the
button that moves assets out of Triage (**Results title**). A map area narrows, so the
crowded-pin panel, whose results always have one, holds no second host. The host is `hx-preserve`: it loads once with
the first results and every later search that renders it keeps it, so a sort, a grouping or a change of layout is no
extra request; a search that renders no host drops it, and the next that renders one loads it again, so a count followed into its Triage subset takes the summary away until
the Results title's × brings the whole of Triage back. The fragment's wording and counts are the server's
(**Triage summary and empty Triage results** in `altitude/AGENTS.md`): the total ("There are 108 items in triage.", "There
is 1 item…", or "There are no items in triage." alone), then a sentence for each Triage to-do in their order ("40 have no
folder.", "108 have no Locations.", "13 have unknown people.", "3 have no Date Taken."), singular at one ("1 has no
folder.") and with no number at zero ("All are in a folder.", "All have a Location.", "None have unknown people.", "All
have a Date Taken."). Each count above zero, other than the total, is a search trigger for its Triage subset
(`data-app-search-subset`). Its `aria-label` names what it shows ("Show the 40 items in triage with no folder"), since
its text is a bare number, and it opens under its own Results title (**Results title**). The paragraph is deliberately not a live region: the snackbar has already
reported each change it counts, and a region would read the whole sentence again on every reload.

Every reload goes through `reloadTriageSummary` (`js/listeners/triage.js`), which does nothing while no host is shown,
and is asked for by `app.reloadTriage({ assetIds })` alone, which reads the TODO rows again too, beside the summary and
with no host of their own (**TODO row**): every change the summary counts can change a row. It runs on `peopleChanged`,
every `FrontendApp.reloadNav()` and `reloadLocationCounts()`, and `locationDeleted`. One change asks several times in
one task, so the asks join one request after a microtask. The request is issued from the host, so htmx's default
`hx-sync` queue orders the reloads and a response never lands after a newer one.

**TODO row** — In Triage each grid cell's `.metadata` opens with the asset's TODO row (`includes/todo_row`): its Triage
to-dos (`CONTEXT.md`) as badges, in their order. An asset with none has no row, and Browse and the Trash never render one,
even for a triaged asset (**TODO rows** in `altitude/AGENTS.md`). Every grid of the Triage view has the rows: flat and
grouped, appended pages, a Describe search's and the map's crowded-pin panel; under a Location grouping each of an asset's
cells has its row.

```html
<div class="triageTodos">
    <span class="todo-badge" data-triage-todo="noFolder"><i class="fas fa-folder" aria-hidden="true"></i> No folder</span>
    <span class="todo-badge" data-triage-todo="noDateTaken"><i class="fas fa-calendar-times" aria-hidden="true"></i> No Date Taken</span>
</div>
```

- The row is a metadata field like the others: a `div` whose class is its field's name, so `show-triageTodos` on
  `#assets` is what shows it (**Metadata field visibility**). Unlike them it has no label and no `title`: its badges name
  the to-dos.
- A badge names its to-do in `data-triage-todo`, the to-do's API value (`TriageSubset.apiValue`, `Const.search.subsets`),
  which a scoped color can key on. Its glyph comes before its name, `aria-hidden`: `fa-folder`, `fa-map-marker-alt`,
  `fa-user-secret`, `fa-calendar-times`, each plain, where the subsets' Results titles slash the folder and the marker.
  `TriageSubset.glyph` is the one map from a to-do to its glyph, for both (its `slashed`), read from
  `includes/todo_glyph`, a template so that the style guide's scan counts the icons.
- The row carries no `data-asset-id`, which belongs to the thumbnail boxes (**DOM Addressing Convention**): a script
  reaches an asset's rows through its cells (`cellsOf` in `js/search-results/cells.js`), at `.metadata > .triageTodos`.
- `POST /htmx/triage/r/:repoId/todos` answers the rows anew from the same partial (`htmx/triage_todos`): a JSON body
  `{"assetIds": [...]}` of at most 500 IDs (`Const.Triage.MAX_TODO_ASSETS`) is answered a
  `<template data-app-asset-id="<id>">` per asset, sorted by ID, holding its row, or empty for an asset with no row. The
  answer is parsed apart from the document, where the templates' content is inert; an empty entry means the asset's
  cells have no row. Parsed as a document (`DOMParser`; the answer opens with `<!doctype html>`, `htmlResponse`), the
  top-level templates land in its `<head>`, where the HTML parser puts a `<template>` met before any content of the body:
  query the parsed document for them, never its `body`. A read past the time limit is a plain-text 503 that says the TODO rows took too
  long (`Const.Msg.Err.TODOS_TIMED_OUT`).

The styles are `static/css/includes/search_results.css`'s (the style guide's Badges & states holds the row's specimen):

- The row is a flex row that wraps, its badges `--space-2` apart from the left edge the other rows' labels start at,
  where every other row is one ellipsized line; a badge keeps its name on one line (the rows' `nowrap`).
- A badge (`.todo-badge`) is a static badge, not a chip: `--radius-small`, never the pill, and `letter-spacing: normal`,
  which resets the labels' tracking it would inherit. It is padded `--space-1` by `--space-3`, in the strip's
  `--font-size-small` at the normal weight, its name as written; the glyph takes the badge's font size.
- Its color is `--todo-color`, which a rule keyed on `data-triage-todo` declares: No folder `--info-color`, No Location
  `--warning-color`, Unknown people `--theme-accent`, No Date Taken `--error-color`. The color at 0.18 fills the badge
  (`hsl(from … / 0.18)`), and the name is the color with its HSL lightness moved, in relative color syntax:
  `light-dark()` darkens it by `--todo-step-light` in the light theme and lightens it by `--todo-step-dark` in the dark
  one, since the plain colors read 3.0 to 3.6:1 over the strip on Triage's striped pane. HSL keeps the color's hue and
  saturation and never leaves sRGB, so no step is clipped into another hue.
- The steps are whole points of HSL lightness, each the least that keeps its name at 4.6:1 or more in its theme, a
  margin over AA's 4.5:1 larger than the browser's rounding of the blended colors moves a ratio (about 0.04), measured
  against the fill composited over the strip on the darker and on the lighter stripe. Each to-do's rule declares its two beside its color, and the values live
  there alone. A new to-do, or a change to a to-do's color, `--theme-secondary`, `--theme-neutral-2` or the stripes, is
  measured again: the four colors' tokens in `core.css` say so beside them.
- A strip opens for the row only where there is one (`:has(> .triageTodos)`), so a cell with no to-do and no other
  field shown has none; any other field shown opens every strip.
- Triage hides a cell's "NO DATE" marker beside its "TRIAGE" one: the row's No Date Taken says it.

The "Triage To-dos" switch of View settings shows the rows (**Inline dialogs**). Its field, `triageTodos`, is in the
`gridMetadataFields` set like the others, but kept as an opt-out (`search-results/metadata-fields.js`):
`Const.localStore.hideTriageTodos` reads "true" once the switch is turned off and is absent while it is on, and the
saved list (`gridMetadataFields`) never holds it, so a list saved before the row existed leaves it on. The switch is
offered only in Triage (`hasTodosOption`); elsewhere the set still holds the field and `#assets` its class, which
shows nothing, as only Triage renders rows.

The rows are kept current by the changes that reload the Triage summary (**Triage summary**): `app.reloadTriage({
assetIds })` reloads the one and reads the other again, through `reloadTriageTodos(assetIds)` in
`js/search-results/todo-rows.js`, which reads the rows and swaps them in, and the DOM-free
`search-results/todo-refresh.js`, which decides when and of which assets:

- `FrontendApp.reloadNav({ assetIds })` and `reloadLocationCounts({ assetIds })` ask for the assets their caller
  touched, and `refreshCounts({ assetIds })` hands its own to both and to `peopleChanged` (**Event Flow**): a move, a
  recycle or sort of picked assets, a restore, a purge, an add to a Location (a drop, the Add to location dialog's) and
  a removal from one. An ask that names no assets is for every loaded cell's: a Person or Face change, a folder delete
  (`reloadNav()`), a Location delete (`locationDeleted`), an add to a Location over a whole search (an empty list in its
  place would read none), a Batch op on the whole results done once other results are on show (**Batch op
  confirmation**), a change Curation announces (`curationChanged`: a reopened set can bring a frame back) and a Trash
  purge. `NONE` (`todo-refresh.js`) asks for none: a change that searches again beside its count refresh passes it
  (`refreshCounts({ assetIds: NONE })`: a Batch op on the whole results but an add, a Curation write settled after the
  close, a close that searches again), since the new grid's rows are rendered fresh and the cells on screen until it
  lands are the outgoing grid's. It is a symbol and not an empty list, so no caller turns "none" into "every cell" by
  leaving it out; an empty list asks for none too.
- Only assets with a cell in the grid are asked for (`loadedAssetIds` and `thumbnailsOf`, `search-results/cells.js`):
  a recycled, sorted or removed asset, whose cells left, is not, and an ask left with none sends nothing. Each answer is
  spread over every cell of its asset (`cellsOf`): a Location grouping's cells of one asset all change. A row's height
  follows its badges, so the cells above the screen can grow or shrink; the swap keeps the cells on screen where they
  are (`keepingGridViewport`, `page-window.js`), since `#assets` has `overflow-anchor: none`.
- It is not tied to the summary's host, so it runs in a Triage subset, which has none. Fixing a to-do there leaves the
  cell, as the subset's results are not searched again: only its badge goes, and with no to-do left, its row and, with
  no other field shown, its strip.
- It does nothing outside Triage or while the switch is off. Turning the switch on reads every loaded cell's rows anew
  (`viewSettings.toggle`), since no row was kept current while hidden; until the answers land they show as they were,
  one request for up to 500 loaded assets and more, one after another, past that (the page window folds pages once the
  loaded cells pass `MAX_LOADED_CELLS`, 600, so it can hold more than 500).
- The asks of one task join after a microtask, their assets once each, an ask for every cell taking them all
  (`search-results/todo-refresh.js`). The join goes out in batches of at most `Const.triage.maxTodoAssets`
  (`Const.Triage.MAX_TODO_ASSETS`), one request at a time; an ask made while one is out waits and joins the next, so
  the answers land in the order asked and an older one never overwrites a newer. A request gives up after
  `Const.http.requestTimeoutMs` (60 s, `constants.js`, as Curation's do), so one that never answers cannot hold up the
  reads after it. The server's own limit is PostgreSQL's read statement timeout (`db.postgres.read_statement_timeout`,
  30 s by default), past which it answers a 503; under a longer one, or on SQLite, which has none, the client's time can
  run out first.
- A failure is reported by the rule every htmx request's failure is (`reportFailure`, `js/common/request-failure.js`;
  **Event Flow**): a plain-text 403 or 503 as its text (a read past the server's time limit is a 503 that says
  "Reading the TODO rows took too long"), a plain-text 409 as a warning, any other failure as an error that names the
  request and its status, nothing for a 401. A request that got no answer, one whose time ran out included, is logged
  to the console alone, as htmx leaves one unreported. The batches after a failed one still go out.

**Batch op confirmation** — `htmx/batch_confirm_dialog` (`#batchConfirm`, `static/css/htmx/batch_confirm_dialog.css`)
confirms a Batch op on everything the results hold (the glossary's **Select all**), whatever the op, but where a dialog
the op's target is chosen in confirms it instead: Add to album's and Add to location's always, and the **Move to folder
dialog** for a move that names no folder, as the Move to menu asks for one (last in this section; `BatchOp.Confirmed`;
**An operation on a whole search** in `altitude/AGENTS.md`). A drop on a folder names it, and is confirmed here. Each of
the four dialogs is a `modal` fragment for the general modal, and `POST /htmx/batch/r/:repoId/dialogs/confirm` answers
the one that confirms the op it is asked for. Every Batch op that is offered after Select all asks for its dialog then
(**Batch ops**), the sort of a whole Triage search with nothing selected too (**Sort dialog**), and the Trash's own ops,
a purge and a restore, on picked assets as well: neither runs unasked. A drop of picked assets on a folder asks nothing.

- `js/assets/batch-op.js` is the one place it is requested, into the general modal:
  `requestBatchOpDialog({ op, targetId })` over the results on show, `requestPickedBatchOpDialog(op)` on picked assets.
  The first request is a JSON body of texts: the op by its API value (`op`, `Const.batchOps`), the search whose results
  are on show (`shownParams()`), the Exclusions (`exceptIds`, left out when there are none) and `targetId`, the folder,
  album or Location a move or an add was dropped on. One asked for from the Move to menu names none, and a removal's is
  in the search. The op's own three fields win over a parameter of the search with their name; the search has none
  (`batch-op.test.mjs`), which is why a target is not named `folderId`, `albumId` or `locationId`. A member may ask; the
  server refuses an op the account lacks the Permission for.
- The request on picked assets is `op` and their IDs (`assetIds`, separated by commas) with nothing of the search, not
  even the view: the server refuses the two together, and refuses picked assets here for any op but a purge and a
  restore (**An operation on a whole search** in `altitude/AGENTS.md`).
- The request's source is the main page's footer (`#batchOpRequests`, `index.scala.html`), which holds the second copy
  of the Batch ops: an `htmx.ajax` POST needs one (**HTMX 4 conventions**), a button can leave with its results, and a
  drop has none. It declares `hx-json-enc`, and `hx-sync="replace"`: of two requests the last one's dialog opens, where
  htmx's default would queue it and open it over the first. No named field may go in the footer, which every request
  would send (`IndexControllerTests`). The style guide has no such element, so nothing on it asks for the dialog.
- **No dialog confirms an op on other assets than the page shows as selected.** The server can take its time, and the
  user and the page go on meanwhile. So the request is made with an `isStale` (**Modals**; `openWhileOnShow` of
  `batch-op.js`), which compares what the page showed then with what it shows now: the results (others each time a
  search lands, the same search's too), the Selection's form, and the Exclusions or the picked assets. The dialog
  of a purge or a restore of picked assets is held to the same, and the dialogs a target is chosen in are asked for
  through it on picked assets too (`requestPickedAssetsDialog`), their form being filled only as it opens. Never ask for
  a dialog on the Selection with a plain `htmx.ajax`.
  - As the answer lands: after any change, or with a search of the pane out (`isSearchOut`), whose results would close
    it at once, it opens nothing. It is asked for again where the press that asked still stands, over the same search
    with the Selection in the same form: an Exclusion marked or put back, the Exclusions cleared by Select all, an
    excluded asset dragged away, another asset picked, the same results read anew. Otherwise nothing is: the Selection
    was cleared or ended, or other results are on their way.
  - While it is open: results that land under it, from a search a listener runs, or an action that settles and takes an
    asset away, close it, with a warning ("The results changed, so the dialog closed"). A press that reaches the closing
    dialog sends nothing (**Modals**). What it had already submitted goes on.
  - A page of the grid landing changes nothing of what is selected, so it neither cancels nor closes.
- Build the request by the store's `shownParams()` alone, the search the results' total counts and the Selection was
  made over. With a search in flight, or after one failed, the rest of the store is another search than the grid's,
  whose Exclusions would then go with it (**Search parameters**, the search on show).
- One match on `BatchOp` in the template words every op: its title (`Const.UI`), what becomes of the assets, the action
  and its color (primary for Move, Restore and Sort, the dialog's main action; warning for Recycle and the two removals;
  error for Purge). The sentences are markup (Twirl's `html"…"`, which escapes the text put into them): the number of
  assets and the target's name in its quotation marks are `strong`, the root folder, the Exclusions and the picked
  assets left out are not. A new op is a case there, and a non-exhaustive match warning until it is one.
- It has a look of its own in the general modal, which `batch_confirm_dialog.css` gives the host while it holds
  `#batchConfirm`, so every other dialog there keeps the shared one of `core.css`. The box is the popover dialog's
  frosted surface (hairline, `--radius-large`, `--float-shadow`), centered in the window; one taller than the window
  starts at its top and scrolls. The host's tokens are set again on it for the title bar's height, and for the width,
  the padding (`--space-8`) and a darker scrim, `--shadow-color` at 0.55, which the **Move to folder dialog** takes too.
  So it does what is drawn in the action's own color, `--action-color`, which the host takes by `:has()` from the class of
  the action it holds: `--theme-accent` (a `.primary` one, and over nothing, where there is none), `--warning-color` or
  `--error-color`. At 0.6 it is the line under the title (`--border-hairline-dotted`), and at 0.1 the band the buttons
  stand on, edge to edge and down to the bottom of the box. `#modalContent` clips it to the box's lower corners, not the
  box, which would cut the ×'s focus ring too. The sentence is the dialog's `.dialog-body` (**Modals**), as far from the
  line as from the band. The action is a solid fill of that color, a `.warning` and an `.error` one too, which anywhere
  else are tints.
  The title and the × line up with the text. Cancel comes first and the action last, in the markup too, so Tab reaches them
  in that order, and the two share the width equally, but for a label that needs more than its half ("Delete all 2431
  permanently"): it stays on one line and takes the rest from Cancel. In a window too narrow for both the action goes
  under Cancel. The style guide opens a specimen that confirms nothing.
- It states the exact number the op takes, with no thousands separator, as the results' total has none, and in the
  singular for one ("1 asset leaves Triage. Nothing puts it back."). An op with a target names it (`BatchOp.Target`: the
  folder, album or Location) and is never rendered without one; the root folder, "/" in the tree, is "the root folder"
  there. With Exclusions it says how many stay as they are; the number it states is without them. Of picked assets it is
  how many are in the Trash, which can be fewer than are picked: one restored or purged since it was picked is left out,
  and a purge's dialog says how many are ("2 of the 3 you picked are no longer in the Trash."). A restore's only asks
  ("Restore 189 assets?"): nothing of the Exclusions, of those left out or of an asset whose content was imported again,
  which its message reports once it is done.
- The action's label says how many too (`BatchOp.allOf`): "Recycle all 1231", and "Recycle 1" for one. Where a move or a
  recycle leaves External assets, whose number the dialog is given as `external`, it does not take all the results hold
  and does not say so: "Recycle 1231". The message then ends with them, after the Exclusions: "The 3 in External folders stay
  as they are." (`BatchOp.externalStay`). The **Move to folder dialog** goes by the same.
- Over no asset it is one sentence that there is nothing to do, with no field and no action; with none of the picked
  assets in the Trash any more it says that. Either way it declares `data-app-dialog-search-again`, and so do the other
  three over nothing: the results on show still hold what the op was asked for, and without a new search every further
  one would say the same. `js/fragments/modal.js` runs it (`searchAgain`, **Search parameters**, the search on show)
  once the dialog has closed, whatever closed it, since results landing under an open dialog close it. It runs none
  where others have landed meanwhile or are on their way, nor where the Exclusions are all the results hold
  (`isAllExcluded`, **Selection**): they alone explain that nothing is left, so the results and the Exclusions stay. The
  page tells, not the server, which knows how many assets were excluded but not how many the results on show say there
  are. The server does tell where a move or a recycle found External assets and nothing to take, and then its dialog,
  either one of a move, declares no search: what the results show is there still, so they stay, with the Selection, its
  Exclusions and the scroll. It says why there is nothing: "There is nothing to recycle. The 3 in External folders stay as they
  are."
- It names no autofocus selector, so initial focus is the close control (**Modals**) and opening it, from a drop or a
  key as well, cannot press the action; the click of a drop's release comes before any answer, and the drag swallows it.
  It names no return-focus selector either: Cancel returns focus to the control that had it as the dialog was asked for,
  the button (a drag of a thumbnail focuses nothing, so none then).
- Its hidden fields are the search's filters, named as the search parameters are (`q`, `folderId`, …), the Exclusions'
  IDs separated by commas (`exceptIds`) when there are any, and for a move its folder (`targetId`: the filters' names
  are taken, and a removal's album or Location is a filter itself). The sort, grouping, layout and paging are no fields.
  A purge of a search has two more, a digest of the assets counted and when the latest recycle in the Trash ran
  (`confirmedDigest`, `recycledUpTo`): its submit takes those assets and none recycled since, or is refused, the dialog
  staying open (**An operation on a whole search** in `altitude/AGENTS.md`). The page reads neither. The form posts them
  as JSON (`hx-json-enc`) to the op's submit route (`BatchOp.submitUrl`). On picked assets the one field is `assetIds`,
  which the server writes with the IDs of those still in the Trash, the ones its number counts, and the form posts to
  the same route. The page never writes it (`dialogSubject` fills an empty field alone): a purge of the Selection
  instead could take an asset the dialog left out.
- The form declares `hx-sync="drop"`, so a submit made while one is out (a double click on the action, a held Enter) is
  dropped: queued, as htmx's default would have it, it would run the op a second time after a refusal. Its buttons are
  disabled meanwhile (`hx-disable`), Cancel too: an op has no time limit and no way to stop it, so a Cancel that only
  closed the dialog would look like one. The × and Escape still close it, and the op goes on.
- Its success event is `BATCH_OP_DONE_EVENT` (`Const.events.batchOpDone`) for every op. The dialog declares the detail's
  `op`, the op's API value (`Const.batchOps`), and `name`, what the folder, album or Location is called
  (`Api.Field.Batch.TARGET_NAME`), since the explorer may not show its row by then. The root folder has none: the name
  it is stored under is shown nowhere. A move's dialog declares its folder's ID too (`targetId`, `Api.Field.TARGET_ID`),
  the root folder's as any other's, which the page keeps as a Recent destination (**Move to folder dialog**). Its
  hydration adds the `search` the op is of (`dialogSubject`), which the page compares with the one on show once the op
  is done, or the picked `assetIds`: the Selection as the dialog opens, which is what it was asked for, with those the
  server left out. The IDs never come back from the server: a header cannot hold thousands. The submit's answer adds
  `taken`, how many assets the op took, `duplicates`, how many a restore left in the Trash, and `external`, how many
  External assets a move or a recycle left where they are (`App-Success-Detail`, **Modals**), all three for every op. A
  move's adds `name` as well, what its folder is called by then, which takes the place of the one declared.
- One listener of `js/listeners/assets.js` ends every op confirmed here, the sort too:
  - It reports the server's numbers, which can differ from the one the dialog stated, through `reportBatchOp`
    (`js/assets/asset-actions.js`), in the words of the same action on picked assets: one function words both, with
    "1231 assets", and "Asset" for one, wherever the server answers a number. A move names its folder ("the root folder"
    for that one, in both), a removal its album or Location. Duplicates left in the Trash make it a warning that says
    how many. None taken is a warning too ("No assets restored"): the assets can have gone between the dialog and the
    submit. A new op needs its words there.
  - After a purge or a restore of picked assets (`assetIds` in the detail) what follows is what follows any action on
    given IDs that takes them out of the view (`assetsLeftView`, **Nav refresh**): their cells leave the grid in place,
    they are unpicked, what was picked since stays, and every count reloads, with no search. The cell of one the dialog
    left out goes too, since that asset had left the Trash.
  - A restore of picked assets that left some in the Trash (`duplicates` above 0) says how many and not which, so no
    cell can go: the picked ones are unpicked and the search runs again, as after an op on the whole results. With
    anything selected since, on these results or on others, the grid and the Selection stay and the counts alone reload.
  - `wholeResultsTaken` is what follows an op on everything the results held. The Selection goes at once, as picked
    assets are unpicked once an action has taken them. The new results would clear it as they land, but until then "All
    1234 selected" would stand over the old cells, and a second op could be started from it. Of a move that took any
    asset it keeps the folder as a Recent destination too (`recordDestination`, `js/assets/asset-actions.js`).
  - The search runs again (`searchAgain`, **Search parameters**, the search on show) and every count reloads
    (`refreshCounts`, **Nav refresh**), reading no TODO row. No cell is taken off the grid: the op was of the search,
    not of the cells loaded, so the search shows what is left, which is what arrived in between, what stayed in the
    Trash, or nothing.
  - The dialog can be closed while the op runs, and the answer come late. What the user has selected since on other
    results (`searchParams.shows`) is then left as it is, and so is their grid, since a search would clear it: the
    counts alone reload, with every loaded cell's TODO row. With nothing selected there, or a search out, whose results
    clear it anyway, all of it follows.
- A refused or failed submit is the snackbar's, once, the dialog staying open to be submitted again (**Modals**) and the
  Selection as it was.
- What it says of the assets and the hidden fields that name them are `includes/batch_assets`: the sentence for one or
  for several, and that the Exclusions stay, which a restore leaves out (`saysExclusions`). A dialog of a Batch op over
  a whole search, or of a purge or a restore of picked assets, writes them through it. The rule the paragraph shares
  with the adds' dialogs is in `static/css/htmx/batch_confirm_dialog.css`; its size, and the breaking of a long name,
  are the confirmation's and the Move to folder dialog's alone.
- **The adds** are asked for by the same request and answered with `htmx/add_to_album_dialog` or
  `htmx/add_to_location_dialog` in their form over a search (**Albums**, **Locations**). `includes/added_assets` says it
  there: "All 120 assets of these results are added.", the Exclusions after it, and "There is nothing to add." alone,
  with no field and no action, over none. They differ from the rest: focus opens on the select, or on a new album's name
  when there is no album, never on the action; the target chosen is shown, offered even when it is a Triaged Location
  the search would leave out; the success event is each dialog's own (`assetsAddedToAlbum`, `assetsAddedToLocation`),
  not `batchOpDone`; and a field error answers the form again over the same search, with its count as it is by then.
  They declare `hx-sync="drop"` and `hx-disable` over a search alone. What an add leaves of the Selection is
  `unselectAdded`'s (`js/assets/asset-actions.js`), for both forms: an add over a search ends the all state it was made
  in, and nothing selected since; one of picked assets unpicks those and no other, as every action on given IDs does
  (**Selection**).
- **A move that names no folder** is asked for by the same request and answered with the **Move to folder dialog** in its
  form over a search, the next topic.

**Move to folder dialog** — `htmx/move_to_folder_dialog` (`#moveToFolder`, `static/css/htmx/move_to_folder_dialog.css`,
`js/fragments/move-to-folder.js`) is the dialog of the general modal a move's folder is chosen in, from the whole folder
tree or from the folders last moved into. The Move to menu's Folder opens it, for either form of the Selection
(`Const.events.batchMoveToFolderRequested`, whose listener in `js/listeners/assets.js` calls `startBatchOp`, **Batch
ops**). A drop on a folder never does, as it names the folder. No move is offered in the Trash, whose bar has no Move to
menu and whose page has no explorer to drop on: a restore is the way out, and the server refuses a move of a search of
the Trash (`BatchOp.actsIn`).

It has two forms, which submit to one route (`BatchOp.Move.submitUrl`) and name the folder `targetId`, since `folderId` is
a filter of the search:

| | Picked assets | After Select all |
|---|---|---|
| Asked for with | `requestPickedAssetsDialog`, a GET of `/htmx/folder/r/:repoId/dialogs/move-to-folder` | `requestBatchOpDialog` with no target, the request of every Batch op's dialog (**Batch op confirmation**) |
| Says of the assets | Nothing | How many move to the folder chosen, "All 12 assets of these results" where the move leaves no External asset among them, and that the Exclusions and those in External folders stay as they are (`includes/batch_assets`) |
| Hidden fields | `assetIds`, filled from the Selection as it opens (`dialogSubject`), the `view` it was opened in, and `triaged` where it lists the Triaged folders | The search's filters and the Exclusions |
| The action | "Move" | "Move all 1234", "Move 1" for one, or "Move 1234" where the move leaves an External asset |

From its top, under what it says of the assets, the dialog has the Recent destinations, the filter box with the New folder
button beside it, the folder tree, the Destination, which states the choice in words, and Cancel and the action.

- After Select all it is the move's confirmation. Over nothing it says "There is nothing to move." and has none of those
  parts, and the search runs again once it closes. Both forms follow the rules of the **Batch op confirmation**: each
  opens, and stays open, only while the page shows what it was asked for (`openWhileOnShow`); a submit made while one is
  out is dropped, the buttons disabled meanwhile; and a refused one is the snackbar's, the dialog staying open with its
  choice, but for a refused new folder, which answers the form again (below). The style guide opens a specimen that
  moves nothing.
- **The look** around it is the general modal's shared one, under the title bar of any dialog and 100 px from the window's
  top, at the width, the padding and the scrim of the confirmation, whose rules also draw the line under its title, its
  sentence and its two buttons on their band, the line, the band and Move in the accent. The box is never taller than the
  window has room for: the tree is the one part that gives way, from about eleven rows down to about three, so the
  buttons stay in sight. No length is kept for the rest of the dialog, which can be a line of chips or five. In a window
  too short for that too, everything but the buttons, its `.dialog-body` (**Modals**), scrolls under the title bar.
- **The focus** opens on the filter box, which chooses nothing. In a form answered again it opens on the field in error
  (below), and over nothing, where there is no field, on the × (**Modals**).
- **The tree** comes with the dialog, from `FolderService.getDestinationTree`: the explorer's folders but for the
  External folders, which nothing is moved into, in both forms and in one answered again. A new folder that is to have
  the name of an External folder at the top level is refused in words that say so, since the tree does not show it.
  The explorer's renderer is not used: it and `Folder` find a row by its ID (`#folder-<id>`), which the same folder
  has on the same page, so no ID of the dialog is one of the explorer's. The root folder is "/", first and always
  open, and every branch starts closed, whatever the results show or the explorer has open. The rows wear the
  explorer's classes, whose rules draw the icons and the branch button (**Folder tree expansion and viewed scope**);
  they have no count and no ⋯ menu, and none is marked as viewed. A level is indented by its nesting: the subfolders,
  and the row of a new folder, are padded by `--list-indent` in their parent's node, along a hairline from under its
  icon. The gap between two rows is padding of the lower one's node, so no hairline is broken. The tree has no box
  around it.
- **A folder is chosen by its name**, the label of a radio that is not drawn but covers the name, so the focus ring goes
  around it, inset, since the tree clips its rows. The label goes on to the row's end, so a press beside the name chooses
  it too, but the highlight, the tint under the pointer and the ring are of the name alone. That makes the choice native:
  the form submits the one chosen, the arrow keys go from one name on show to the next, a screen reader hears one choice of
  many, and the highlight is CSS off `:checked`, with no script. These labels reset the small caps of a dialog's
  (**Forms**).
- **The Recent destinations** (the glossary's) are a list of chips above the filter box, the latest first: of the
  folders this browser last moved assets into in the Library, those the dialog's tree has. The server knows nothing of
  them, so the template has no list. `js/fragments/recent-destinations-list.js` puts it there as the dialog is bound, in
  a form answered again too, and where it would be empty puts nothing.
  - A chip is the folder's label in the tree, copied with its radio, which submits the same ID in the same group. So the
    chips and the names of the tree are one choice, and one entry of the two lists together is chosen. What the script
    makes of it goes by the ID: the Destination, the success detail's path and the folder a new one goes in are the same
    for the chip and for the name.
  - A chip chosen is highlighted as a name is, in its own list alone. The tree does not move: no branch opens for the
    folder, nothing scrolls, and its row has no highlight.
  - It is worded by the folder's path as the Destination words it (`wordsOf`), "Trips › 2024 › Lisbon", or "The root
    folder", read off the tree, so a folder renamed or moved since is listed as it is now. The folders above are dimmed.
    A path wider than the dialog has those cut first, down to their first letter, and then the name; the chip's title
    has it whole.
  - `js/assets/recent-destinations.js` keeps them, under `Const.localStore.recentDestinations`: the IDs alone, for
    each Library apart, the latest first, none twice, five at most. Storage that is refused, or that holds something
    else, reads as none. A folder the tree does not have (deleted, or a Triaged folder where those are not listed) is
    not shown and stays among the five, until later moves push it out, since another opening's tree can have it. So
    the list can show fewer than are kept. An External folder's is never kept, as no move into one goes through. Which
    moves are kept is below, under **What follows**.
- **The keys reach every choice on show**, whatever is chosen. To the browser the chips and the names of the tree are
  one group of radios, and the keys between them are its own: the arrow keys go from the last chip to the root folder
  and back, and choose the one they go to. Tab stops at one choice alone, the one made. With none made it stops at the
  first it comes to: from the New folder button, which follows the filter box, at the root folder; backwards from the
  filter box at the last chip; from the × at the latest Recent destination; and backwards from Cancel at the tree's last
  name on show. The one that has had the
  focus is then the only one it stops at. Where a closed branch hides the one made, a browser can do the same, or stop
  at no choice. So Tab passes the chips by while the choice is in the tree, and the names of the tree while it is a
  chip. The script leads to them from where Tab always stops, the filter box and the button of every branch:
  - In the filter box ↓ goes to the first match on show, or to the tree's first name where there is none, and ↑ to the
    latest Recent destination; with none listed ↑ is the text's, as in any field.
  - On a branch's button ↓ goes to its own name, which follows it in the tree, and ↑ to the choice on show above it, a
    name or the row of a new folder.
  - The script focuses the choice without making it. Space then makes it, and so does Enter, which submits nothing: the
    browser would press the action for the folder chosen, which after Select all is the confirmation, while the focus is
    on another. On the choice that is made Enter is the browser's and presses the action, where that is enabled. A key
    still held does neither: the press can be the one that made the choice, or one on what gave the name the focus, as
    the × of a new folder's row does. All of it goes for a chip as for a name.
  - In the filter box Enter does nothing, as in a new folder's name (below). Escape closes the dialog, with text in the
    box too, which the browser's own × in the box clears.
- **A branch** opens one level by its icon, a button, and closes with every branch below it. There is no double-click.
  The subfolders of a closed one are `hidden`, which takes their radios and buttons out of the keys' reach. A folder
  stays chosen while a branch is closed over it.
- **The filter box** over the tree narrows it to what is typed, in the browser alone, and leaves the Recent destinations
  as they are. It has no name, so the form leaves it out, and a form answered again has it empty. Its `.box` is a
  `label`, so a click on the icon or the padding goes to the field. Which folders a text shows is `createFolderFilter`'s
  to say (`js/common/folder-filter.js`), and the tree is drawn by it in `js/fragments/folders-on-show.js`, which opens
  and closes the branches too.
  - A folder matches where its own name contains the text, both under the name fold (`partialMatchKey`): case and
    Unicode form do not count, an accent does. The matches are on show with the folders above them, which are opened. A
    match is not opened for being one. The root folder is always there and never a match. Blanks alone are nothing
    typed.
  - The folder chosen in the tree, and the one a new folder is to go in, are kept on show with those above them whatever
    is typed: they are what the move acts on. One kept stays until the text changes, also once another is chosen. The
    folder of a chip chosen is not kept: the chip is on show, and the row would say nothing of the choice. Choosing a
    folder redraws nothing, so no row moves from under the pointer.
  - A branch opens and closes by its icon as ever. A match, a kept folder and any folder inside one open to all they
    hold, and one that is only above a match to what the filter shows, so no branch opens onto nothing. The next change
    of the text draws the tree anew, whatever was opened or closed: a branch left closed could hide what is typed for,
    and one left open would push the matches apart.
  - The New folder button works as without a filter: it puts the row in the folder chosen and opens the branches that
    are closed on the way to it, as the user would. Where the filter has left that folder out, as it can a chip's, the
    folder is on show again with those above it, and is kept from then on.
  - Cleared, the tree is as the dialog opens with it: every branch closed but those down to the row of a new folder. The
    folder chosen stays chosen, in its closed branch.
  - The part of a name that matches is a `mark`, in the accent. A folder that is above one on show and no match itself
    is dimmed (`.above`), unless it is the one chosen. "No folders match" ends the tree where none does, after what is
    kept. Each change of the text scrolls the tree to its top, or as far down as its first match takes.
  - A screen reader is told how many folders match ("3 folders match") once typing has paused for a second
    (`announcePolitely`, **Snackbar**): not at each letter, nor once the box is cleared or the dialog has closed.
  - The tree is as tall as the list each change leaves, up to the height it scrolls at. The dialog hangs from its top, so
    the box stays in place under what is typed, and only what is below the tree moves.
  - The tree has a row for every folder it lists, thousands in a large Library. So the names are folded once, as the
    dialog opens, a name marked already is changed in place (`writeName`), and the focus plugin is patched so that a Tab
    does not go through the whole tree for each of its radios (`js/lib/README.md`).
- **A new folder** is made by the move, in one transaction: closing the dialog makes none, and nothing moves where it is
  refused. Its row is the concern of `js/fragments/new-folder-row.js`.
  - The New folder button puts the row first in the chosen folder, or in the root folder while none is chosen, opens
    every branch down to it and puts the focus in its name. With a chip chosen the row goes into the tree too, in the
    chip's folder. The row is a copy of the one the form's `<template>` holds, which is no part of the form. It follows
    the row of its parent and is outside its subfolders, so a folder with none can have it, and it stays on show while
    that folder's branch is closed, and while the tree is filtered.
  - There is one row at most, since a move makes one folder at most. Pressed again, the button moves the row, with the
    name typed so far, to the folder chosen by then.
  - The row is one more choice of the tree, made as the row comes: its radio, under the icon, submits the parent's ID.
    Another folder chosen, by its name or by a chip, leaves the row in place with its name, and no folder is then made.
    The name is a field of the form only while its row is the choice (`submitNameIfChosen`): a form with that field asks
    for a new folder, in the one it names as `targetId`. Typing in the name chooses the row again.
  - The × takes the row away. Where the row was the choice its parent is then, by its name in the tree, and the focus
    goes to that name either way.
  - Enter in the name does nothing: it would press the action, which after Select all is the confirmation.
  - A refused name answers the form again: the server renders the row with the name, trimmed, and the reason under
    it, chosen, every branch down to it open and the focus in it. The focus brings the field into view in the tree and
    not what is under it, so the script scrolls to the reason (`showRow`), as it does to a row just put there. Typing
    takes the reason away, and so does moving the row to another folder.
  - A parent that is gone by then, deleted since the tree was read, leaves no row to show: the reason is under the
    Destination until something is chosen, no folder is chosen, the focus is on the tree's first name, and the name
    typed is lost.
- **The Destination** states what is chosen by its path, "Trips › 2024 › Lisbon", or "The root folder"; a new folder
  ends the path of its parent. While nothing is chosen it reads "Choose a folder", and while a new folder's name is
  empty or blank "Name the new folder": in both the action is disabled. htmx enables every button as a submit ends, so
  the script sets the action again then, by the choice there is. The Destination is there because the highlight can be
  scrolled out of sight or closed into a branch: after Select all "Move all 1234" would then confirm a number and no
  place. The script writes it as the choice changes, and the template the same markup in a form answered again. It is an
  `output`, so a screen reader hears it change.
- **Triaged folders** are listed where the explorer lists them, in Triage and in Browse while triaged items are shown:
  for picked assets the request carries `context.triagedVals()`, and over a search it is whether the search reaches a
  triaged asset (`WholeSearch.reachesTriaged`). They look like any other folder, in the tree and among the Recent
  destinations: the accent the explorer marks one with is the chosen folder's alone here, so that the choice stands out.
  They keep the explorer's words, ", Triaged folder" for a screen reader and " (triage)" after the name in Browse, so in
  Triage nothing that shows tells one. A new folder made in Triage is one. For that the request for picked assets carries
  `context.viewVals()` too, which the form sends back as its hidden `view`; over a search it is the search's own.
- **Its success event** is its own, `ASSETS_MOVED_TO_FOLDER_EVENT` (`Const.events.assetsMovedToFolder`). The script
  writes the detail as the choice changes: what the dialog is of, the picked `assetIds` or the `search`
  (`dialogSubject`), and `folderPath`, the IDs of the folders from the root folder's down to the one chosen. It reads
  the path off the dialog's own tree, since the explorer's is not rendered while another of its tabs is open. The
  submit's answer adds `taken`, `duplicates` and `external`, as any op's does, and `name`, what the folder is called,
  which the root folder has none of. A new folder has no ID before the move, so its path ends at its parent. The answer
  gives the ID in `newFolder`, beside its name in `adoptedNames` where it was a Triaged folder, and the event's listener
  (`js/listeners/assets.js`) puts it at the end of the path before anything reads that: the path of any move ends in the
  folder the assets are in.
- **What follows** is the listener's, by what moved, and then for a folder the move made:
  - The folder is kept as a Recent destination where the move took any asset (`recordDestination`,
    `js/assets/asset-actions.js`). It is the one at the path's end, so a folder the move made or adopted, not its
    parent, and the root folder as any other. So is the folder of any move made by a drop in this browser: of picked
    assets, which have the same function to follow them up (`assetsMoved`), and of everything the results hold, whose
    confirmation names it in its detail (**Batch op confirmation**). Nothing is kept as a folder is chosen, nor of a
    move that is refused or finds nothing to move; a move whose dialog was closed meanwhile is kept as it ends.
  - Picked assets: `assetsMoved` (`js/assets/asset-actions.js`), the function that follows up a drop too (**Nav
    refresh**). It decides whether the cells leave the grid, not the dialog, which can close, and other results land,
    before the move is done: the dialog says where the assets went, and they leave results of a folder that is not on
    that path. The message has the server's number. An asset recycled since it was picked stays in the Trash and is not
    counted; the answer does not name it, so it is unpicked and its cell goes where theirs do. Nor does it name the
    External assets it left, so the listener tells them by their cells and follows up the others (**Nav refresh**). A new
    folder for External assets alone is refused, and the dialog stays open.
  - Over a search: what follows any op on it, the move's words (`reportBatchOp`) and `wholeResultsTaken` (**Batch op
    confirmation**).
  - A folder the move made is then announced as the explorer's Add folder announces one, by `folderAdded` (**Event
    Flow**), so the tree lists it and opens down to it. It comes last because every move refreshes the folder counts
    (`refreshCounts`): that refresh stands down for the reload of the tree the announcement starts, and the tree is
    rendered once.
  - There is one message, the move's, which names the folder. Only an adopted one has a second, once the tree has
    reloaded: `Triaged folder "Trips" already existed and is now in Browse` (**Explorer action dialogs**). Both show
    under another explorer tab too, where no tree is reloaded.

**Sort dialog** — The sort of everything a search of Triage matches (the glossary's **Sort**; the routes: **Sorting a
whole search** in `altitude/AGENTS.md`) is confirmed by the **Batch op confirmation**, whose words for it are below.
Triage's button (**Results title**) asks for it with nothing selected and after Select all; picked assets take no dialog.

- It says how many assets leave Triage and that nothing puts them back ("120 assets leave Triage. Nothing puts them
  back."). The action is "Move all 120 out of Triage" ("Move 1 out of Triage" for one), after Cancel. Its number is
  without the Exclusions: the button's "Move all 120 but 3 out of Triage" opens a dialog of 117.
- After a sort no control stands for the button that asked, which has left with the results.
- `js/listeners/triage.js` asks for it as any Batch op's is asked for (`requestBatchOpDialog`), so the dialog counts
  what the button's label names. Asked for with nothing selected, it is held to that as any other is to its Selection:
  it does not open, or closes, once an asset is picked or everything is selected.
- A refusal of that request opens nothing and is reported as any failed open is (**Modals**): a description's 409 as a
  warning in the server's words, which the button never asks for, being hidden over a description with no asset picked;
  anything else (a count past the read time limit) as an error.
- What follows is every confirmed op's: the message in picked assets' words ("Moved 12 assets out of Triage"), the
  search run again and the counts (**Batch op confirmation**). Narrowed results that hold nothing then show the empty
  state, whose link now finds the moved assets in Browse (**Results title**); the whole of Triage keeps its row, the
  summary reloaded, without the button. On the map the search run again keeps a map area, so an open crowded-pin panel
  opens again over it.

**Map view** — `layout` (`grid` | `map`) is a search parameter (**Search parameters**), set by `#layoutToggle`. A search
with a description is laid out only on the grid, so its toggle has no Map segment. In map layout the server disables
the Group choice menu (`data-choice-menu-disabled`) and renders `htmx/map_view` in place of `#assets`. `#map`'s
`isolation: isolate` keeps Leaflet's panes under the modals. While the results carry a `bbox`, the `#bboxScope` "Map
area ×" chip clears it, in either layout.

`js/map/map-view.js` hydrates `#map`. Only one map exists at a time: the results hydrator calls `disposeMapView()` for
every main results fragment (not for the panel's). The browser never receives a result set. Each settled move requests
`/api/map/r/:repoId/cells` with the store's query string plus `viewport` (in the server's form) and `zoom`, and a
response older than the latest request is dropped. Supercluster merges the cells again on screen. Pins are drawn in the
world copy nearest the map's center, so a view across the antimeridian shows both sides. A **crowded pin** (a cluster,
or a cell of several points) flies in while zooming can still split it. Otherwise it opens the panel for the union of
its cells' extents, which uses the server's cell rule (**Map** in `altitude/AGENTS.md`). Tiles that fail to load leave a
blank canvas with the pins, and no notice.

**Crowded-pin panel** — `openMapPanel({ bbox })` (`js/map/map-panel.js`) shows `#mapPanel` and runs `runSearch` with
`params: { bbox }`, a transient plain grid (`layout: "grid"`, no grouping) and `#mapPanelContent` as the target, with the
panel as `source`. `bbox` is a real store parameter, so the panel's grid is an ordinary search: infinite scroll, the page
window, selection, the detail modal and drag all work in it unchanged. The URL is bookmarkable, because the map hydrator
reopens the panel for the fragment's `data-results-bbox`. The map ignores `bbox` (**Map** in `altitude/AGENTS.md`), so
the map behind the panel keeps plotting the whole search.

- `js/fragments/search-results.js` hydrates a fragment inside `#mapPanel` as the panel's grid. It clears the Selection,
  as any results do, writes the panel's count and leaves the displayed map, the total store, the search it counts
  (`shownParams()`), the viewed scope and box selection alone.
- The panel's continuations stay a plain grid (**Infinite scroll + lazy load**).
- The server's `HX-Replace-Url` for a panel request says `layout=grid`. `js/listeners/map.js` puts `layout=map` back
  in `htmx:before:history:update` for requests issued from the panel.
- The panel's ×, Escape and the chip clear `bbox` through the funnel, which re-renders the map without a panel. "Show
  only these in the grid" keeps the area, so the grid opens scoped to it, with the chip to clear it.

`js/map/map-state.js` keeps the center and zoom in `sessionStorage`, keyed by a scope fingerprint (`SCOPE_PARAMS`: what
is plotted, not the sort, layout, grouping, paging or `bbox`). So a re-render, a panel, a trip to the grid or a reload
keeps the view, while a new scope, tab or window fits the server's bounds. Moves are written to storage only once they
pause, or on `pagehide`, because Leaflet reports every frame of a resize as a move. The module also holds the displayed
map's live view, where the pin editor opens.

**Explorer action dialogs** — The folder, album, Location and category forms are `data-app-fragment="modal"` popover
dialogs (Add location uses the general modal host). Add and Rename submit with Return, with `hx-target="this"`,
`hx-swap="none"` and `hx-json-enc`, so a validation response replaces the form with the submitted values and errors.
Each dialog holds one unlabelled field, since the title names it, with an `aria-label` (and a placeholder on Add's and
Rename's input). Only Add folder can have more (below).

- Initial focus: the name field (selected for Rename; in a refused Add folder the first refused one), or the category
  select for Move. Delete leaves focus on the close control (never a destructive action, **Modals**).
- Return focus (`data-app-dialog-return-focus`): Rename and Move return to the row's ⋯ button. Delete names a
  control that survives the mutation (the parent folder's ⋯, or the list's Add button). Add returns to its opener; for
  a menu action the modal owner remembers the visible ⋯ trigger. A validation re-hydration keeps the original return
  control and leaves the popover where it is. Dismissal follows the popover's rules (**Modals**).
- **Add folder** (`htmx/add_folder_dialog`, `static/css/htmx/add_folder_dialog.css`) adds up to five folders to one
  parent, all or none (`FolderForm` in `altitude/AGENTS.md`). It opens with one field and, under it, the link "Add
  multiple" (`.link-button`, **Control states**).
  - The link gives way to four more fields and the Add folders button, at once and for good. The `addFolderDialog`
    component (`js/alpine/components/add-folder-dialog.js`) keeps what was typed, puts the focus in the first empty
    field and makes the title "Add folders" (the `modal` store's). The fields and the button wait in `x-if` templates,
    so a form of one field sends one name.
  - The browser submits a form that has no button on Return while it has one text field alone. So the one field needs no
    button, and several come with one, which also has Return submit from any of them.
  - The link's press never submits the form it changes. A dialog above its row grows upward, so the button lands where the
    link was. A double click's later click submits nothing there, by the rule of every dialog (`isStrayPress`, **Modals**),
    and its `mousedown` is cancelled (the component's `keepFieldFocus`), so the field that took the focus keeps it. The
    repeats of a held Enter are dropped in every dialog too, also of one held since the menu action that opened it. A click
    or a Return of its own works at once.
  - While an add is out, the link and the button are disabled (`hx-disable`): the answer to a refused form is a new form, and
    fields the link brought meanwhile would go with what was typed in them. Return sends nothing then (`hx-sync="drop"`). In
    the form of one field no disabled button stops it, and htmx would queue it and send it once the add had failed.
  - The server answers a form that was sent with the additional fields, filled or not, with all of them outside a
    template, no link and the title "Add folders". Every refused name has its reason under its own field.
  - Its look is its own and is in the style guide (**Menus & dialogs** there): the compact fields, the additional ones
    that recede while empty, and a refused field without the fill of a field in error (**Forms**). Filled or empty is
    `:placeholder-shown`, with no script, so every field keeps a placeholder. The fields' numbers are a CSS counter with
    an empty alternative text, as each field's `aria-label` has its number ("Folder name 2").
- A folder's Delete (`htmx/delete_folder_dialog`) warns when Watch folders sort files into the folder or one below it.
  They pause until the folder is restored or an Admin gives them another destination (**Import page**).
- The three Add dialogs (folder, Location, category) know the view they were opened in. Their triggers send the page's
  view with the dialog request (`context.viewVals()`, among the trigger's `hx-vals`; nothing on a page with no view),
  and the form carries it back as a hidden `view` field (`includes/view_field`), which a validation replacement keeps.
  Only Triage's view makes what is added triaged; the server reads any other value, or none, as Browse (**Triaged
  folders and Locations** in `altitude/AGENTS.md`). The **Move to folder dialog** of picked assets carries the view the
  same way, since it can make a folder; over a whole search the search says it.
- The dialogs that offer a list of Categories, Locations or folders (Add location, Move to category, Add to location,
  the **Move to folder dialog**) send `context.triagedVals()` with the dialog request: `triaged=true` in Triage and with
  "Show triaged items" on, nothing otherwise, the People list's rule. The server then offers the triaged ones too and
  the form carries a hidden `triaged` field back (`includes/triaged_field`), which a validation replacement keeps. A
  form over a whole search, Add to location's or Move to folder's, has no such field: the search it carries says the
  same. The switch flips after a trigger is built, so a trigger's `hx-vals` cannot hold it: `buildModalTriggerCtrl` and
  a context menu action take `liveVals`, a function read as htmx configures the request (`htmx:config:request`), and Add
  to location and Move to folder pass the values to `htmx.ajax`. The explorer's own folder tree and Location list
  fetches send it too, so both list them exactly where these dialogs offer them (**Folder asset counts**,
  **Locations**).
- An add in Browse under a name a Triaged folder, or a Triaged Location of the same kind, holds adds nothing: that row
  enters Browse, adopted (the glossary's **Triaged folder**). It is a success like any add, so the list reloads and
  shows the row. The server's success detail says it on every add: `adoptedNames` for folders, as several can be added
  at once, and `adopted` and `name` for a Location or a Category, each name the row's own. The `folderAdded`,
  `locationAdded` and `categoryAdded` listeners say an adoption in the snackbar: `Triaged folder "Trips" already existed
  and is now in Browse`, or for several, in one message, `Triaged folders "Trips" and "Work" already existed and are now
  in Browse`; the first for `Triaged Category` too, and for `Triaged Location` followed by `It kept its pin and
  Category.` or `It kept its pin and stays at the top level.`, since the pin and the Category the form asked for were
  dropped. A move that asked for a new folder by such a name says the first too, after its own message.
  The refusals that name a Triaged holder (an add in Triage, a rename, another kind's name) are the server's words in
  the form's name error, the Move to folder form's included, and a folder move's 409 in the warning snackbar.

**New library dialog** — `htmx/new_library_dialog` is the Library menu's "New library…" action, for an Admin or an
account with the Create Libraries flag, opened in the popover host below the nav's Browse trigger. It is a one-field
`modal` fragment like the explorer's Add dialogs, posting JSON to the create route. The route, why the field sets no
`minlength` or `maxlength` (every error is the server's), and the `HX-Redirect` a created Library answers are under
**Libraries** in `altitude/AGENTS.md`. `postUrl` is the create route everywhere except the style guide's sample
(**Style guide**).

**Inline dialogs** — View settings is the only user of `js/fragments/inline-dialog.js`, which only places focus. The
context menu component owns placement and dismissal (**Context menus**). The left column is the grid metadata switches
(`js/alpine/components/view-settings.js`), led in Triage alone by "Triage To-dos", the TODO row's, which is on until
turned off (**TODO row**). The right column, "Show triaged items", is the `triaged` search parameter
(where it shows and how it is remembered: **Search parameters**); it is not rendered for a Guest, and a flip runs
`runSearch`. `#viewSettingsActions` is `hx-preserve`, so the results swap moves the control and its open panel into the
new fragment (how a move keeps a popover open: **Nav refresh**), and `ensureViewSettingsControl` builds nothing. The
dialog has no operation lifecycle.

**Forms** — The FORMS section of `core.css` gives every text-like field (inputs, textareas, selects) one field style on
every page except the setup screen. On focus, the field shows the accent edge and ring instead of the focus ring
(**Themes**).

- The selector is inside `:where()`, so any page's own rule outranks it. Checkboxes, radios, ranges, hidden and submit
  inputs are excluded, and so is every field in the nav (`:not(nav *)`). The advanced search panel's fields are `.box`es
  that wear the style around an icon, chips and a bare input (**Advanced search panel**), and so is the filter box of
  the **Move to folder dialog**, by the same rules.
- The field and error rules exclude `body.setup`, so `htmx/setup_form.css` alone styles the setup form.
- A field keeps the width its page gives it, except in a popover dialog (**Modals**).
- A field in error carries the `error` class, which gives it the error fill and edge, and its message is a `div.error`
  under the field. A field of the Add folder dialog has the edge alone (**Explorer action dialogs**). An error with a
  way out puts an `.action-button.small` after the message, as the person name editor's merge offer does.
- A label in either dialog host or on the login form is small caps (`:is(#popoverContent, #modalContent, #loginForm)
  label`), but four of the **Move to folder dialog**, which reset that: a folder's name and a new one's icon, in its
  tree, a Recent destination, and its filter box. The labels that head its Recent destinations and its Destination are
  small caps as any. A one-field dialog whose title names the field shows no label, and its field carries an
  `aria-label`.
- The placeholder of a new folder's name in that tree is `--theme-neutral-3`, as the filter box's is: the browser's own gray
  is too faint on a field in the light theme.
- A select is a customizable select (`appearance: base-select` behind `@supports`), with the native select as the
  fallback. The toolbar's Group and Sort are choice menus, not selects (**Context menus**).
- A setting that applies as it is flipped is a `.switch` (SWITCH section): a `button[role="switch"]` before its
  `<label for>`. A button is labelable, so a click on the label flips it with no script, and Alpine keeps
  `aria-checked` in step. The exception is the Change combobox's "This face only" switch: focus must stay in the
  combobox's input, so `mousedown` is prevented on the switch and its label, and the label's click is prevented too and
  calls `toggleFaceOnly` (**Detail panel**).

**Snackbar** — Always use `showSuccessSnackBar` / `showWarningSnackBar` / `showErrorSnackBar` from
`js/common/snackbar.js`. Messages render as plain text (`x-text`). Pass raw text, including user-supplied names and
server errors, with no HTML markup or pre-escaping. The module comment covers the stacks, timers and de-duplication.

- Each stack is a `popover="manual"` element in the top layer: above the modal hosts and the map, and above a popover
  dialog or menu opened before it. `raiseSnackbarStacks()` re-raises the stacks above a fullscreen element. A click on a
  message while the popover dialog is open is an outside click, so it light-dismisses the dialog.
- Screen readers hear messages through hidden live regions (`data-app-snackbar-announcer`), never through the stacks.
  Each place holds a `role="status"` and a `role="alert"` region as siblings, never nested. `x-trap.inert` hides
  everything outside the active trapped `.modal-box`, so each trapped host holds its own pair. `modal.js` names that
  host (`getActiveTrapContainer`, `isInModalHost`). `announcePolitely` writes into the polite region alone, for a
  message that shows no snackbar: what Select all selected (**Selection**), and how many folders match what is typed in
  the **Move to folder dialog**.
- The fade-out length is read from `--snackbar-exit-duration`. Removal uses a timer, not `transitionend`.

**Infinite scroll + lazy load** — Three modules under `js/search-results/` cooperate, and their module comments hold the
mechanics: `infinite-scroll.js`, `page-window.js` and `lazy-images.js`, bound by the results hydrator in that order.

- The last `.cell` by position gets `last-cell` and the cursor in `data-app-search-after` (by position, because a
  Location page can hold its last asset in an earlier cell too). It is observed only while nothing follows it in the
  grid. `loadNextPage(lastCellEl)` keeps the request in flight per cell (`pendingCursorOf`), so the detail modal,
  stepping past the last loaded cell, shares it.
- The cursor lives on that one element, so it is handed on whenever the element leaves (`continueFrom`, then watched
  as a last cell is), always to what is then the grid's last element (`cursorHeirOf` in `cells.js`): a cell, or the
  header of a group whose loaded cells all left while it has more beyond them, so the next page lands under that
  header. A dropped page hands it so, and so does a removed cell (`removeAssetsFromGrid`, the one place an asset's cells
  leave on a user action: a recycle, a sort out of Triage, a move, a restore, Curation's recycling; `keepingCursor`,
  `cursorHolderOf`). `loadNextPage` finds a
  header holding it right after the cell it is given, so the detail modal steps on. A page spacer left last needs
  none, its reload bringing its own; a grid left empty with pages still to load is searched again, and so are results
  whose last match left (an uncapped `resultsTotal` brought to zero), so the server renders what a search that finds
  nothing shows, the empty state among it, in place of a title, toolbar and Triage row about assets no
  longer there. An element
  removed while the page after it is in flight holds the cursor too: the page lands after it, so with it gone the
  page is lost, and the cursor that page was asked with goes to the grid's last element once the request settles
  (`continueWhenSettled`), unless a cursor or a request is in the grid by then. The loading element is the grid's
  last (`loadingElOf`): one followed by anything has its page in already.
- An appended page shows no asset twice: a cell it brings whose ID the grid already holds is dropped as it lands
  (`dropRepeatedCells`, on the settle of a page `loadNextPage` asked for, before its last cell is observed), so the
  asset keeps the cell it had. Keyset pages repeat one when the order moved under the cursor: a Sequence's first capture
  moved by a sort out of triage, a merge or an Undo (**Group by Sequence** in `altitude/AGENTS.md`), or a Pick Curation
  cleared now matching under No sequence. The footer total and the headers' counts are the server's counts of matches,
  which a repeat leaves as they are. The page's last cell can be one, so the cursor goes on (`keepingCursor`), and a
  header the page brought with no cell left under it goes, unless it is the grid's last element holding the cursor for
  the rest of its group. A reloaded spacer's page is not deduplicated: it may overlap the page below, as the window
  allows. The page window's records skip the dropped nodes (`connectedElements`).
- A page's cells are painted as they land, appended or reloaded into a spacer, on the same settle: selected, excluded or
  neither, as the `selectedAssets` store holds them (`paintCells`, **Selection**). So a picked or excluded cell whose
  page was folded or dropped comes back as it was, and after Select all every arriving cell is selected. Only the
  arriving cells are painted, once the repeated ones are gone.
- A continuation sends its fragment's `data-results-layout`, `data-results-group-by` and `data-results-group-direction`
  as transient parameters, so the crowded-pin panel's grid stays a plain grid while the store says map.
- A rejected page shows in the snackbar like any failed request (`js/listeners/htmx-requests.js`). This matters here
  because no visible control is behind the request.
- Only a first page's thumbnails (`isContinuousScroll` false in `htmx/result_cell`) carry `src` as well as `data-src`,
  so the first viewport paints before any script runs. Lazy images release an image more than a viewport away. Coming
  back is a cache hit, because the content route sends `immutable` caching for a Preview, by the URL that the page built.
- The page window folds the top page into a `.page-spacer` past `MAX_LOADED_CELLS`, reloads a spacer as a continuation,
  and drops the bottom page. Its scroll pane is `#mapPanelContent` for the panel's grid, else `#content`.
  `page-window.js` imports `infinite-scroll.js`, never the reverse (eslint forbids import cycles). A scrollbar jump can
  leave spacers between loaded pages, and since cursors are keyset positions a reloaded page can overlap the one below;
  both are allowed. `pagesOf`, `foldPagesIfNeeded` and `isSpacer` are exported for tooling. Cells change height outside
  its own folds too (a TODO row read again, **TODO row**; a folder path come or gone, **Folder path row**), and with
  `overflow-anchor: none` on `#assets` the content on screen would move: `keepingGridViewport(assetsElement, change)`
  notes the first cell on screen, makes the change and scrolls by however far that cell moved, with an anchor of its
  own, so a page's swap under way keeps its.
- A spacer is not a `.cell` or `.result-group` and has no `data-asset-id`, `img` or `.metadata`, so selection, drag,
  lazy loading and metadata visibility never see it. The detail modal's walk reloads it (**Detail navigation**).

**Results title** — The glossary's Results title: one block every scope renders the same way, `includes/results_title`
around `includes/results_title_inner` (the kind's icon, the title, the way back, then a subtitle or a filtered search's
filters; `static/css/includes/results_title.css`). The total stays in the toolbar. `includes/search_results` renders the
filtered search's title when `filters` is set, otherwise the first of person, folder, album, Location, subset and text;
the store's scope rules keep these exclusive except for the advanced search panel, which combines them. The scopes:
- a **person** through `htmx/person`: `#person` is the block itself, the face merge's drop zone (`js/dragdrop/people.js`)
  and the swap target of Hide / Show / Discard, which answer with `htmx/person_inner`. Their `data-app-success-event`
  (`PEOPLE_CHANGED_EVENT`, `PERSON_MARKED_AS_BAD_MATCH_EVENT`) lets the People tab update. Which link shows depends on the
  person's face count, so a Face correction or a rename from a People cell re-reads the inside (`reloadPersonTitle`,
  `js/search-results/person-title.js`, `GET /htmx/people/r/:repoId/p/:personId/title`; a no-op unless `#person` shows that
  person). `#personName` hosts the inline name editor; only its error row wraps
- a **folder** as its breadcrumb (`.crumbs` of `core.css`): each ancestor short of the root is a search trigger for its
  folder (routed in Triage and the trash like any trigger, **Search parameters**), then the folder as `.leaf`. The path
  wraps instead of truncating. Built from `FolderService.getAncestors` plus the folder; the root folder renders no block.
  A folder of an External folder, at any depth, has that one's icon: the eye, slashed while it is unavailable, and
  "External folder:" or "External folder, unavailable:" spoken before the path (`includes/scope_icon`). So have the folder's
  chip of a filtered search and the empty state's icon. The server renders it by the status of the External folder
  (`folderStatus`), and the icon then follows each tree that the page reads, as the cells do (`writeScopeEyes`,
  `js/search-results/folder-paths.js`)
- an **album** (subtitle "Created *day*"), a **Location** (subtitle its category, if any)
- a **Triage subset**, titled by its to-do's name (`TriageSubset.label`) under its to-do's glyph, slashed
  (`TriageSubset.glyph(slashed = true)`, which the TODO row's badges share plain): "No folder"
  (`fa-folder slashed`), "No Location" (`fa-map-marker-alt slashed`), "Unknown people" (`fa-user-secret`: Font Awesome 5
  Free has no person with a question mark) or "No Date Taken" (`fa-calendar-times`). The free set has no slashed folder or
  marker, so `.slashed::after` lays `fa-slash`'s glyph over the plain one, in the title and the empty state alike
- the **Search text**, subtitle "in this library", or "in Triage" in the Triage view
- a **filtered search** (glossary; `SearchResultsController.isFiltered`, the root folder counting as no folder) as "Search
  results" over `includes/search_filter_chips`: the panel's chips (**Advanced search panel**) in its field order, then
  Edit. Names come from `SearchService.filterNames`, so an ID that names nothing in the Library has no chip and
  matches nothing. A date chip's label is `DateRange.label`, the server's copy of `rangeLabel`
  (`js/alpine/components/date-range.js`); both use fixed English month abbreviations and must agree.
  - The chips are the state. Each is `data-app-filter` with its parameters as `data-app-filter-<param>` literals; its
    × removes the chip at once and searches by what the remaining chips name, keeping the people match
    (`js/search-results/filtered-title.js`, through the panel's `searchByFilters`, in the search's view with its triage
    filter). So a second × before the first search answers drops both, an ID with no chip goes with the first removal,
    and a lone remaining scope chip (text, folder, person, Location) turns it into that scope's search and title. While
    a description remains, the search stays filtered, down to its chip alone. Removing the description leaves the other
    filters' search with the sort, grouping and layout the store kept (**Search parameters**), or the whole view when it
    was the only chip, the triage filter back to the remembered choice.
  - Edit (`data-app-edit-filters`) opens the panel on the search in force (`openSearchPanel()`).
  - A description that found nothing (`foundNothing`) is said after Edit: "Nothing within these filters looks like that."
    when another filter has a chip (`SearchFilters.narrowsDescription`), else "Nothing in this Library…" or, in Triage,
    "Nothing in Triage…" (`inTriage`). A search with no description says nothing of an empty result.
  - No `#person` block, so a chip shows a Person's name and cover as the search found them: renaming a Person with a chip
    re-runs the search (`searchAgainForPersonChip` on `personNameEdited`; after a Face correction named them, on closing
    Asset detail, **Detail panel**)

The way back is the `.clear-scope` ×: a search trigger with an empty `personId`, which the store's scope rules widen to
clearing every place, the panel's filters, the map area and the Search text, keeping view, sort, grouping and layout. An
empty value names nothing, so `routeOf` (`search-triggers.js`) searches it in Triage too, back to all of Triage.

The block, the toolbar (`#searchControl`) and, in Triage, Triage's row (`#triageRow`, below) stick at the top of
`#content`, one under the other: the block and the toolbar at `z-index: 2`, the row at 1, so it is under the toolbar and
above the grid, whose group headers keep their own `z-index` inside `#assets`, an isolation root. Their heights vary (the
path wraps, the name editor swaps in, the toolbar wraps, the row's text wraps, the row itself wraps in a narrow pane, and
its summary and buttons arrive after it and come and go), so `js/search-results/sticky-offsets.js` writes them on the
fragment through one `ResizeObserver`. The results
hydrator binds it again for every main fragment, which is when a row comes or goes:

- `--results-title-height`: the title's height, the toolbar's `top`, 0 without a title
- `--results-toolbar-bottom`: the title and the toolbar together, the row's `top`
- `--results-sticky-height`: all that sticks, the group headers' `top`. With no row (Browse, the trash, the Triage empty
  state) it is the toolbar's bottom. The row's height counts rounded down, since its lines of text give it a fraction of
  a pixel: a header then reaches under the row, which paints over it, and never stands clear of it with the grid showing
  between them.

All three paint the pane's background (`--view-tint` over `--theme-neutral-2`) and use padding, not margin, so the grid
never shows through. The row's line still stops at its side padding: the row's own top border is transparent, keeping the
line's height, and `#triageRow::before` draws the line over it between the paddings. In map layout nothing scrolls, so
the row sits where it did.

The toolbar is the lead (the total, Select all, then **Batch ops**), the controls (a search with a description has no
Map segment and offers "Similarity" first, **Context menus**) and the trail (the trash's Purge, `htmx/trashbin_header`);
the layout is in `static/css/includes/search_results.css`. The crowded-pin panel hides the title, the toolbar and
`#triageRow` (`static/css/htmx/map_view.css`): its map area would make the row the Triage-only notice, which the results
behind the panel already answer for. The server cannot tell the panel's request from a grid's with a map area, so the
hidden row holds a second `#sortOutOfTriage`, as it holds a second notice; nothing looks the button up by its ID (its
click is its own component's), and a selection made in the panel is moved by the button of the row behind it. With no
asset picked that button offers the whole search behind the panel, not the panel's map area (**Sort dialog**).

"Select all" (`#selectAll`, a small action button) follows the count, or the "Map area" chip after it, on the grid and
on the map, where it means the whole search the total counts and never an open crowded-pin panel's area. It is rendered
where the account holds a Batch op the view offers on everything (`RequestContext.selectsAllIn(view)`, **Controls follow
Permissions**), and not over a description, whose likeness ranking is acted on as picked assets alone.

- It shows while `canSelectAll` (**Selection**). Hidden, it keeps its place (`.invisible`, `visibility: hidden`, never
  `x-show`): the Batch ops after it, and their copy in the footer, which is anchored to them, would otherwise jump each
  time it came or went.
- The lead is at least as wide as its content up to the toolbar's width (`min-width: fit-content`), so the controls wrap
  first. A lead too wide for the pane by itself wraps the Batch ops under the total, and Batch ops too wide for a line
  of their own wrap too, what is selected and Deselect all after the last button, so nothing runs past the pane's edge
  at any width.
- The trail is empty outside the Trash, and then takes no room: the space on either side of the controls is the lead's
  and the trail's contents' own margin, the two groups reaching over the toolbar's gap by as much. With the gap counted
  for the trail too, a pane a gap too narrow would give it a row of its own with nothing in it.

In Triage, `#triageRow` follows the toolbar. For the whole of Triage it holds the Triage summary (**Triage summary**)
and, for a Curate Permission holder, `#curateSequences`, centered together `--space-9` apart. The button opens Curation
on the whole queue (`.curate.lit`, **Style guide**), labelled by the `sequencesToCurate` store. Narrowed results
(`isNarrowed`, which `SearchResultsController` passes: a title, a person, a folder, a Location, Search text, a subset,
filters, or a map area, `#bboxScope`) hold neither, since the summary would count and the button offer every Sequence beside results that are not all of Triage;
a sort, a grouping and the map layout narrow nothing. Their row holds the Triage-only notice (`#triageOnlyNotice`, a
`.notice.warning.triage-only-notice` laid out as the summary is): "Only showing Triage results." and "Show all results (in new tab)", a link opening the
same search in Browse with the triaged assets shown, in a new tab. Its `href` is bound to the search params store's
`allResultsQueryString()`, so it names every filter the search holds, its sort and its layout, with `triaged=true`, which
the new tab keeps as its own triage filter wherever it goes, while the browser's choice stays as it was (**Search
parameters**), and no grouping, since Sequence groups only Triage's frames. The
row is outside `#searchControl` and sticks under it (above), so what it holds stays in reach while the grid scrolls;
Curate All stays hidden until the count arrives and while it is zero.

Either row, the whole of Triage's or narrowed results', starts with `#sortOutOfTriage`, the button that sorts (the
glossary's **Sort**; in the UI always "Move … out of Triage"): a small success action button, rendered for a holder of
Organize and only over results that hold something (`total > 0`), so not in the row of an empty Triage, nor in a map's
row over a search that matches nothing. `.small`'s fill overrides the success tint, so it is the page surface edged and
lettered in `--success-color`; the style guide's Feedback section shows it in the narrowed row (**Style guide**).

- Its label and visibility are the `sortOutOfTriage` component's (`js/alpine/components/sort-out-of-triage.js`), read
  off the `selectedAssets`, `resultsTotal` and `searchParams` stores, and go by what is picked:

  | The Selection | The label | Hidden |
  |---|---|---|
  | Picked assets | "Move 12 selected out of Triage" | Never |
  | Nothing | "Move all 120 out of Triage", "Move all 10000+ out of Triage" for a capped total, "Move 1 out of Triage" for one | While the total is zero (the grid's last cell has left), or over a description |
  | The all state | The same, and with Exclusions "Move all 120 but 3 out of Triage" | The same, and while every match is excluded |

  - The wording is the Sort dialog's (**Sort dialog**), and "120 but 3" the one the Batch ops bar has (the store's
    `allLabel`, **Selection**). "Move 1" is for a total of one alone: with one of two excluded it reads "Move all 2 but 1
    out of Triage", since a "1" would not say that another stays.
  - A capped total says that more match than it counts, so something is left to move whatever is excluded (the store's
    `isAllExcluded`).
  - A likeness ranking is never moved as a whole, so a Describe search's results (`shownParams()`) leave as picked
    assets alone.
- A click announces `Const.events.sortOutOfTriageRequested` (the component's `request`), which
  `js/listeners/triage.js` handles. A sort of picked assets can answer between two presses, and the button then offers the
  whole results, whose confirmation a press meant for the picked assets would ask for. So the later clicks of a double
  click are dropped (`event.detail > 1`), and a held key presses the button once: the component cancels each repeat of
  its key down (`dropRepeat`, bound to `keydown`), since a key's click counts no clicks and `request` cannot tell a
  repeat from a press.
- Picked assets the listener hands to `assetActions.sortAssets` (**Nav refresh**): they are sorted on the
  click, with no confirmation and no way back. Until that request settles, answered or failed, the listener ignores the
  button whatever is selected by then (`sortingPicked`), so a second press (two clicks further apart than a double click,
  a fresh key press) neither sends the same IDs again, which would wait for the first sort's rows and answer that it
  sorted none, nor asks for the whole results' confirmation. A failed sort leaves the button working, the assets still
  picked. With none picked, so with nothing selected and after Select all, it requests the Sort dialog (**Sort dialog**).
  That request needs no guard: a second one, from a second press before the dialog opens, supersedes the first
  (**Modals**), so one dialog opens.
- The row is a centered, wrapping flex row (`static/css/includes/search_results.css`). The buttons keep their width
  (`flex: none`) and the summary or the notice takes what they leave, up to its own width (`flex: 1 1 0` under
  `max-width: max-content`), wrapping its text. So the row looks as it did wherever everything fits on one line, and
  only a pane too narrow for the text at its narrowest beside the buttons puts the last of them on a line of its own,
  the toolbar's `--space-6` between the lines.

Results that find nothing on the grid, flat or grouped, show the empty state in `#assets` (`#emptyResults`, the
glossary's **Empty state**, `role="status"`; `isEmpty`), on the first search and once a selection's sort, a recycle or
any other removal takes their last cell (`removeAssetsFromGrid` searches again): narrowed Triage results, which then
render no `#triageRow` at all, and Browse and the Trash, narrowed or whole. The whole of Triage keeps its row, whose
summary says it is empty, and the map keeps its row and notice, since its empty map is the answer. Its message is an
icon, a headline and at most one link:

- The icon (`emptyIcon`) is the one the Results title shows for what narrows the results (`scopeIcon`: `fa-folder`,
  `fa-user` for a Person whatever their cover, `fa-map-marker-alt`, the slashed folder and marker for No folder and No
  Location, and so on), or
  with nothing narrowing them the view's own: `fa-database` for Browse, as the Library menu's Browse entry shows it,
  and `fa-trash` for the Trash, as the nav does. The eye of an External folder is as faint there as the folder.
- The headline (`emptyHeadline`): "No triaged assets here" in Triage, "No assets here" in Browse, and "Trash is empty",
  or "No recycled assets here" when narrowed, in the Trash.
- The link, in `.more-results`, follows only when `foundWithTriaged` (the server's look at the same search in Browse
  with the triaged items shown, **Triage summary and empty Triage results** in `altitude/AGENTS.md`): in Triage the
  notice's own "Show all results (in new tab)" (`showAllResultsLink`, shared by both); in Browse that hides the triaged
  items, "Show triaged items" (`showTriagedLink`), a search trigger with `triaged=true` that shows them in place, as
  the ⚙ View popover's switch does, the browser remembering it as it remembers the switch. A Guest, who never sees
  triaged items, and the Trash are offered no link.

It spans the grid's columns and lays out two rows of ghost cells on
them (`grid-template-columns: subgrid`), so the outlines stand where cells would, at `--cell-box` with the cells'
margin; the rows past two collapse to nothing and a radial mask fades the rest out from the message, which sits
centered over them, a cell's height under the toolbar. The cells are `aria-hidden` markup, `ghostCellCount` of them, enough for the widest grid. The empty
state comes with a search; a grid emptied by moving its last cell out keeps showing nothing until the next one.

The search of an empty state on show runs again by itself once there is something to find (`searchOnceFilled`,
`js/search-results/empty-results.js`): an Admin who adds an External folder to an empty Library sees its photos come. The
folder tree tells, so nothing is asked for this: each tree that the page reads, for whatever reason, has the number of assets in
each folder.

- Only where the tree can tell (`showsWholeFolder`, `js/stores/search-params.js`): the whole Library or one folder, in Browse, on
  the grid, with no other filter. The tree counts what clicking a folder finds with the page's triage filter, and knows nothing
  of a Person, a date or a text.
- Never with anything on show. A search then would take the place, the Selection and the scroll of whoever looks at it.
- Not while a menu of the results is open (the toolbar's Group and Sort), or the focus is on an element of them that the search
  replaces, which would close the one and lose the other. What the search carries over (`hx-preserve`, the ⚙ View control)
  does not count. It waits for the next tree then, which the follower reads within a minute while there is an External folder.
- Once for each number the tree tells. A search that finds nothing all the same is not run in a circle.

**Batch ops** — What the Selection can do (`includes/batch_ops`): the Move to menu, Recycle, Remove from album while an
album is shown, Remove from location while one Location is, in Triage alone Curate Selected for two picked assets or
more, and Deselect all; in the trash, Purge, Restore and Deselect all. Each button shows only where the account holds
its Permission in the page's view (the template comment; **Controls follow Permissions**). What is selected shows once,
before Deselect all, as the store's `label` words it (**Selection**). Deselect all ends the all state as it clears
picked assets (`reset`). Moving the Selection out of Triage is not among them: it is the button of Triage's row
(**Results title**), which words itself by the Selection, and takes everything the results hold with nothing selected
too, so it makes its own choice and not `startBatchOp`'s below.

The Move to menu (the glossary's) holds the places the Selection can go, under a button that reads "Move to…". Each of its
items dispatches an event and opens the dialog its target is chosen in:

| Item | Event (`Const.events`) | Dialog |
|---|---|---|
| Folder | `batchMoveToFolderRequested` | **Move to folder dialog** |
| Location | `batchAddToLocationRequested` | Add to location (**Locations**) |
| Album | `batchAddToAlbumRequested` | Add to album (**Albums**) |

- The name is the menu's alone. Location and Album move nothing, so their dialogs and messages say "add".
- All three need Organize, so the menu is there with all of them or not at all.
- It is a menu the server renders, with a trigger in words (`includes/menu_ctrl`, **Context menus**). A pick closes it
  before it dispatches, so the dialog returns focus to the trigger. In the footer the panel opens upwards, where the
  menus' placement finds the room.
- A page holds two copies of the bar (below), so the include is told which one it is (`copy`, "toolbar" or "footer"),
  and the IDs of the trigger and the panel end in it. `IndexControllerTests` fails on an ID that is twice on the page.

Curate Selected is rendered for the Triage view alone: Browse's bar has none, even while triaged items are shown and
every picked asset is one. This is the button's place and not a rule of the server's, which checks a request made by
hand per asset (`AssetRules`). In Triage it is hidden after Select all, since Curation takes its assets by their IDs: it
goes by the store's `size`, which is 0 then.

Every Batch op but Curate Selected and the sort starts at `startBatchOp({ op, targetId, onPicked })`
(`js/assets/batch-op.js`), whatever asked for it: a button, an item of the Move to menu, or a drop of one selected
thumbnail, which carries the whole Selection onto a folder, an album, a Location or the Trash (**Event Flow**). It goes
by the Selection's form:

- Picked assets: `onPicked` is given their IDs and acts at once, or for the Move to menu's items opens the dialog their
  target is chosen in. A purge's and a restore's open the **Batch op confirmation** on them.
- After Select all there are no IDs, so it opens the dialog that confirms the op over the results on show, the **Batch
  op confirmation**, or for an add and for the menu's Folder the one the target is chosen in, and nothing changes, the
  Selection and its Exclusions included, until that is submitted and the op is done.

The two removals are from the album or the Location of the results on show (`searchParams.shownAlbumId()` and
`shownLocationId()`, none for a search of several Locations), for both forms of the Selection and for the buttons'
presence alike: the Selection was made over those, while a newer search in flight, or one that failed, may name another
or none.

The include renders twice, in the toolbar's lead and in the footer. The footer copy sits below its twin by CSS anchor
positioning alone (`static/css/includes/batch_ops.css`: the toolbar copy is `anchor-name: --batch-ops`, the footer copy
is fixed at its left edge), which is why both copies set their own sizes rather than inherit them. In a narrow pane the
toolbar copy wraps and the footer, which holds one line, cannot: a copy that would run past the window's edge ends at
the side padding instead (`--batch-ops-from-right`), with the room under the explorer to its left, and its buttons are
no longer below their twins. In a window narrower than the bar the last buttons are cut off, never what is selected and
Deselect all. The crowded-pin panel's toolbar is `display: none`, so it is never the anchor.

Curate Selected dispatches `Const.events.batchCurateRequested`; `js/listeners/curation.js` opens **Curation** on the
selected IDs, or, above `data-max-selection` (`Const.Curation.MAX_SELECTION`), reports it in the snackbar. The server
refuses too, but only the client says why.

**Group headers** — A grouped grid (`htmx/results_grid_grouped.scala.html`) opens each group (a day, a Location or a
Sequence) with a `.result-group` header: a checkbox, the name, `data-group-key`, and the group's match count across
every page in `.count`, the number in `data-count`, which the client reads and decrements. A Sequence has no name, so
its header is its first capture's day and time (`Util.humanReadableDayAndTime`; seconds tell bursts of one minute
apart), over every frame carrying the Sequence, so it can be the time of a frame in the trash or one the search leaves
out: the time that orders the groups, so a recycle moves no header (**Group by Sequence** in `altitude/AGENTS.md`). With two frames or more it has a Curate button (`data-app-sequence-id`) opening **Curation** on all the
Sequence's frames out of the trash, even under a search showing some. Headers stick at `--results-sticky-height`
(**Results title**); `#assets` is an isolation root so the drag stand-in paints above them.

A continued group repeats no header. When the page window folds a page, the header of the group still open at its end
stays before the spacer as `keptHeader` (**Infinite scroll + lazy load**), still sticking and counting the loaded cells:
a spacer is not a header, so the walks below pass it.

`js/search-results/date-groups.js` is the one place a header changes on the client (only its count and Curate button).
`removeAssetsFromGrid` (`js/assets/asset-actions.js`) calls `decrementDateGroupOf(cellEl)` before a cell leaves: it
walks back to the nearest header, takes one off, drops the Curate button under `data-min-frames`, and removes the header
at zero. A header with no loaded cells but a positive count stays: the group has matches on unloaded pages. The client's
count text (`itemCountText`) must match `Util.humanReadableItemCount`. `removeCurateButtons(sequenceIds)` removes the
buttons of Sequences Curation cleared, every copy, since an overtaken Sequence has a second header (**Group by
Sequence** in `altitude/AGENTS.md`). Under Group by Location an asset has a cell per Location
(`asset-<id>-in-<locationId>`, else `asset-<id>`), so every per-asset change goes through `js/search-results/cells.js`
(by `data-asset-id`): each cell that leaves decrements its header, while the footer total, which counts assets, drops
once per asset (`resultsTotal`, **Alpine.js Stores**).

A Describe search's weaker matches open under their own header (`includes/weaker_matches_header`, both grid partials;
**Weaker matches** and **Sorted or grouped** in `altitude/AGENTS.md`). It is a `.result-group` marked `weaker-matches`, so
it sticks, the page window keeps it and the detail walk passes it with no code of its own; it has no checkbox and no
`data-group-key`. On the ungrouped grid it counts every cell after it, and cells above it have no header. On a grouped
grid the weaker groups follow it, each under its own header (a day or Location with matches above the line gets a second
group), so a weaker cell leaves two counts: `decrementDateGroupOf` also walks back from the group's header to the nearest
`.weaker-matches`.

The checkbox (`initDateGroupSelectable()`, `js/alpine/components/date-group-selectable.js`):
- Its set is the group's loaded cells, read off the DOM as the header's following siblings up to the next header. A group
  owns no element, which is what lets a continued group append cells without a header.
- It selects through the `selectedAssets` store and never fetches unloaded pages. Over picked assets it is checked only
  when the whole group is loaded and picked, indeterminate with some of it, so a group still scrolling in never reads as
  fully selected.
- In the all state (**Selection**) the cells not loaded are selected too: checked, for a group still scrolling in or
  with no cell loaded as well, and indeterminate once one of its cells is excluded, every loaded one included while the
  group has more to load. Unchecked means that all of the group is loaded and excluded. Checking it puts the group's
  Exclusions back. Unchecking it (`deselect` of its loaded cells) ends the all state: the grid's cells stay picked, but
  for the group's and the Exclusions of other groups.
- `paint()` is the box's `x-effect`, and `change` calls it again after `toggle()`, since a click that changes neither
  count re-runs no effect. Do not cancel the click: the browser restores a cancelled checkbox's state after Alpine's
  effect microtask, so a `@click.prevent` box would show its pre-click state.
- Its counts read what the store holds and `gridVersion`, which every cell arrival or removal bumps
  (`noteGridChange()`), so it repaints with no listener; Alpine batches effects, so a box selection repaints each header
  once.

Headers are never selectable (box selection targets `[data-asset-id]`) or draggable and carry no `img` or `.metadata`, so
lazy loading and metadata visibility skip them. The results hydrator (`js/fragments/search-results.js`) binds every grid
behaviour. A thumbnail lazy loading released keeps its rendered size as inline `width`/`height`, also once it is back, so
box selection hit-tests where the image was. A thumbnail drag (`js/dragdrop/assets.js`) therefore sets both dimensions on
the ghost and restores the inline size after: with the height left standing the ghost is too tall for a folder row to
cover a drop zone's share of it.

**Box selection** — Dragging a rectangle over the grid selects the thumbnails it touches
(`js/search-results/box-selection.js`, one controller per grid, replaced by the results hydrator; none for the crowded-pin
panel). The vendored Viselect (`lib/viselect.esm.js`) owns the gesture: the rectangle (`.selection-area`), autoscrolling
`#content` near its edges, and the list of thumbnails inside. It changes no state, and nothing visible changes during the
drag. On release the box goes through the `selectedAssets` store only (`commitBox`), by the mode the keys held on button
down gave it (`boxModeOf`). The hit target is the `.drag-drop` div, and any overlap counts.

| Drag | Picked assets | The all state (**Selection**) |
|---|---|---|
| Plain, from empty grid space (padding, gaps, a cell's metadata) | Replaces them: `reset()`, then `select()` per thumbnail | The same, which ends it |
| With Shift, from anywhere | Adds: `select()` per thumbnail | The same, which puts back the Exclusions in the box |
| With Shift and Ctrl or Cmd, from anywhere | Adds: there is nothing to exclude from | `exclude(ids)`: every asset in the box is an Exclusion |

Rules:
- The excluding box only ever marks, where a click with the same keys toggles: an asset excluded already stays so, and
  overlapping boxes do not undo each other. Shift alone puts assets back. Ctrl or Cmd without Shift is a plain drag.
- A plain drag over a thumbnail is an asset drag, and `dragdrop/assets.js` declines one while Shift is held (interact's
  `actionChecker`). A press under 10px of movement is a click.
- Escape (consumed, so `global.js` closes nothing), the context menu, window blur, a hidden page or a replaced grid
  discard the box without touching the selection. The menu matters before any movement too: on a Mac Ctrl+click opens it,
  and it takes the release, so the box would follow the pointer once it closes. So there the excluding box is
  Shift+Cmd, as the click is. The click after release or cancellation
  is swallowed (`click-suppression.js`, as asset drags do).
- Candidates are snapshotted on release, so a page arriving afterwards changes nothing.

Viselect 3.9.0 re-evaluates the rectangle, and starts its scroll loop, only on `mousemove`, so the controller replays
the last pointer position as a synthetic `mousemove` when a page is appended, an image loads, the panel resizes, or the
pointer rests in an edge band with room to scroll. The position comes from the document's own `mousemove`, never
Viselect's `move` event, which during its scroll loop repeats the loop's starting event every frame and would keep the
pane scrolling with the mouse mid-pane. This adapter is version-bound and commented in place; the library file stays
unchanged. Viselect decides at drag start whether the container can scroll, so a box begun while the first page has no
scrollbar does not autoscroll.

**Detail navigation** — `js/search-results/detail-navigator.js` (`createSearchDetailCoordinator`) runs next/previous and
loading in Asset detail. The fragment (`htmx/view_image_detail_modal.scala.html`) holds an `<img>` and a media-chrome
player. Loading (`showMedia`):
- Each load gets a request token; only the latest for the still-active open may change anything, so a superseded
  completion never shows a stale asset or reopens a modal.
- A step goes on from the shown cell (`currentCellEl`). A search that swapped the grid under the open modal leaves that
  cell disconnected, so it is re-bound to the shown asset's cell in the new grid, the first when a Location grouping
  holds several; while the new grid holds none, there is nowhere to step.
- The player is hidden while any asset loads, so an emptied player never shows in the previous frame.
- The box is fitted from the shown element's size (`naturalWidth`, `videoWidth`), not the stored one, which is the file
  header's: a browser turns an image upright by its EXIF orientation.
- A still image is shown by the Edit's stage (`js/edit/edit-stage.js`, **Edit panel**): `showMedia` awaits
  `showImage`, which picks the source by the asset's Edit and hands the Detail panel the size. The Edit, `editable` and
  the refusal come with the fragment on opening and with the asset's JSON on a step. A step first awaits the Edit
  panel's `beforeLeave()`, which may keep the asset (**The warning** under **Edit panel**); the panel is told of each
  asset as its load starts and again once a still image is shown.
- **The original can be away**, that of an External asset alone: its drive is unplugged, or its file is gone. The server looks as
  it answers (`isOriginalUnavailable` in `altitude/AGENTS.md`), so it is right before any scan has seen it. The fragment has
  `data-app-image-detail-original-unavailable` then, and a step's JSON `originalUnavailable`. Everybody sees the same: the
  Preview under a notice (`#originalUnavailable`), which says neither where the original is nor why it is away.
  - A Video is its Preview too, with no player. Nothing asks for the original.
  - The Edit's toggle is there for a holder of Edit images, dimmed with the reason, as for anything that cannot be edited.
  - An original can go while Asset detail is open. An image on show stays. What fails to load, or a Video that stops as it has to
    read on, gives way to the Preview with the notice (`showWithoutOriginal`), once the server has said that there is no original
    (`isOriginalGone`, `js/common/content-urls.js`, which asks for its first byte). Any other failure is an error in the
    snackbar, as ever. The Edit panel says the reason in place of its controls.
  - Nothing watches for its return. Opening the asset again, or stepping back to it, asks the server again.
- A Video plays at once, falling back to muted where sound is refused, by setting `muted` on the element so media-chrome
  does not store it as the user's mute preference (volume and mute are media-chrome's `localStorage` preferences);
  `AbortError` is ignored, and a clip under `LOOP_MAX_DURATION_SECONDS` loops. It is described to the Media Session
  (`js/common/video-playback.js`). Every close unloads the host's videos rather than pausing them (**Modals**), so no OS
  media control can resume one behind a closed modal.

The results grid is the source of truth: the coordinator remembers the *cell* it shows, not the asset, so under Group by
Location stepping stays in the group the user was looking at. `step({ direction, loadBeyond })` moves to the nearest
`.cell` sibling in document order, past headers (`siblingStopOf` stops at a cell or a page spacer). A spacer in either
direction is reloaded (`reloadSpacer`, `page-window.js`) and the walk looks again, since a 204 brings no cell. Past the
last loaded cell, next calls `loadNextPage` (shared with the scroll observer if in flight) and continues into it. A
detail opened from no cell (a map pin, an asset's URL) cannot step. There is no shadow list or JSON: a cell removed from
the grid leaves navigation with it, and the search route stays HTML only.

Asset detail's URL (`js/search-results/detail-url.js`, `app.detailUrl`) is `/r/:repoId/asset/:assetId`, plus `?panel=open`
while the Detail panel is open; it carries no search.
- `IndexController.assetView` answers with the main page, or a 404 for an asset outside the repository or invisible to the
  account (`decorators.visibleOnly`). `index.scala.html` calls `openAssetInLocation` after starting the first search, so
  the asset shows over the default results with no previous or next.
- The Detail panel follows the URL for an open that starts on one, else what this browser remembers (`attach`); only a
  toggle writes the remembered state. The panel drives the URL: `showAsset` and `toggle` call `show`.
- Opening from the results pushes one entry; stepping and the toggle replace it after `URL_DEBOUNCE_MS` (browsers
  limit history calls). Back closes Asset detail, any other close goes back over the entry, Forward reopens the asset.
  If the Edit panel holds Back's close for its unsaved-changes warning and the user stays, the entry is pushed again.
- A page loaded on an asset's URL owns no entry: closing replaces the URL with the results', and Back to an earlier load's
  entry reloads it for real, since the results on screen are not its search. A failed open restores the results' URL
  (`openFailed`).
- While the URL names an asset, a search's `HX-Replace-Url` is held (`htmx:before:history:update` cancelled) and
  applied on closing, or the first search of a page loaded on an asset's URL would overwrite it.
  `htmx:before:history:restore` is always cancelled: nothing pushes history through htmx, so every in-page traversal is
  this module's.

Fullscreen (`js/search-results/detail-fullscreen.js`, `app.detailFullscreen`) is the whole host,
`#imageDetailModalContainer`, image or Video, so the Detail panel, Edit panel, Face highlights and player controls come
along. `f` (`global.js`), the toolbar's toggle (`data-app-fullscreen-toggle`, removed where `document.fullscreenEnabled`
is false) and the player's button all go through it.
- `attach` sets each `<media-controller>`'s `fullscreenElement` to the host only after `customElements.whenDefined`: a
  property set before upgrade would shadow the class's accessor. The player's `hotkeys` turn off its own arrows, `f` and
  `m`.
- Fullscreen is never remembered and survives stepping. Escape is the browser's and leaves fullscreen (`global.js` ignores
  it while `document.fullscreenElement` is set; the rest of the order: **Modals**); a second Escape closes Asset detail.
  Every close path leaves fullscreen first (`releaseActiveHost`).
- The top layer stacks in order of entry, so a popover shown before fullscreen sits under the host: the snackbar's stacks,
  outside the host, are re-shown on entering (`raiseSnackbarStacks`); Asset detail's own popovers live inside the host.

**Detail panel** — Asset detail's docked panel holding the asset's People and its Details. The fragment
`htmx/view_image_detail_modal` (`#imageDetailView`, `static/css/htmx/view_image_detail_modal.css`) is a grid like the
main page: the media stage (`#imageDetailStage`, a size container, so the media resize with the panel), the divider and
`aside#detailPanel` (header with the Dock side menu, the scrolling `#detailPanelContent`, and the key legend
`footer.panel-keys`, which stays in view). The legend's `\` entry shows on an edited asset alone, its fullscreen entry
(`data-app-fullscreen-key`) goes with the toolbar's toggle where `document.fullscreenEnabled` is false, and Escape is
not listed, since what it does depends on what is open.

- Dock: the **Dock side** and share are written on the fragment (`data-detail-dock-side`, `--detail-panel-share`), from
  which the stylesheet lays out the grid; closed (no `data-app-detail-panel-open`) the stage is the whole grid.
  `js/common/dock.js` (the explorer's factory too, **Explorer dock**) owns side, share, divider and remembered state;
  `js/search-results/detail-panel.js` (`app.detailPanel`) configures it. The panel docks right by default and, unlike
  the explorer, never follows the viewport's orientation. Its menu's picks carry `data-app-detail-dock-side`, the
  panel's own attribute, because the explorer's dock listens for its picks on the same body. `fragments/image-detail.js`
  calls `attach` per fragment, which builds the menu's control first so the dock finds its trigger.
- For a holder of Edit images the Edit panel docks opposite (how it follows: **The dock** under **Edit panel**), and
  `view_image_detail_modal.css` has a rule per side for each panel alone and both open. The Detail panel lays out
  again (`layOut`) when the Edit panel opens or closes, and each panel's bounds leave room for the other and its
  divider (`panelMinimums`).

`m` toggles the panel and `p` the Face highlights (`global.js`, `Const.events.toggleDetailPanel` and
`toggleFaceHighlights`, wherever focus is except in a text field, ignoring a held key or any modifier), as do the
toolbar's toggles (`data-app-detail-panel-toggle`, `data-app-face-highlights-toggle`), whose `aria-pressed` the module
keeps. The player leaves `f` and `m` to Asset detail (its `hotkeys`, **Detail navigation**).

Loading: the sections (`htmx/detail_panel`, `GET /htmx/asset/r/:repoId/detail-panel/:assetId`) load only while the panel
is open or the highlights are on (`wantsFragment`, the one place that says so), on open, on each step, and when either
is switched on with the details not loaded. The coordinator (`detail-navigator.js`) names the asset through `showAsset`
with its request's `isCurrent`, so a late answer after a step or close is dropped, and the host empties as another asset
starts loading, so no asset's details read as another's. A step calls `showAsset` twice: at its start with `load: false`
(empties, loads nothing), and once the asset's metadata is in, which loads; a failed asset fetch is one error snackbar
and no panel request.

Sections (`static/css/htmx/detail_panel.css`, styled by class so the style guide shows them):

- People (`htmx/detail_panel_people`): one row per Face, its button `aria-pressed` while selected; the row's data
  attributes are what the highlights and the corrections read. Read-only (`data-app-read-only`) for an asset in the
  trash and for an account without Edit metadata.
- Details: every link (Folder, album, Location) opens its search in a new tab, so Asset detail stays open. The Curation
  row (Curate Permission, a set to open by `CurationService.setSizeOf`) is the exception: a plain click opens Curation
  over Asset detail, which comes back when it closes (**Curation**).
- The dimensions row is the shown element's size, which the coordinator hands over, not the stored one, so a rotated
  phone photo reads as shown. For a still image the Edit's stage hands over the upright size and the Edit it shows, if
  that changes a pixel (`setShownSize`), and the row adds "· edited w × h".

Remembered per browser under `Const.localStore.assetDetailView` as `{ panelOpen, highlightsOn, dock }`: closed and off
by default, written only by a toggle (an asset's URL overrides for its open, **Detail navigation**). The selection is
never remembered.

The **Face highlights** (`js/search-results/face-highlights.js`, which `detail-panel.js` tells what to draw) are placed
in `#faceHighlights`, a layer sharing the media's cell and box, by fractions of the shown element's natural size. That
works because the detector decodes an image upright by its EXIF orientation as a browser does, and a Video's frames are
turned as its player turns them: box space and shown space are one. While the stage shows an Edit, boxes go through
`geometry.mapBox`, and a Face whose center the crop leaves out is not drawn; under the Crop tool's whole frame none is
(`setShownSize`'s `highlights` false). The layer and the badges take no pointer events, so the player's control bar
under them stays usable; a badge never leaves the media (`@position-try`). With `p` on every Face shows, the selected
one emphasised; off, the selected one alone. On a Video a Face shows only while the player is paused within
`FRAME_TIME_TOLERANCE_MS` of its Frame time, so the layer redraws on `pause`, `play` and `seeked`.

The selection is one Face at most, held in `detail-panel.js` and never exported: the state the corrections act on. A
click on a row's button or a highlight's box selects its Face, a click on the selected one clears it, and a step, each
open and `p` clear it. On a Video a row's click seeks to the Frame time and pauses. A highlight's click also opens a
closed panel and scrolls the row into view.

The **Face corrections** (`docs/faces.md` **Corrections**) sit under the selected row (`.face-actions`, shown by the
row's `aria-pressed` in CSS, no script): Search, a new-tab link to the Person's results (with `triaged=true` for an
image in triage, so it is among them), then Change and Remove, which the server refuses too where the section is
read-only. `js/search-results/face-corrections.js` owns the clicks and all requests; `detail-panel.js` owns the
selection and what the answer changes on screen. Remove takes two clicks on the same Face, and a selection change
disarms it.

Change is the **Change combobox** (`x-data="faceCombobox"` on `.face-actions`, `js/alpine/components/face-combobox.js`,
core Alpine on the pattern of `docs/reference/alpine-components/headless-combobox.md`). Its listbox is a manual popover
in the top layer, so the panel's scrolling never clips it, anchored under the input by an anchor name per Face.

- Options load once per opening from `GET /htmx/people/r/:repoId/assignable?faceId=…`, built only by
  `assignablePeopleUrl`. The server (`PersonService.assignablePeople`) is their one source, leaving the Face's own
  Person out; the component is their one renderer and filters them on the client.
- Focus waits for the draw (`untilShown`): `x-show` shows the combobox a frame later (a timeout in a hidden tab), and
  focusing the still-hidden input fails, the hidden Change button loses focus to the body, and that `focusout` closes
  the listbox.
- Matching is by substring under `partialMatchKey` (the server's fold, `nameKey` mirroring `NameKey.of`, with ς read as
  σ) on both sides: the fold ends a word with ς, so "σοφοσ", typed on the way to "Σοφοσάκης", would otherwise miss.
  Exact-name equality is `nameKey`'s.
- The **Suggested** group (up to 3 people nearest the Face's vector) shows as a labelled ARIA group above the list while
  nothing is typed, its people absent from the list; from the first character they are filtered with the rest, ahead of
  them. Non-option lines are `role="presentation"`, so the listbox holds options alone.
- A name no option has, within `Const.people.nameLength`, is the Create row; an existing name in any case or Unicode
  form picks that Person. The Face's own Person is no option, so their name is offered as Create too and the server
  refuses it (400).

Two modes, by the row's Person (`rowPerson`). A named Person's Face: every pick moves this Face only. A nameless
Person's Face (Hidden or not): a pick acts on the whole Person (`wholePerson`) unless the "This face only" switch is on
(`faceOnly`, off at every opening, never remembered). In that mode a named option merges the Person into it, the Create
row names the Person (no confirmation: another name undoes it), and a nameless option still moves this Face only, since
two nameless people are never merged from here; each option's suffix says which. Merging takes Organize (`mergesInto`):
without it a named option moves this Face only. The switch sits inside the component's root, so Tab reaches it with the
listbox open, and a pointer press on it or its label keeps focus in the input so Enter still picks (the `.switch`
exception under **Forms**).

A merge cannot be undone from the panel, so it takes two picks, as Remove takes two clicks: the first arms the option
(`armedKey`, its label the `armedLabel` question), the second merges. Another active option, typing, the switch, the
listbox closing and `reset` disarm it. A text change under `aria-activedescendant` is not announced reliably, so a
visually hidden `role="status"` says `armedLabel`.

A pick is `Const.events.facePersonPicked` with `faceId` and an `action` (`move`, `name` or `merge`), which the
corrections module sends to `PUT /htmx/asset/r/:repoId/face/:faceId/person`, `…/person/name` or `…/person/merge`. The
last two carry the row's Person as `personId`, which the server checks, since the Face may have moved since the section
was rendered. All go through one `send`: one request at a time per Face. The X announces
`Const.events.faceChangeCancelled`, and the panel clears the selection, focus to the row.

Escape (the order: **Modals**): an open listbox closes alone (`closeOpenFaceCombobox`), and a later Escape clears the
selected Face (`clearSelectedFaceRow`). `m` and `p` in the input are the field's.

The answer: a correction returns the People section (200), which `afterEdit` swaps in whole: the selection clears, the
highlights redraw, the root's result message is a success snackbar, `peopleChanged` reloads the People tab and the
Triage summary, and focus goes to the first row. A merge's root names both Persons (`parsePeopleSection`), while who was
named comes from the request (`send`'s `outcome`), since the section does not say. A 400 is the server's message and
changes nothing; a 404 or 409 (the Face gone or moved, the destination not live, the asset recycled, the Person named
meanwhile) means the section is stale, and `reloadSection` loads it again. An answer for an asset no longer shown leaves
the panel alone but still acts on the grid.

The viewed Person (`searchParams.viewedPersonId()`: the one Person the search names; a search of several people has
none, and its grid waits for the next search). The grid follows a correction only when it concerns them, and never under
the open asset: `noteViewedPerson` marks the asset leaving when they have no Face left on it (a later correction giving
one back keeps it, unless they were deleted), and `flushLeaving` acts once a step has picked another asset or on closing
(an `Alpine.effect` over the active modal host). Then the asset's cells leave through
`assetActions.removeAssetsFromGrid` and the title is read again (`reloadPersonTitle`, **Results title**); a deleted
viewed Person drops out of the search instead (`replaceId`, other filters kept). The viewed
Person named has the title read at once; a Person named whose chip is in a filtered search's title (`showsPersonChip`)
has the search run again on closing. The viewed Person merged away leaves every cell the destination's, so the cells
stay, the destination (`mergedInto`) stands in for them in later corrections, and on closing alone (not on a step) it
takes their place in the search; a merge into the viewed Person takes the same path, so the grid gains the merged
Person's assets. Naming or merging any other Person changes nothing in the grid.

The style guide's Panels & layout section holds specimens to keep in sync: a highlight with its badge (selected,
Hidden), the actions under a selected row, the combobox with its listbox, and a nameless Person's combobox with the
switch, an armed option, a merge option and a "· this face" one.

**Edit panel** — Asset detail's second docked panel, where a holder of Edit images changes a still image's Edit
(glossary: Edit panel, Edit, Crop tool, Level tool, Display image, Show original). The server's side is **Image edits**
in `altitude/AGENTS.md`; the Edit's geometry and math, the two renderers, their parity and the crop's rules are
[docs/image-edits.md](../../docs/image-edits.md). The panel (`includes/edit_panel`), its divider, the tools over the
stage (`includes/edit_stage_tools`) and `#editClipping` are in the fragment for a holder of Edit images alone;
`#editCanvas` is there for every viewer, since the stage draws an edited asset whose render is pending.
`js/edit/edit-panel.js` (`createEditPanel`, `app.editPanel`) is the coordinator, the single owner of the Edit shown,
each asset's session, the panel's state and dock, the stage while the panel draws, the Crop and Level tools, the stage's
bar and the keys' handlers. The `editPanel` Alpine component (`js/alpine/components/edit-panel.js`) holds the controls
alone: it connects as it starts (`connectEditPanelView`), the coordinator pushes a snapshot into it on every change
(`sync`), and it asks the coordinator for every change, computed from the Edit shown by `js/edit/adjust.js` (pure
functions of an Edit and the upright size). The Edit and the sessions stay in the coordinator's closure, out of the
reactive object, as Curation keeps its heavy data; the tools over the stage, outside the component, are the
coordinator's and `crop-tool.js`'s.

- **Open or closed.** `e` and the toolbar's toggle (`data-app-edit-panel-toggle`, `includes/html_common`) open and close
  it; the state is remembered per browser (`editOpen` in `Const.localStore.assetDetailView`) and written as
  `data-app-edit-panel-open`, from which the stylesheet lays out the grid. On an asset no Edit may change (the server's
  `editRefusal`, an original the canvas cannot draw, no WebGL2) the toggle is `aria-disabled`, not `disabled`, so a
  keyboard or a screen reader still reaches the reason in its title; `toggle` ignores its press, and `e` shows the
  reason in the snackbar. Open on such an asset, the panel says why and draws nothing, and the toggle still closes it.
  Closing with a change pending asks first (**The warning**); closing with focus inside moves focus to the toggle.
- **The dock.** A third `common/dock.js` dock (**Explorer dock**) with no Dock side of its own: `followSide` puts it
  opposite the Detail panel on every layout, and the Detail panel's `onLayoutChange` lays it out again when that panel
  moves, opens or closes. It remembers its shares as `editDock`. Its bounds (`panelMinimums`) are
  `--edit-panel-min-width` and `-height` plus what the stage, the Detail panel and its divider need; both tokens are
  `@property` lengths in `core.css`, so their computed value reads as px.
- **Layout.** Header, a scrolling body (the Histogram, the tabs, the shown section), the commit row and the key legend;
  docked top or bottom, `edit_panel.css` rearranges it into columns and drops the legend.
- **Tabs and sections.** `recipe.js`'s `SECTIONS`, an ARIA tablist. The tab shown is module state kept for the page's
  life, so each asset opens on the last one.
- **Sliders.** `.edit-slider` (**Forms**), rendered from `recipe.js`'s `SLIDERS`; `formatSlider` is the one formatter of
  a slider's value, and the component writes the fill and a gradient track inline (`sliderStyle`). When a change counts:
  - a drag is shown at once and is one change on release; each of its values applies to the Edit the drag started from
    (`adjust.sliderDrag`), so a crop that shrank on the way grows back as Straighten returns;
  - the range's keys and a click on its track are one change once they rest (`commitSoon`: 400 ms for keys, so a held
    key is one change; 300 ms for a click, so a double-click's reset makes no step between);
  - Enter in the number field is one change, and Escape or leaving the field puts its value back; a double-click on the
    label or the track resets the slider.
- **The crop's rules** (`adjust.js` over `geometry.js`) are under **The crop's rules** in
  [docs/image-edits.md](../../docs/image-edits.md). The aspect chips (`.toggle-group.edit-aspects`) are labelled in the
  lock's orientation (2:3 while it is portrait).
- **The tone curve.** A canvas (`.edit-curve`, `role="application"`) with the luminance Histogram behind it. It takes
  its colors from its CSS rule (`color`, `border-color`, `outline-color`), so the script writes none. A pointer gesture
  is one change on release, the keys one once they rest; the gestures and keys are the component's, their distances
  `adjust.js`'s.
- **The Histogram and the Clipping blink.** Curation's markup and drawing (`includes/histogram`, `common/histogram.js`'s
  `channelPaths`, see **Curation**) over the bins `renderer.readHistogram` reads from each drawing. The whole Histogram
  is the Clipping blink's switch (`aria-pressed`, off on each new fragment). 150 ms after the drawings rest,
  `common/clipping.js`'s `readClipping` reads the canvas at the import measurement's levels and box, which the fragment
  carries as `data-*`: the crushed and blown fractions always, and while the blink is on the mask on `#editClipping`,
  colored from its CSS rule (`color` blown, `border-color` crushed), blinking at 1 Hz, steady under reduced motion.
  Nothing is read while Before/after or the Crop tool puts more than the Edit's result on the canvas.
- **The header.** Undo, Redo, Before/after and Reset all (one change). Before/after (`#editSplit`: Before, the geometry
  alone, `renderer.renderBefore`, left of `#editSplitHandle`) is off while the Crop or Level tool is up.
- **The session** (`edit-session.js`, one per asset, DOM-free: the coordinator supplies the requests; its header is the
  full contract).
  - **Every change is held**: shown at once and saved by nothing (`commit`), the Crop tool's gestures and the Level
    tool's line included. Changes are held while the Edit shown is not the one saved (`pending`) or a change waits out
    its delay (the coordinator's `held`).
  - **Done** (the stage's bar, Enter) saves the Edit shown as one change (`PUT /api/edit/r/:repo/asset/:id`), queued
    behind the save on its way, its `base` the edit version the previous write answered; Dones waiting behind are one
    save, of the latest. **Cancel** (the bar, Escape through **The warning**) shows the saved Edit again.
  - **Undo and Redo** step through the changes held, each step itself held, so Revert to original is undone the same
    way. Done folds what it saves into one step; Cancel puts Undo back where it was at the last Done. The stacks are
    forgotten (`clearUndo`) when the panel closes, Asset detail closes or steps away, and on a conflict or a failure.
  - The last write's answer is adopted whole, its Edit shown unless changes are held over it. A 409 drops the save
    waiting and the changes held and adopts the state it carries; a failed save drops them too and reads the state
    again; a failed read changes nothing shown. The commit row's status is `SaveStatus`, replaced by the
    `.notice.edit-held` notice while changes are held.
  - A session still saving when Asset detail steps away finishes in the background, and stepping back picks it up. An
    idle one is dropped (`forgetWhenIdle`) unless it still follows a render, so the next visit reads the Edit afresh.
  - Every state a session adopts (`onAdopted`, the coordinator's `adopted`) becomes the asset's `latestEdit` unless a
    newer one is known, and the stage takes it at once (the badge, Show original's toggle, the source while the panel
    does not draw the asset), so a closed panel never leaves the stage on an Edit the server has moved on from. An
    unrendered state's render is followed once per edit version (`render-status.js`); then the grid's cells get the new
    Preview and, with the panel closed, the stage the Display image. An Edit Asset detail brings (its fragment, a step's
    JSON) replaces `latestEdit` when as new, and an older one gives way to it once shown (`isNewerEditState`).
- **The stage's bar** (`#editBar`, `syncBar`). Shown while changes are held or the Crop tool is open: the Crop tool's
  guide and crop size while it is open, Cancel, the count of edits pending and Done. The count is the session's
  `heldCount` (the steps of Undo since the last Done, an Undo past the Done counting as one) plus one for a change on
  its way (a drag, a key waiting out its delay).
- **The warning** (`js/edit/leave-dialog.js`, `dialog#editLeaveDialog`). A change is pending while changes are held or a
  save is waiting or on its way (`hasPending`). Then closing Asset detail, stepping to another asset (`beforeLeave`,
  which `detail-navigator.js` awaits), closing the panel, and Escape with changes held ask first.
  - Asset detail's close goes through the guard the coordinator registers with `modal.js`'s `setCloseGuard`, which every
    `closeModal` asks (Escape, the ×, the backdrop, Back). The guard answers a promise of whether Asset detail closed
    (`takeHeldClose`; a Back answered by staying: **Detail navigation**).
  - A save on its way alone is waited for up to `SAVE_SETTLE_MS` and asks nothing once answered.
  - It is a native modal `<dialog>` inside Asset detail's fragment, so it stacks over Asset detail, the one active host,
    rather than replacing it as an open of another host would.
  - Discard takes no press that was not made for it, as the second click of the double click that asked to leave
    (`isStrayPress`, **Modals**). Save and Keep editing lose nothing, and take any.
  - Save (the initial focus: never the destructive choice) is Done. Discard is Cancel when asked about changes held (a
    save on its way, unmentioned, still finishes), and otherwise the session's `discard`, which takes back a save on its
    way. Keep editing and Escape stay. A change waiting out its delay stays undecided while the warning is open. A leave
    asked for while one is asked about stays (`beforeLeave`, `decideLeave`).
  - A close nothing asks about (another dialog's open replacing Asset detail) saves the changes held as Done.
  - Leaving the page with a change pending, or a save another asset's session has on its way, has the browser ask
    (`beforeunload`); leaving anyway saves nothing: Done is the only way changes are saved. A page shown again from the
    browser's cache (`pageshow`, `persisted`) has every session read the Edit again.
- **The stage** (`js/edit/edit-stage.js`, `app.editStage`; its header lists the sources: the original, the Display
  image, or the canvas drawn by `renderer.js`, which every asset gets while the panel is open). The `<img>`, both
  canvases, `#faceHighlights` and the Edit's tools share the media box's one grid cell.
  - The canvas behind the `<img>`: the canvas, like the server's renderer, takes the original's values as sRGB, while
    the browser color-manages an `<img>`, so a wide-gamut photo looks less saturated on the canvas. So while the panel's
    Edit is the identity and no change is on its way, outside the Crop tool and Before/after, the canvas draws hidden
    behind the original's `<img>` (`isBehindImage`, `data-app-edit-canvas-behind`, `visibility: hidden` so it keeps its
    box): an unchanged asset looks as it does with the panel closed, and the Histogram and the Clipping blink still read
    the canvas.
  - A decoded original a quarter turn from the server's upright size (`uprightWidth`, `uprightHeight`: the browser
    applied, or skipped, an EXIF turn the server did not) falls back to the original with a console warning, and the
    Edit panel refuses it: every Edit's geometry is in the server's upright original. It is checked before every draw,
    and again when the first Edit carrying that size arrives (the panel's read of an asset never edited).
  - Whatever is shown, the box is fitted to it (`setAssetDetailSize`) and the Detail panel is handed the upright size
    with the Edit shown (`setShownSize`, **Detail panel**): the decoded original's, or, for the Display image, the
    server's upright size, since the stored size is the file header's. Every presentation has a token, so one overtaken
    changes nothing, and `settled` waits for the latest.
  - With the original away (**Detail navigation**) the stage shows the Display image of a rendered Edit, as that is the store's,
    and for everything else the original's Preview, in place of the canvas too. The Preview is a small square with the picture
    fitted into it. The box has the size of the original, so the Dimensions and the Face highlights are right, and the image
    covers it. Which way up the picture is the Preview alone can tell where no Edit has the upright size, since the stored size
    is the file header's (`isTallInPreview`).
- **Show original** (`edit-stage.js`'s header), on an edited asset, for every viewer, Guests included: `\` held, or the
  toolbar's toggle. `global.js` announces the key's press and release (`Const.events.showOriginalHeld`); the release
  counts wherever focus has gone and whatever modifier is held by then, and the window's `blur` releases it too, so it
  never sticks. The press is whichever key types `\` on the layout (with Shift, Option or AltGr where needed), never
  with Cmd or a plain Ctrl.
- **The Crop tool** (`js/edit/crop-tool.js`; its header covers the gestures), a view of the changes held: `c` or the
  Crop button opens and closes it, saving and ending nothing, and the fragment carries `data-app-crop-tool-open`
  meanwhile. The canvas draws the whole warped frame, with the effects and the Histogram sized from and read over the
  crop (`geometry.effectRegion`), so nothing jumps as it closes. The gestures are vendored interact.js, which restricts
  to upright rectangles alone, so each listener turns the rectangle it proposes into frame fractions and, while the Edit
  keeps the crop inside, stops it at the outline (`geometry.limitTransition`) before the Edit takes it. Each gesture is
  one change at its end, the arrows' nudges one once they rest. Undo and Redo work in it.
- **The Level tool** (the Level (draw line) button). A drag on `#cropLayer` draws `#levelLine`; the release sets
  Straighten (`adjust.levelStraighten`) as one change and turns the tool off, and a line under `LEVEL_MIN_LENGTH` is a
  click. With the Crop tool open it works in it; with it closed the layer covers the stage alone (`data-level-only`).
  Escape, the button, Done, Cancel or closing the Crop tool turn it off.
- **Auto-level** asks the server (`GET …/auto-straighten?recipe=` with the Edit shown) and sets Straighten to its angle
  as one change; a null `angle` leaves Straighten and says so in the snackbar, and a 503 (every auto-straighten slot
  taken) or a 400 (an original it cannot read) shows the server's error.
- **Keys.** In Asset detail and never in a text field (`isTextEditingTarget`, which counts no slider, checkbox or
  button-like input, so the keys work on the panel's controls). `global.js` reads them (its header lists them) and
  dispatches a `Const.events` event that `listeners/edit.js` hands to the coordinator. It reaches the warning, the Crop
  tool and the changes held only through `common/edit-keys.js`, whose hooks the coordinator registers as it starts, so a
  page without Asset detail loads no edit module. Enter is Done while changes are held, unless focus is on a button, a
  link or a `summary`, which Enter presses.
  - Escape in Asset detail closes the warning alone (Keep editing), then the panel's own (`escapeEdit`): the Level tool
    off, else the warning about the changes held, else the Crop tool closed; all of it ahead of a selected Face and of
    closing Asset detail.
  - The arrows and Space are left to focus in `#editPanel`, `#editPanelDivider`, `#editSplitHandle`, `#cropLayer` and
    `#editBar` (`isInEditTools`), as in the Detail panel, so a slider steps and the crop nudges where Asset detail would
    step.

The style guide's specimens of the Edit panel are listed under **Style guide**.

**Curation** — The modal where the user keeps the best frames of a Curation set and recycles the rest. Part 2 of
`docs/curation-batch-detection.md` is the UX narrative (layout, copy, the key table, the walk's moves, Undo, the grid
after closing). What sorts a set and what its outcome writes are under **Sequences and Image quality** in
`altitude/AGENTS.md`; the terms are the glossary's. This topic holds the client's contracts and traps. Curation has no
page or nav entry, so the nav keeps marking the view it opened from, and a reload shows the grid.

Every way in dispatches `Const.events.curateRequested` with its entry. `js/listeners/curation.js` names the entry
(`requestCuration`) and loads a new shell through `htmx.ajax` on every open, so each open starts with every row open and
no undo entry. `js/fragments/curation.js` opens `ModalHost.curation` with focus on `#curation`, whose `tabindex="-1"`
keeps the keys from pressing a control by accident. A write's controls (both Recycles, Resolve, Keep all, Undo) carry
`data-app-click-once` (`Const.attributes.clickOnce`): after a first click on one, the shell drops the double click's
later clicks on any of its buttons in the capture phase (`dropRepeatedClick`, `createRepeatedClickGuard`), before the
button hears them, since the write replaces what is under the pointer and they would land on what took its place (the
next Bundle's Recycle, the next set's Keep all, the frame that moved in, Exit in the end state). Any other control takes
every click of a quick run, so three quick clicks on Next move three rows.

- The queue: Triage's `#curateSequences`, with no detail (see **Results title**).
- One Sequence, `{ sequenceId }`: a Sequence's group header (see **Group headers**) or the Detail panel's Curation row
  (see **Detail panel**). A plain click on the row's link (`data-app-curate-sequence`) adds `resumeDetail`, Asset
  detail's asset and cell. On close, unless another modal has taken over, Asset detail reopens through that cell, or,
  when Curation recycled the asset, through the nearest cell left (`detailAfterCuration`), so stepping goes on from
  there; when the close searches the grid again, through that asset's cell in the new grid (`resumeAssetDetail`). A
  later search under the open detail (a write settling after the close) re-binds stepping the same way: the navigator
  goes on from the shown asset's cell in the new grid (`currentCellEl` in `detail-navigator.js`). A modifier or middle click opens the link's new tab, Triage with `?curate=<sequenceId>`:
  `openCurationInLocation` answers it on load, after `runSearch()` starts, only for a user with a Curate Permission, and
  the first search's replaced URL drops the parameter.
- A selection, `{ assetIds }`: the batch ops' Curate, through `Const.events.batchCurateRequested` and its cap (see
  **Batch ops**). The component posts the IDs, so they never sit in a URL.

- **The shell** (`htmx/curation.scala.html`) is a header over `#curationMain` and the Sequence rail. `#curationMain`
  holds `#curationSet`, which each set's fragment goes in, and the four states with no set (`.curation-no-set`): too few
  frames left (`curation_set(None)`'s words, for a selection's answer and a Sequence's 204 alike), the report of a
  resolve, the unread state, and the queue's end.
- **The Sequence rail** (`aside#curationSequenceRail`, the queue alone) is outside `#curationSet`, so it outlives each
  set's fragment and stays through the states with no set.
  - `loadQueueRows` reads `htmx/curation_queue.scala.html` through the axios client into `#curationQueueHost` and takes
    `queueIds` from each row's `data-rail-sequence-id` (`Const.attributes.railSequenceId`) in document order. Never key
    the rail on `data-app-sequence-id`: that marks a group header's Curate button, which `removeCurateButtons` removes.
  - A row is a `<button>` in its list item, pressed by Enter or Space. It has no Alpine binding. `paintRail` (a
    `$watch` on `position`, and after the rows load) writes `.current` with `aria-current` and `.done` with
    `aria-disabled` (from `doneIds`) directly, so a long queue costs nothing per move. The rail is one Tab stop, a roving
    `tabindex` (`paintRailTabStop`): 0 on the row that last had focus (a `focusin` listener on the host, `railFocusId`),
    else the current row, -1 on the rest. With focus on a row, ↑, ↓, Home and End move focus among the rows
    (`moveRailFocus`) instead of the frames; ← and → still move the frames. One delegated listener on the
    host (`onQueueRowClick`) moves the walk to an open row, or reads the current row again while no set is on show.
  - A row's count and cover are the queue's as read, until a set of its Sequence is read again: `paintQueueRow` writes
    them from the set root's `data-sequence-frames` (the live frames, past the window too) and `data-cover-src` (its
    first frame in capture order's Preview), so a row follows its set's recyclings and Undos.
  - `toggleSequenceRail` (Q and the header's button, remembered) does nothing off the queue, and hiding the rail
    changes nothing about the walk. Showing it repaints on `$nextTick`, since a hidden row cannot be scrolled into view.
- **The state** is `x-data="curation"` on the shell's root (`alpine/components/curation.js`), so it outlives each
  fragment.
  - The component renders nothing: `showSet` reads a set's frames from the rail items' `data-*`, and the fragment's
    bindings read the state back. What no binding reads (the Clipping reads, the Histogram paths, the Loupe, the
    remembered views, the move token) is closure state, not component data.
  - `replaceSetHost` destroys the old fragment's Alpine trees (`Alpine.destroyTree`) before it swaps or empties the
    host, so no loop of the old fragment runs on the new set's state. Keep that order.
  - Exit and Esc close Curation through `closeModal` (Esc is `global.js`'s); a backdrop click does not. The component
    watches `$store.modal.activeHost`, announces `Const.events.curationClosed` at once and empties the host, so the
    originals stop loading. A write still out then is never waited for: the announcement carries `searchesAgain`, since
    what it saved is unknown, and its late answer is dropped (each write returns once it sees `isClosed`). Once that
    write settles, answered, failed or timed out, the closed session dispatches `Const.events.curationWriteSettled`, on
    which `js/listeners/curation.js`, which outlives the shell, searches and refreshes the counts again: the close's search
    may have come before the write's commit.
  - Actions run one at a time (`exclusively`): an action key or an arrow pressed during one does nothing, while 1, 2,
    Space, H, Q and the Loupe's keys still act on the set on show, which the action's outcome then replaces or keeps. A
    failed write goes to the snackbar and leaves the set on show, since nothing was saved. Every action is saved as it
    happens, so closing loses only the undo entry.
  - Every request of Curation, reads and writes, gives up after `Const.http.requestTimeoutMs` (60 s, `constants.js`,
    which the TODO rows' requests take too; `http/client.js` sets no timeout of its own), so none can leave Curation busy for good: the count's read
    (`sequencesToCurate.refresh`) and the shell's load too, whose `htmx.ajax` takes no timeout of its own, so
    `loadCurationShell` sets the request's on `htmx:config:request`. The server gives each write
    up first, `Const.Curation.WRITE_LIMIT` (45 s) after it starts, its waits for the database included, saving nothing and answering 409
    ("The library is busy: nothing was saved"), which the snackbar reports with the set left on show, as any refusal
    (**Write timeouts** in `altitude/AGENTS.md`). The writes go through `postWrite`: while one is out the shell is
    `aria-busy` (`writing`), and after `BUSY_SPINNER_DELAY_MS` (1 s) the header shows its spinner (`showsBusySpinner`,
    `.busy` in `curation.css`). A write with no answer of the server's own (`isOutcomeUnknown`: the time ran out, the
    connection was lost, or a gateway's 502 or 504) may have been saved: it is marked so, leaves no set on show, as a
    failed read does, Try again reads the set again, and the close searches the grid again.
- **A failed read** of a set or of the queue (`reading`), on open or after an outcome, goes to the snackbar and shows
  the unread state, whose Try again runs that read again (`retryRead`). No set stays on show past a failed read, so a
  set whose outcome was saved cannot be acted on twice. The walk's position and the undo entry stay, and on the queue
  the rail and the moves still work, so a Sequence that will not read cannot block the rest.
- **The Bundle rail** (`#curationRail`, `htmx/curation_set.scala.html`) lists the notices, the Contenders, then each
  Bundle in the rule's order. A frame's `data-problems` is what the stage's tag shows, its Bundle first and then its
  chips; a Contender has neither `data-bundle-kind` nor `data-problems`. A Bundle's Recycle (`recycleBundle`, R) leaves
  its Picks in place. The details switch is per Bundle kind, not per set (`detailKinds`, remembered; the keys are under
  **Alpine.js Stores**), so a kind opened in one set is open in the next.
- **The stage** (`#curationStage`) is the pinned frame on the left and the focused frame on the right (`leftFrameId`,
  `rightFrameId`). With nothing pinned, or the pinned frame focused, it is one pane, the focused frame, which counts as
  the left frame. Pinning keeps nothing: Resolve keeps the Picks, or with none the one frame on the stage.
  - The server chooses the opening pair (`CurationSet.openingFrames`, on the set root's `data-opening-pinned-id` and
    `data-opening-focused-id`), so every set opens on two frames and Enter keeps nothing until there is a Pick. The focused
    frame's rail Preview is `aria-current`, and the Pinned and Keep marks (and a Bundle's and a queue row's check) are
    icons with `role="img"` and their name in `aria-label`, so the button holding one says it while it shows. A set
    read again after a recycling or its Undo gets a `view` (`currentView`: pinned, focused, Picks, zoom), which
    `showSet` keeps as far as its frames are still in the set (`stageOf`, `alpine/components/curation-stage.js`). A
    role whose frame is gone takes its opening frame, or the other opening frame when that one is the frame the other
    role holds: a Bundle's recycling that takes the focused frame beside a pinned one never leaves that frame alone on
    the stage, where Enter would keep it and recycle the rest. Only focusing the pinned frame on purpose shows one.
  - A pane reuses its `<img>`, and the browser paints the old picture until the new one is in. So from a frame change
    until `load` or `error` (`isPaneLoading`, `settledSrcs`) the image is hidden behind `.media-spinner`, and a pane
    never shows a frame under another's name. `onImageSettled` passes over an event of a source the pane has already
    left (the image not `complete`: its new source is loading and fires its own). The zoom is applied on `load`, before
    the image shows. `preloadOnly` preloads the focused frame's neighbours and stops stale preloads, so a held arrow does
    not queue originals ahead of the frame on show, but leaves the focused frame's own preload running, since its pane
    takes the same request.
  - The pane's tag (`.pane-tag`) is in `.pane`, not on the image, so a zoom's transform leaves it in place. Both panes
    carry the bottom hairline, transparent on the unfocused one, so the images keep the same height as focus moves.
  - Pinning (`pinFocused`) replaces the pinned frame and moves focus to the next frame in the rail's order, or the
    previous at the end, so two frames stay on the stage. There is no unpinning by design: it would lose the comparison
    with no way back. Focusing the pinned frame shows it alone.
  - A pane's Recycle (`recycleFrame`) goes through `recycleFrames`, as a Bundle's does: Curation's recycle endpoint,
    then a read of the set again in `viewWithout(frameId)`. Focus moves to the next frame, never to the pinned one, and
    of two frames on the stage the one left becomes the pinned frame, so the frame coming in is on the right. Undo puts
    the frame back beside the one it was recycled from (the undo entry's `stage`), a Pick again if it was one
    (`viewAfterUndo` in `curation-stage.js`): the read after the recycling dropped it from the Picks, and Enter would
    otherwise recycle it.
  - The Loupe is `js/common/loupe.js` (`attachLoupe`, answering `{ refresh, toggleCentered, step, detach }`), which knows nothing of Curation.
    It maps the pointer through the image's bounding rect, which includes the zoom's transform, so it works on a zoomed
    stage, and draws with the image's `currentSrc` as the lens's background, so nothing is fetched. It writes only the
    lens's `data-level`, inline styles and `hidden`; `curation_set.css` has the rest. `watchStage` attaches it with the
    stage's `ResizeObserver`, `applyZoom` and `onImageSettled` (on `$nextTick`) refresh it, and `detachLoupe` detaches
    it on the next set and on close. A loading pane hides its lens (`.pane.loading .loupe`), which still holds the frame
    before until the new one's `load` redraws it. The level is one value for every frame (`loupeLevel`, a rung of
    `LOUPE_LEVELS`, 0.5 to 4 by halves, the first rung by default), remembered. The wheel over a pane steps it one rung
    per `WHEEL_STEP_PX` (100) of scroll it adds up (`wheelStepper`: lines and pages converted, the sum restarted on a turn
    of direction), so a trackpad's swipe or a free-spinning wheel climbs as far as it scrolls. The keyboard's way in: L
    shows the lens over the center of the focused frame's image (`toggleCentered`, `paintedCenter`), or hides it, off on
    each new set; it shows whenever the pointer is over no pane, and + (or =) and - step the level a rung (`step`), which
    does nothing while no lens shows. A
    level counts device pixels per original pixel, so "100%" is one original pixel per pixel of the display at any
    scaling: `lensPlacement` sizes the background in device pixels and puts the lens and the background's origin on
    their grid (`scripts/test-js/loupe.test.mjs`).
  - The Histogram strip is `includes/histogram` (styled by `static/css/includes/histogram.css`), the one markup the Edit
    panel and the style guide's specimen render too. Its parameters are Alpine expressions of the host component. The
    include binds `clippingBlink` and `toggleClippingBlink()` itself, so every component that renders it must provide
    both. No color is in the script: the strip draws from `--histogram-*` tokens.
  - The strip's data is the frame's, measured at import (`ImageMeasurement`), so it shows while the image loads. The
    rail item carries `data-histogram`, the Base64 of `Histogram.relativeBytes`: a byte per bin, 64 bins a channel in
    `HISTOGRAM_CHANNELS` order (luminance, red, green, blue), each bin over the tallest of all four channels
    (`HISTOGRAM_TALLEST`, 255), so they share one scale, and `data-histogram-peak`, that tallest bin's share of the
    pixels (`Histogram.peak`). It also carries `data-crushed-shadows` and `data-clipped-highlights`, the corners' stored
    fractions. A frame not measured carries none of them and gets `NO_PATHS`. `histogramOf` decodes a frame's paths
    through `common/histogram.js`'s `channelPaths` (shared with the Edit panel), on the scale of the taller of the two
    frames on the stage (`onSharedScale`), so a bin's height compares across the panes: the lower one is drawn lower, and
    a strip is drawn again as the frame beside it changes. The paths are cached by frame and the peak beside it, and
    cleared with the set.
  - H (`toggleHistogram`, `showsHistogram`, remembered) does nothing with no set on show. Hiding the strips turns the
    Clipping blink off, since the strip is its only switch, and hands focus to the shell when a strip held it.
  - The Clipping blink (`clippingBlink`) is one switch for the stage, off on every open and whenever the strips hide,
    and never stored. Its mask is read in the browser only while it is on, by `js/common/clipping.js`'s `readClipping`
    (shared with the Edit panel), after `$nextTick` so the decode never holds up the pane's paint. The image is resized
    to the measurement box and grayed as OpenCV's `BGR2GRAY` does, so the marks are close to what the stored fractions
    counted, not the same to the pixel. The levels and the box come from the set root's `data-clipped-level`,
    `data-crushed-level` and `data-measurement-box` (`ImageMeasurement`'s constants), so the client restates none.
  - Reads are cached by `currentSrc` in `clippingReads` (the promise while in flight, so a second draw awaits it), a new
    map for each set, so a read that finishes after its set has gone fills only a dead cache. It keeps the last
    `CLIPPING_READS_KEPT` (4), a byte per pixel of the measurement box each, so stepping back and forth reads nothing
    again and a long walk with the blink on holds no mask per frame it saw; a read dropped in flight is not put back. `drawClipping` paints only
    if the set, the pane's source and the blink still hold when the read is in. The canvas is laid out as the image is,
    and `applyZoom` writes the image's transform to both. Its colors are the canvas's computed `color` (blown) and
    `border-color` (crushed), read at each draw (`clippingColors`), so they follow the theme.
- **The face strip** (`#curationFaces`) is the main decision aid. A click on a crop zooms both panes to that Person's
  box, or back out (`zoomToPerson`, `applyZoom`, which runs again when an image loads or a pane resizes). A Face's box
  is in upright pixels while `asset.width` and `height` come from the file's header, so `zoomTransform` uses the
  displayed image's `naturalWidth` and `naturalHeight`.
- **The footer** and the pane captions are grids of `minmax(0, 1fr) auto minmax(max-content, 1fr)`, so the center stays
  at the true center and the right column never shrinks below its unwrapped buttons.
  - The center holds what `keepIds` answers: the Picks; with none and one frame on the stage, that frame; with none and
    two on the stage, nothing, so a frame on the stage is never recycled on a guess. With nothing to keep, the keep hint
    replaces Resolve, and Enter does nothing (`settle` refuses an empty list).
  - The album-or-Location note (`recycledInAlbumOrLocationNote`) says recycling takes the frames out and only Undo puts
    them back (a restore elsewhere does not). It is empty while nothing is to be kept, or it would count every frame. Its row shows whenever any frame of the set is in one (`hasFrameInAlbumOrLocation`) and holds one line
    while empty (`min-height: 1lh`), so a Pick does not shrink the panes mid-comparison; `contain: inline-size` keeps
    its text from widening the right column and moving the center.
- **The keys** are a `document` listener (`handleKey`) while Curation is the active host, so they keep working when the
  focused control leaves with a fragment. The key table is in Part 2 of `docs/curation-batch-detection.md` and in
  `handleKey`'s comment.
  - They are ignored in a text field (`isTextEditingTarget`) or with Ctrl, Cmd or Alt held.
  - `curationKeyOf` (`curation-input.js`) names a press. A letter is the one it types on a Latin layout, an accented one
    itself (Turkish F's "ı" is no R). A letter of another script (Cyrillic, Greek, Hebrew) is the one of its place on
    QWERTY (`event.code`), so the letter keys work there, but for a place that types ASCII punctuation, which stays that
    punctuation: Q is dead on Greek and Hebrew, and Dvorak's ";" is no Z.
  - Shift+1 and Shift+2 are told by `event.code`, since the symbol Shift types differs by layout. On AZERTY, where the
    digits are on the shifted level, that press types the digit and stays the Pick's key; only the button recycles
    there. "+" is the Loupe's whatever types it, Shift+1 on Swiss boards included, where only the buttons recycle the
    left frame. Shift with any other key does nothing (Shift+Enter does not resolve).
  - Only the arrows and the Loupe's + and - repeat when held, so a held key cannot resolve set after set or run through
    the queue. `handleKey`
    calls `preventDefault` on the arrows even while a set is resolved or read, so ↑ and ↓ never scroll the rail.
  - Enter or Space on a focused button or link presses that control. A pointer click hands focus back to the shell
    (`refocusAfterPointer`), so Enter resolves next.

- **The walk.** On the queue, opening reads the rows into the Sequence rail (`startQueue`) and requests one set's
  fragment at a time. A row is **open** or **done** (code and guide words, never shown). A row is done (`markDone`) once
  its set is resolved or kept, a Keep all that changed nothing included, or once its Sequence answers 204 when reached.
  A done row stays in place and the walk passes over it. Undo of an outcome opens its row again, and Start again opens
  every row (`doneIds` cleared), so a Sequence over the window, done for this walk, is offered again.
  - Every move goes to an open row (`openRowFrom`, `readQueueFrom`). A row that answers 204 becomes done and the move
    goes on in its direction. Only the move after an outcome (`nextSet`, `readSet`) wraps to the top; an N, P or click
    that finds nothing further stays on the set on show and its row. With no set on show (a move from the unread state,
    or its Try again meeting only rows that turned done) it reads on from the row it started at as after an outcome, so
    the walk never stays unread on a done row.
  - The end state comes only when every row is done: the count is read again, not awaited, and no row is current
    (`position` -1).
    `preloadNextSet` reads the next open row's set ahead, in the direction of the last move, and preloads its opening
    frames; the walk shows that fragment when it reaches the row (`readAhead.take`), so each set is rendered once: a
    move that reaches the row while its read is still on its way awaits that read rather than make another (a later
    move's abort of its signal ends the wait at once, as it aborts a read of its own), and a row
    read ahead as having too few frames left is done without a second read. A row already read ahead, or being read,
    is not read again, so the reads of the set on show after a recycling or an Undo add none. The fragment is shown
    only under `PRELOADED_SET_LIFETIME_MS` (a minute) old, and a write to its Sequence (an Undo that returns to it)
    drops it, as do Start again and closing; then the row is read as usual. The bookkeeping is
    `curation-read-ahead.js` (`createReadAhead`), DOM-free and tested by
    `scripts/test-js/curation-read-ahead.test.mjs`. Its image preloads stop when another set is read ahead, when it
    is dropped, and on close; once the walk shows the set, they pass to the set on show (`shownLoads`,
    `holdShownLoads`), since its panes bind their sources a tick later and take the same requests, and stop only when
    another set, or none, replaces it.

  **Latest move wins.** N, P and a row click are moves (`move`): the walk stands on the target row at once, so the
  rail's highlight moves before the read answers. Each queue read takes a token (`moveToken`), and `nextMoveToken`
  aborts the previous read (`AbortController`). An overtaken read drops its answer, shows nothing and reports nothing,
  so the last move is the set that opens, and no dead read holds a write up. The writes (Resolve, Keep all, Recycle,
  Undo, Try again, Start again) run through `exclusively`, which refuses to start while a move reads (`movesInFlight`);
  no move starts while a write runs (`isBusy`).

  **Remembered views.** Leaving a set by a move, or by an Undo that reads another set, saves `currentView()` under its
  Sequence (`rememberShownView`, `rememberedViews`): once as the move starts, so a failed read loses nothing, and again
  as the new set replaces it. The walk restores it on return, while Curation stays open. A done row's set is never
  remembered, a row going done forgets its view, and Start again forgets them all once the rows are in.

  A selection or a Sequence opened alone (`!isQueue`) has no rows and no next set: a Keep all that changes nothing
  closes Curation, a Resolve or a Keep all that changes something stays open on the report, and a recycling that leaves
  too few frames shows the too-few state.
- **The outcomes.** Resolve and Keep all post to `/api/curation/r/:repoId/resolve` (`settle`), a Sequence's set with
  its `sequenceId` (`shownSequenceId`, null for a selection), so the server leaves a frame that left the Sequence
  meanwhile where it went. Recycling a Bundle or a frame posts to `/api/curation/r/:repoId/recycle`, which recycles as
  the grid's Recycle does, then reads the set again. Each answers its `undo`, sealed on the server, which the client
  holds opaque.
  - Undo holds one entry: the last mutation, with the Sequence of the set it was made on (`shownSequenceId`). It reads
    that set again by its own ID wherever the walk has gone (`returnToSequence`), and the walk goes back to its row.
    When Start again has replaced the rows and the Sequence is in none, `loadQueueRows` reads them afresh, keeping the
    done marks of the rows still listed. The return and the read are one `reading`, so a failure in either shows the
    unread state and Try again runs both.
  - Every Undo posts the entry's `undo` to `/api/curation/r/:repoId/reopen`, which restores the frames the outcome
    recycled, puts them back in the albums and Locations they left, and, for a Resolve or a Keep all, puts its Picks back
    in their Sequences. A Resolve's or a Keep all's set opens as a new one; a recycled Bundle's or frame's set keeps the
    view. The frames recycled and the grid's removal on close are the answer's `recycled`, never the request's list.
    `reportRestore` (`assets/asset-actions.js`) reports the answer. A Keep all that changed nothing leaves the undo
    entry as it was.
- **The grid beneath** keeps its scroll position, and its selection is reset on every close, resolved or not, since a
  selection left standing would make the next one additive. `Const.events.curationClosed` carries what the session left
  changed, net of its undos (`recycledIds`, `clearedSequenceIds`); with nothing changed, nothing else moves. Otherwise
  `js/listeners/curation.js` takes the frames still recycled out through `removeAssetsFromGrid`, as the grid's own
  Recycle does, and calls `removeCurateButtons` on the cleared Sequences. Asset detail reopens unless another dialog has
  taken over or is taking over (`isModalActiveOrOpening`: one opened over Curation releases it a tick before it shows;
  `resumeAssetDetail`). After a search the close ran, it reopens once the new grid is in, through the asset's cell
  there; an asset past the new grid's first page has no cell and reopens with nowhere to step. Kept frames stay under their old header until
  the next search; grouped by Sequence a cleared Pick now matches under No sequence, and that page brings no second cell
  of it (**Infinite scroll + lazy load**). Closing runs the search again instead when the cells cannot tell the counts: on the map
  layout, which has none (the store's `showsMap()`, false for any search with a description, whatever layout the store
  keeps); when a recycled frame has no cell, as a walk of the queue leaves most, since the total and its group's count
  drop only for cells; with Curate own alone, whose Curate buttons count the account's own frames, which no
  header's count does; and when the session's outcome is unknown (`searchesAgain`: a write was out at the close, or
  gave up), which refreshes the counts too, since no `curationChanged` told them of it.
- **The counts.** `Const.events.curationChanged` follows each Resolve, Keep all, recycling and Undo, and runs
  `refreshCounts` (see **Nav refresh**), which includes the `sequencesToCurate` store. A move of the walk announces
  nothing. The store is also refreshed when the Triage results render (`js/fragments/search-results.js`), when Curation
  opens and when its queue runs out.
- **The styles** are `static/css/htmx/curation.css` (the host, which fills the window, the shell's columns and the
  Sequence rail's frame), `curation_set.css` (the set) and `curation_queue.css` (the rail's rows); their size tokens
  (`--curation-*`, `--histogram-height`) are in `core.css`. The style guide's Badges & states section holds the notice,
  the chip, a Bundle's row with its marks and the rail's rows, and its usage note covers the pane's tag and the keep
  hint, whose rules apply only inside the set (see **Style guide**).

**Metadata field visibility** — Fields default to `display:none`. Use `window.ctx.addGridMetadataField(name)` /
`removeGridMetadataField(name)`, which change the reactive `gridMetadataFields` set and persist it to `localStorage`.
One reactive effect per displayed grid (`js/search-results/metadata-visibility.js`) keeps one `show-<field>` class per
visible field on `#assets`, and `static/css/includes/search_results.css` shows the matching `.metadata > .<field>` rows:
no per-cell work, nothing to re-apply for appended pages. A new field needs its class added to both lists of rules
there: the one that opens every cell's strip and the one that shows its row. Two fields have rules of their own instead,
as their rows are flex rows, not blocks, and an asset can have none to show: the TODO row's (`triageTodos`) opens only a
strip that holds a row (`:has(> .triageTodos)`), and the folder path's (`folderPath`) only one whose row is not `hidden`
(`:has(> .folderPath:not([hidden]))`). So with either alone, an asset with nothing to show has no empty strip. A strip
starts at the top of its place under the thumbnail (`align-self: start`; the cell centers the thumbnail alone), so the
strips of a row of cells start level, whatever rows each has. What `localStorage` keeps is
`search-results/metadata-fields.js`'s to read and write: the list of the fields shown
(`Const.localStore.gridMetadataFields`), and for the TODO row's alone an opt-out of its own (`hideTriageTodos`), so it
is on until turned off (**TODO row**).

**Folder path row** — After its file name each grid cell has the path of its asset's folder (`includes/folder_path_row`), in
Browse, Triage and the Trash, where it is the folder a restore puts the asset back in, deleted or not. The "Folder Path"
switch of View settings shows it, off until turned on.

```html
<div class="folderPath" title="Family › 2024 › Lisbon">
    <i class="fas fa-folder" aria-hidden="true"></i><span class="visually-hidden">Folder: <span class="spoken">Family › 2024 › Lisbon</span></span>
    <span class="path" aria-hidden="true"><span class="ancestors">Family › 2024</span><span class="name"> › Lisbon</span></span>
</div>
```

- A folder icon stands where the other fields have a label, plain for a Triaged folder too, whose cell has its "TRIAGE"
  marker. A screen reader hears "Folder:" instead.
- In an External folder, at any depth, it is that folder's icon with the eye (`.external-icon`), slashed while the External
  folder is unavailable, and a screen reader hears "External folder:".
- A long path is cut in the folders above (`.ancestors`), which shrink to nothing before the folder's own name (`.name`) is
  cut, at its end. The separator before the own name is part of `.name`, so it shows when the names above are gone. The
  whole path is the row's `title`, cut or not, and `.spoken` has it in one piece for a screen reader and the clipboard,
  since the two visible parts are boxes of a flex row, which read and copy as a line each.
- An asset in no folder, or at the top level, has the row too, `hidden` and with nothing in it. So a move into a folder
  fills a row that is there, and no script builds markup of its own.
- The look is in `static/css/includes/search_results.css`, and the style guide's Badges & states holds the specimens: a path
  that fits, one that is cut and one whose own name is, and those of External assets.

The server renders the rows with the page (**Folder paths** in `altitude/AGENTS.md`). After that the page keeps them current
with no request of its own (`js/search-results/folder-paths.js`), since it reads the whole folder tree after everything it
does that changes a path:

- `assetsMoved` (**Nav refresh**) puts the destination in `data-folder-id` on every cell the moved assets still have
  (`setFolderOf`). A Location grouping's cells of one asset all take it. Those of an External asset, which no move takes,
  keep the folder they have.
- `js/common/folder-tree.js` hands every tree it reads to `showFolderPaths`, from a reload and from a count refresh, once no
  later read has taken its place (**Folder tree expansion and viewed scope**, **Folder asset counts**). The path of every
  loaded cell whose folder the tree lists is written from it, and the row of one at the top level is emptied and hidden.
- A folder the tree leaves out (one just deleted, a Triaged one while Browse hides the triaged items) leaves its cells as
  they are. So does a tree read while an asset is in no folder: its row stays hidden.
- It runs with the field off too, so turning the field on reads nothing.
- A row that has the path already is not written to, as nearly all are when a tree is read for its counts.
- A row that comes or goes changes its cell's height, so the cells on screen are kept where they are
  (`keepingGridViewport`).
- Names are written as text, never as markup. The separator is `Const.pathSeparator`, the client's one copy of the server's
  `NamedPath.SEPARATOR`, which the Move to folder dialog and the map's pins write too.

Some changes do not show at once:

- A rename or a move of a folder made elsewhere (another browser tab, another account), or answered once another explorer
  tab is on show, shows with the next tree read.
- Results the server rendered before a rename or a move of a folder can land after the tree read that follows it. Their
  cells have the old path until the next tree read or search.
- An asset moved elsewhere keeps its old folder in its cell's `data-folder-id`, so a tree read gives it that folder's path
  again. Its new one shows with the next search.
- A move of everything a search matched that ends after the user has selected something on other results leaves those as
  they are (**Batch op confirmation**): the page cannot name the assets it moved, so a cell of one keeps its old path until
  the next search.

**The badge of an External asset** — The thumbnail of every External asset has an eye at its top left (`.external-badge`,
`includes/external_badge`), in every result: the grid, flat or grouped, an album, a Person, a Location and the crowded-pin
panel. The Trash holds none. It is the eye of the External folder's glyph, drawn by the same rule of `core.css`, on a solid disc
with a shadow, so it reads over a light picture and a dark one. It takes no pointer, so a click on it is one on the image. A
screen reader hears "External asset".

- It is slashed (`.unavailable`) while the original cannot be read: the External folder is unavailable, or the last scan did not
  find this file. ", original unavailable" is spoken then. The icon of the path row is slashed for the folder alone.
- A paused External folder slashes nothing, also where its directory is away: nobody looks at it, so its status is "paused".
- The server tells both with the page of results, in one statement (**Folder paths** in `altitude/AGENTS.md`). A cell of an
  External asset has `data-is-external`, and `data-is-original-gone` where its own file was gone.
- After that the cells follow the folder tree, with no request of their own (`writeEyes`, `js/search-results/folder-paths.js`),
  since the tree has the status of each External folder. It says nothing of single files: a badge slashed for its own file stays
  so until the next search.

The style guide's Badges & states holds it in its three states. Tests: `SearchResultsControllerTests` (the cells of every view,
and the statements of a page), `folder-paths.test.mjs` (what the cells do after it).

**Login page** — `login.scala.html` (`GET /login` and a refused `POST /login`, `SessionController`) is a plain form
post: no htmx, no page module, no nav; `header_common` gives it the remembered theme, `static/css/pages/login.css` its
look. "Email or username" takes either. A refused login answers 401 with the page again: one error, `LOGIN_FAILED`,
whatever refused it, so it never reveals whether the account exists or is deactivated; the login as typed, focus on the
password, the `redirect` kept, never the password. Server side: altitude/AGENTS.md **Login and the token**.

**Settings screen** — `settings.scala.html` (`/settings/r/:repoId`, Admin only) is a nav page as **Template Layout**
describes (`current` is `Const.NavEntry.SETTINGS`). Its module `js/settings-page.js` calls `startNavPage()`, registers
the save listener (`js/listeners/settings.js`: "Settings saved" on `SETTINGS_SAVED_EVENT`) and owns Reset. The routes,
the JSON parsing, validation, what a save writes, the restart notice and the `import.parallelism` note are the server's:
altitude/AGENTS.md **Settings**.

- `main` holds one form, `htmx/settings_form.scala.html` (`#settingsForm`), the page's and its save's answer alike. It
  swaps itself (`hx-target="this"`, `hx-swap="outerHTML settle:0"`), posts JSON (`hx-json-enc`) and declares
  `SETTINGS_SAVED_EVENT`. A failed validation is a validation replacement (**Event Flow**), so no success event fires.
- One section per Setting group. An input's `name` is the Setting's name, its `id` is `field-<name>`; a Flag is a
  checkbox with `value="true"`, anything else a text input.
- Reset (`data-app-reset-setting`) is one delegated click listener, so it survives the form's swap. It fills the field
  from the row's `data-setting-default` (`Const.attributes.settingDefault`), checks or unchecks a checkbox, and clears a
  text input's `error` class. Nothing is written until Save.
- The page (`static/css/pages/settings.css`, scoped to `body.settings`) is laid out as Users is: at most
  `--settings-page-max-width` wide, centered, with the same padding.
- The form (`static/css/htmx/settings_form.css`, scoped to `#settingsForm`):
  - A hairline parts the sections. A section is a grid of two columns, the labels' (`--settings-label-width`) and the
    controls'; `.setting` is `display: contents`, so the fields of every section start on one line, and a label sits on
    its field's baseline.
  - A field is as wide as what it holds: the template marks a Decimal's or an Integer's row `number`
    (`--settings-field-width`), and any other field takes `--settings-wide-field-width`. Reset follows the field's
    track, so a Flag's, whose checkbox starts that track, lines up with a text field's. Both tracks shrink in a narrow
    window.
  - The lines under a field (the restart notice, the note, the help) are at most `--settings-help-max-width` wide and
    break anywhere, since a default shown there can be one long word.
  - Save is in `.actions`, the form's last child, which sticks to the bottom of the window; the button is centered in it,
    `--settings-save-width` wide. The inputs and Resets carry a `scroll-margin-bottom` taller than that bar, or Tab
    would leave the focused one behind it.

**Import page** — `pipeline.scala.html` (`/pipeline/r/:repoId`, for a holder of Import) is a nav page as **Template
Layout** describes. Its module `js/upload-form-page.js` registers `importUploads` and `watchFolderForm` before
`startNavPage()`, then the history's live updates and the Watch folders' re-reads. Server side: altitude/AGENTS.md
**Uploads**, **Import history and the status feed** and **Watch folders**.

Layout (`pages/pipeline.css`, scoped to `body.pipeline`): two columns, 5 : 7, `#importSources` (the upload sections,
`includes/upload_sections`, then `#watchFolders`) and `#importHistory`, wrapping sources first. `main` is
`min(100%, 100vw)` wide, so the columns stack by the window's width even under a nav wider than the window.

The upload sections are the `importUploads` component (`js/alpine/components/import-uploads.js`) on their root: File
upload and Folder upload, each a drop zone holding its picker button (the folder picker is `webkitdirectory`).

- For a holder of Organize, each section has a two-way `.toggle-group`: "To Triage", or "Skip Triage" / "Keep folder
  structure", which shows a destination folder field. That field is the advanced search panel's Folder field
  (`filterCombobox`, **Advanced search panel**) inside `.search-panel.destination` (`display: contents`), offered the
  empty folders too (`picksDestination`, **Advanced search panel fragments**); the component reads the folder from the
  field's `change`. The option on with no folder chosen shows an error under the
  field and uploads nothing. Without Organize there is no option and every upload goes to Triage.
- What is sent, under which path, is `js/import/chosen-files.js`. File upload sends every file under its bare name, the
  files of a dropped folder too. Folder upload sends each file under its path: a single folder, chosen or dropped, is
  the top, so its name is the Import's and no part of the paths; a drop of several items is its own top (each folder a
  folder of its name under the destination, the Import named "N folders"). Dropped directories are walked with
  `webkitGetAsEntry`, their entries read in batches until a batch is empty.
- The ignored names are the server's list (`IgnoredFiles`, on the root as `data-app-ignored-files`). A file or a
  directory under such a name, and an empty file, are left out before anything is sent. The one folder chosen, or
  dropped alone, is taken whatever its name: it is the folder the user named, as a Watch folder's directory is on the
  server. Of several dropped items each is held to the list.
- The root takes every `dragover` and `drop` of the window, so a file dropped beside a zone does not open in the tab.

One upload runs at a time (`js/import/upload-run.js`, the axios client, no htmx). It opens the Import
(`data-app-imports-url`) with `expectedFiles` (the ignored files already left out; the history counts these as
remaining), sends one request per file, three at a time, and closes the Import.

- No answer or a 5xx: two retries, after 1 s and 3 s, then the page has the server record the file as failed and goes
  on. A file answered as failed, or refused with a 400, is not sent again. Any other refusal ends the upload.
- Cancel stops the sending and closes the Import; leaving the page closes it by a `pagehide` beacon.
- While it runs, both sections take nothing (controls disabled, destination fields inert, zones `.waiting`). Its
  outcome is a `.notice` in its section (`.warning` when files failed or were not sent); a failure to start, and a
  refusal that ended it, go to the snackbar in the server's words.

The **Import history** (`htmx/import_history`, `static/css/htmx/import_history.css`; read again from
`GET /htmx/import/r/:repoId/history?shown=`) is a timeline of `li.import[data-import-id]`, "In progress" above
"Earlier". An entry is its header (the glyph of its kind, title `includes/import_title`), its status (`includes/import_status`,
`static/css/includes/import_status.css`) and a `<details>` ("Files") hosting its files. Both includes take the Import as
a parameter and read no request context, since the status feed's actor renders them too.

- The status bar has one segment per outcome, its flex factor (`--files`) the outcome's file count; the remaining files
  are the bare track, striped while in progress. The remaining count (`Import.remaining`) includes the files an upload
  or a scan said it would deliver and has not yet, so the bar fills as files settle, not as they arrive.
- An outcome's color is declared once, by its class (`pages/pipeline.css`, under `#importHistory`: `--outcome-color` and
  its tint `--outcome-fill`), on whatever it marks; the bar's imported segment alone is the accent. `duplicate` reads
  "already in the Library" (`ImportOutcome.label`).
- "Show earlier Imports" and the files' "Show more" step up to `Const.ImportHistory`'s limits.
- An Import's files (`htmx/import_files`, `GET /htmx/import/r/:repoId/imports/:importId/files?outcome=&shown=`): an
  imported file links to its asset in a new tab, since leaving the page ends an upload.

`js/import-status.js` keeps the history live with no Alpine component (its module header has the detail):

- A feed message replaces an Import's status, and its title out of band. A status of an Import the page does not show
  is dropped and the history read again; so is the history after a status that says the Import closed (it moves to
  "Earlier") and when the feed opens again after it was lost. An Import whose files are shown has them read again with
  each of its statuses.
- Every re-readable part (the history's list, each Import's files, the Watch folders' cards) carries its route in
  `data-app-view-url` and is read through one request sequence per part (`readAgain` and `request`, `htmx.ajax`
  replacing the part): one request at a time. A control's `data-app-view` (filter chip, "Show more", "Show earlier
  Imports") names the view it asks for. What is asked for meanwhile is read once the request on its way has answered,
  so a view the user picked is never undone by a read that began before the click. A new reader of these parts goes
  through `readAgain`.
- The `<details>` are `hx-preserve`, so a re-read leaves an expanded Import open with its filter and files (moved, not
  rebuilt: its scroll state survives where the browser has `moveBefore`). The script scrolls the page by as much as the
  expanded Import in view moved, so it stays put on screen.
- The upload sections announce nothing to the history: the uploader's page learns of its own Import from the feed, as
  every other page does.

The **Watch folders** (`#watchFolders`; the cards are `htmx/watch_folders`, `static/css/htmx/watch_folders.css`, read
again from `GET /htmx/watch-folders/r/:repoId/list`) are a grid of cards, one per Watch folder. An Admin gets "Add Watch
folder" (`#addWatchFolderBtn`) and each card's actions; anyone else reads the cards alone.

- An Admin's card has "Scan now" (disabled when paused) and a ⋯ menu (`includes/menu_ctrl`, as on the Users page's
  account cards): Pause or Resume, Retry failed, Edit…, Remove…. Scan now, Pause, Resume and Retry failed are direct
  `PUT`s naming the Watch folder in JSON, `hx-swap="none"`, declaring `WATCH_FOLDERS_CHANGED_EVENT` with the snackbar's
  message. A refused scan (paused, destination in the Trash) is a 409, shown in the server's words.
- The last line of a card counts what was imported, and says of a Watch folder that deletes imported files that it does, or,
  while that cannot be told, that it keeps them while an External folder may have them (`WatchFolderCard.isKeeping`,
  **Deletion** in altitude/AGENTS.md). It names no External folder: the cards are every holder of Import's to read.
- `js/import/watch-folders.js` reads the cards again, through `readAgain`, on `Const.events.watchFoldersChanged`, and
  shows its `detail.message` when there is one. An Admin's action on the page announces it with a message; the status
  feed's `{"watchFolders": true}` announces it with none, for any change the server tells of. The read replaces the
  cards, and with them an open ⋯ menu and the trigger an open popover dialog is anchored to, so it waits while either
  is open and looks again every second.

The **Watch folder dialog** (`htmx/watch_folder_form`, `static/css/htmx/watch_folder_form.css`; Add Watch folder and
Edit…, in the general modal host) has three fieldsets: Source, Destination (the "Keep folder structure" switch, then the
same destination field as the upload sections) and After import (the "Delete imported files" switch, then a red
`.notice.deletion`, `includes/watch_folder_deletion_notice`, with the number of files in the folder now, what is
deleted and what stays). The Watch folder imports as the Admin who saves it.

- `watchFolderForm` (`js/alpine/components/watch-folder-form.js`) holds the two switches (`button[role="switch"]`
  beside a hidden input), starting from `data-app-keeps-structure` and `data-app-deletes-imported`. It asks
  `data-app-notice-url` for the notice when deletion is switched on and when the path changes while it is on, through
  the axios client, not htmx: an htmx request from inside a dialog is a dialog operation, whose success closes it. Only
  the latest asking's answer is shown. No switch saves.
- The form posts JSON (`POST …/add`, or `PUT …/edit` with the ID in a hidden input). A refused field comes back as the
  form with the values submitted; an edit's title names the Watch folder as stored. A save declares
  `WATCH_FOLDERS_CHANGED_EVENT`.
- Remove… is a popover dialog below the card's ⋯ (`htmx/remove_watch_folder_dialog`) saying what stays (the files on
  the server, what was imported); initial focus on the close control (**Modals**).
- Both dialogs return focus to `#addWatchFolderBtn`, which is outside the cards and survives their re-read.

**Users page** — `users.scala.html` (`/users/r/:repoId`, `UsersController`, `requireAccountCreator`, so it opens from
every Library the account sees) is a nav page as **Template Layout** describes (`current` is `Const.NavEntry.USERS`).
Its module `js/users-page.js` registers `usersPage`, `accountForm` and `passwordField` before `startNavPage()`. Styles:
`static/css/pages/users.css`. Routes, the ceiling, the start tab and every server rule: altitude/AGENTS.md
**The Users page**.

- `main#users` is the `usersPage` component (`js/alpine/components/users-page.js`): the tab and the filter text. Both
  live above `#accounts`, so a reload of the cards keeps them. Add User (`#addUserBtn`) requests the Add User modal into
  the general modal host.
- `htmx/user_accounts` (`#accounts`, `GET /htmx/users/r/:repoId/accounts`) is a `.toggle-group` of Admins, Users and
  Guests, then one section per tab (`x-show`). The first tab comes from `#accounts`' `data-app-start-tab`.
- The filter makes no request. Each card carries its name, username and email in `data-app-filter-text`, and
  `shows($el)` compares it under the server's name fold (`partialMatchKey`, `common/name-key.js`).
- After every change the page makes, the dialogs and menu entries declare `ACCOUNTS_CHANGED_EVENT`.
  `listeners/account.js` shows the server's message and swaps `#accounts` from `main`'s `data-app-accounts-url`.
- A card's Libraries are `includes/account_libraries`, shared with the account info dialog.
- An Admin sees a ⋯ menu per card (`includes/menu_ctrl`, `#accountMenuBtn-<id>` opening `#accountMenu-<id>`): Edit…
  (the general modal host); Set password… (a popover dialog, `htmx/set_password_dialog`); Deactivate or Reactivate, a
  direct `PUT` (`hx-json-enc`, the ID in `hx-vals`; a refusal is a 409 with the server's reason) that declares the
  success event itself and closes the menu (`handleActionClick`); Delete… (a popover dialog,
  `htmx/delete_account_dialog`, naming how many assets move to the Admin; a destructive `.action-button.error`, initial
  focus on the close control, **Modals**). The Admin's own card has neither Deactivate nor Delete. Anyone else's cards
  have no menu.

The **Add User modal** (`htmx/account_form`, `#accountForm`, also the edit form) is a `modal` fragment of the general
host (`#modalContent:has(#accountForm)` sets its width). Its body (`.account-form-body`) scrolls while the actions stay
in view.

- The edit form is titled by the name as stored, whatever a refused save typed, carries the account's ID and the state
  it was opened over in hidden inputs, and has no password. A save over a change made since it opened comes back with
  `ACCOUNT_CHANGED` above the actions.
- To add, Password (with Generate, 20 characters from `crypto.getRandomValues`, and Show; `includes/password_field`)
  and Confirm password sit in one `passwordField` element (`.password-fields`, `display: contents`, so each stays a row
  of the form's grid): Generate fills both and Show shows both. The Set password dialog's form is that component's
  element itself. A mismatch comes back under Confirm (`PASSWORDS_DO_NOT_MATCH`, `Api.Field.User.PASSWORD2`), refused by
  the route before the service, beside every other field's error, with both passwords kept.
- The account type is a row of `.type-card` radios, only the types the creator may create. For an Admin creator, the
  Create Libraries switch (a User's) and the new-Library grant's switch and Permission chips (a User's; a Guest's grant
  is access alone) follow, each a `.switch` with a bound hidden input, disabled where the type may not have it.

The **Permission matrix** is a table under a sticky header: one row per Library the creator may give access to (the
access checkbox, `libraryIds`, its name, an All button), one column per Permission in `Permission`'s order (its header
a button). A cell is a checkbox (`permissions`, "<Library ID>:<Permission>") where the creator holds that Permission
there, and empty elsewhere; a Library or Permission above the creator's ceiling is not rendered at all.

- `accountForm` (`js/alpine/components/account-form.js`) starts from the JSON in `data-app-account-form` (the values,
  the ceiling, and `preset`, `AccountForm.PRESET`: Import and Curate own, which a User given a Library starts with, and
  which the new-Library chips start from while that switch is off). It runs the matrix's toggles with no request; its
  module header lists them.
- The inputs follow the state through bindings, and what may not be sent is disabled, so the browser leaves it out of
  the form: a Guest's Permissions (the `.guest` class hides the columns), an Admin's whole matrix (a notice in its
  place), a row the type may not be given (also hidden), and an unchecked Library once `maxLibraries` are checked (a
  note names the bound). The server holds every rule again.
- The form posts JSON to `POST /htmx/users/r/:repoId/add` or `PUT …/edit`. A refused field is a validation replacement
  with the values kept (the type's error under the cards, the Libraries' under the matrix); a save answers the success
  detail's message.

**Setup background** — `setup.scala.html` (`/setup`, `SetupController`; the index redirects here until the repository
exists) runs a full-screen animated scene, a top-down jet over clouds and farmland, behind the setup form.

Page and CSS (`static/css/pages/setup.css`):

- `<canvas id="setupBackground">` is the body's first element, fixed over the viewport at `z-index: -1` (below every
  element, so the rest of the markup is untouched), `pointer-events: none`, and `opacity: 0` fading in on `.ready`
  (`transition: none` under reduced motion), so the form never sits on a blank canvas.
- The form's container (`:where(body.setup) main > div`) is a frosted card: a radial gradient of `--setup-form-base`,
  opaque at the center, transparent at the corners, over `backdrop-filter`. Its 6px radius and the blur are literals (a
  radius and a blur, not spacings). No top bar; the footer drops its background, so the scenery runs under it.
- The palette is the page's own (the carve-out in **Do**): the scene's `--setup-background-*` and the form's
  `--setup-form-*` tokens, declared at the top of `pages/setup.css`. `static/css/htmx/setup_form.css` styles the form
  from the `--setup-form-*` tokens alone. Left out of the style guide's scan, the palette is on no card and in no audit.
  Its only core tokens are the spacing steps, `--text-shadow`, and the error box's `--theme-neutral-2`, `--error-color`
  and `--theme-neutral-4`.

Page side: `js/setup-page.js` only calls `startSetupBackground(canvas)` of `js/setup-background/setup-background.js`;
the form submits through htmx and `json-enc.js`, loaded as plain scripts.

- Without `canvas.transferControlToOffscreen` it returns at once. There is no fallback: the canvas stays empty.
- It resolves the palette on the page, since a Worker has no stylesheet (`resolvePalette`: the `--setup-background-*`
  tokens, and `--error-color`, `--success-color` and `--theme-neutral-4` for the lights). Each token is set as the
  canvas's inline `color`, read back computed, painted into a 1 × 1 scratch context and read with `getImageData`, so it
  reaches the Worker as sRGB `[r, g, b]` (0–255) whatever form the browser computes; the Worker applies its own alphas.
- It starts the module Worker (`new URL("./setup-background-worker.js", import.meta.url)`, `{ type: "module" }`) and
  posts `init` with the canvas transferred. A Worker that does not load (file missing, no module Workers) or throws
  fires `error`: the page logs one line naming the feature and does nothing else, so the canvas stays transparent.

Every message is a plain object with a `type`:

| Direction | Message | Fields | When |
|---|---|---|---|
| page → Worker | `init` | `canvas` (the transferred OffscreenCanvas), `width`, `height`, `dpr`, `palette`, `reduced`, `hidden` (`document.hidden`: a page opened in a background tab draws its first frame and waits to be shown) | once, on start |
| page → Worker | `resize` | `width`, `height`, `dpr` | a `ResizeObserver` on the canvas (the entry's `contentRect`, CSS px; its first notification repeats `init`'s size), and a change of `devicePixelRatio`, caught by a `matchMedia("(resolution: …dppx)")` query for the current ratio, re-armed for the new one each time it fires |
| page → Worker | `visible` | `hidden` (`document.hidden`) | `document`'s `visibilitychange` |
| page → Worker | `motion` | `reduced` | the `(prefers-reduced-motion: reduce)` query's `change` |
| Worker → page | `ready` | none | after the Worker's first frame is drawn; the page adds `.ready` to the canvas, which fades it in |

The scene is the Worker's, `js/setup-background/setup-background-worker.js` (the fields' textures are
`setup-background-textures.js`; sizes, speeds and timings are the constants at the Worker's top). What keeps it cheap
and correct:

- It draws in CSS px. The bitmap is `width × dpr` by `height × dpr` with `dpr` capped at 2, so a 3× phone does not
  triple the fill rate. The context is opaque (`alpha: false`), as the field-edge fill covers it every frame.
- The clock is `requestAnimationFrame` (a Worker owning an OffscreenCanvas has it). A frame advances the scene by
  `min(timestamp − last, 100 ms)`, so a resumed tab or a stalled frame moves it one short step. At most one frame
  handle is pending: a start requests one only when none is, a stop cancels it.
- On `init` it sizes the bitmap, generates the scene, draws the first frame synchronously (the fade-in waits on
  `ready`, and a hidden document gets no frame callbacks), posts `ready`, then starts the loop unless `reduced` or
  `hidden`.
- `visible { hidden: true }` cancels the pending frame; `hidden: false` resets the clock, so nothing jumps, and starts
  the loop unless `reduced`. `motion` does the same for `reduced`; `reduced: true` leaves the last frame as the still.
- A `resize` equal to the current size and ratio is a no-op (the observer's first notification is one). A new ratio
  alone resizes the bitmap; a new size also refits the scene. Either draws one frame at once, since sizing the bitmap
  clears it and the blank would reach the page before the next frame.
- The scene is random and never repeats: ground blocks and clouds that pass the bottom edge are dropped, and new ones
  are generated above the top. On resize the ground is regenerated only when the width grows (its roads and cells are
  cut for the width); otherwise blocks are dropped or added as the height asks. A resize leaves the clouds in place.
- A vehicle belongs to a block, its position relative to the block, so the ground's scroll moves it for nothing.
  Vehicles are stepped after the blocks are recycled, and one that changed block moves to its new block once every
  block has been stepped, so none is stepped twice in a frame.
- No frame builds a gradient: a cloud circle's gradient and a lamp's glow are built once at the origin and drawn under
  a translate. No `ctx.filter` (slow in Safari). The jet's `Path2D`s are built once in units of its length and drawn
  under a scale, so one builder serves both its sizes.
- Draw order: field-edge fill → each block's cells, roads, vehicles → cloud shadows → clouds → jet → lights.

**Explorer dock** — The main page (`index.scala.html`, `static/css/pages/index.css`) is a grid of three areas,
`explorer`, `gutter` and `content`. Its shape is the **Dock side**: where the explorer sits against the results
(`left`, `right`, `top`, `bottom`), written on `<html>` as `data-dock-side`, with the explorer's share of the axis in
`--explorer-share`. `index.css` has one grid rule per side.

- **Minimums.** `--explorer-min-width`, `--explorer-min-height`, `--content-min-width` and `--content-min-height`
  (`core.css`) are registered with `@property` as lengths, so the script reads them in px. Across the width the
  explorer's minimum is its header's `min-content` (the tabs and the Dock side menu in full), floored by
  `--explorer-min-width`. This holds only because `#explorerPanelContent` has `contain: inline-size` and the Triage
  summary's sentences wrap, so neither adds width. The script measures the same width for the divider's bounds
  (`headerMinContentWidth`).
- **Trash bin.** The results alone: `main:has(> #content.trashbin)` hides the explorer and the divider, and
  `initExplorerDock(view)` returns at once.
- **Default and state.** Until this browser has a pick, the side follows the viewport (portrait: bottom, else left) and
  a rotation re-docks it; a pick holds from then on. The state is per browser under `Const.localStore.explorerDock`,
  `{ side?, widthShare, heightShare }`: one share per axis (defaults 25 % and 35 %), so a switch within an axis keeps
  the size.
- **No layout shift.** `static/js/explorer-dock-boot.js`, a plain blocking script in the head (key in `data-key`),
  writes the side and the share on `<html>` before the first paint. It cannot import, so it repeats the sides and the
  default shares of `js/common/explorer-dock.js`: change them in both.
- **Ownership.** `js/common/explorer-dock.js` (`initExplorerDock(view)`, called by the page script) owns the side and
  the share after the first paint. The mechanics are `js/common/dock.js`'s `createDock`, whose header documents every
  option, the divider's drag and keys included. Three docks are made from it: the explorer's, the Detail panel's
  (**Detail panel**) and the Edit panel's, which passes `followSide` in place of a pick attribute, so it remembers no
  side and has no Dock side menu (**Edit panel**).
- **Side changes.** A click on any `[data-app-dock-side]` on the page is a pick. Every side change, by a pick or by the
  viewport, dispatches `Const.events.dockSideChanged` on `document.body` with `detail.side`. Whatever lays itself out
  by the side listens to it: the People tab's Split view rebuilds its Split.js instance on the new axis
  (**People tab**).

The pick is the **Dock side menu**, `#dockSideMenuHost`, at the end of `#explorerHeader` (a grid: the tab list in the
`1fr` column, the menu in the `auto` one). It is
a compact choice menu (**Context menus**) whose options carry `data-app-dock-side` and a glyph from the sprite
`includes/dock_glyphs` (included by `index.scala.html` and the style guide). `dock.js` (`syncDockControl`) checks the
effective side's option and gives the trigger its glyph and label on init and on every change.

The divider, `#explorerDivider` (`role="separator"`), is a `.divider` of `core.css`, the one drawing of a draggable
divider, which the People panes' Split.js gutter wears too. Its orientation is its class, `.vertical` or `.horizontal`;
a divider with neither (the explorer's) follows `html[data-dock-side]`, so it is laid out before any script runs.

- The remembered share is the user's own, bounded only when the user sets it. The laid-out share is bounded again on
  every write and on `resize`, so a visit in a small window never narrows what a wide one remembered.
- The dock fires no resize event. Whatever reacts to the explorer's size observes it itself: the context menus close
  through their `ResizeObserver` on `#explorer`, and the map and the sticky offsets have their own.

The style guide's Panels & layout section shows the divider in both orientations.

**Advanced search panel** — The panel that combines the filters of one search: a description, the Search text, one
folder, people, Locations, and the Date Taken and Date Imported ranges. For the routes and what a search takes see
`../AGENTS.md`, **Advanced search panel**, and **Describe search** for a description. It is the second inline dialog in
a popover panel after View settings: a form that stays in its panel until Search or a dismissal. Its fields, in order:
Describe, Keywords, Folder, People, Locations, Date Taken, Date Imported. **Keywords** labels the Search text's field
here and the remove control of the Search text's chip in a filtered search's title (**Results title**), and nothing
else: the parameter is `q`, and the code, its comments, the guides and the server's messages say Search text
(`CONTEXT.md`).

- **Host.** `includes/nav` renders, in the `.search` cell, `#searchPanel` (a native `<dialog popover="auto">`, empty
  until it opens) and the filter button in the quick search form (`.filters`, `popovertarget="searchPanel"`). The
  browser owns its visibility; CSS anchor positioning places it under the form (`--search-form`, scoped to the cell by
  `anchor-scope` because the style guide holds a second nav). Both are `hx-preserve`, so a nav reload keeps the open
  panel (**Nav refresh**). `bindSearchPanel()` (`js/search-results/search-panel.js`) binds the host once, from
  `FrontendApp.start()` and from `startNavPage()`.
- **Load on open.** Every opening empties the panel and reads its form from `data-panel-url`
  (`GET /htmx/search/r/:repoId/panel`). It listens to `beforetoggle`, which fires for each opening, where `toggle`
  coalesces a fast close and reopen. The request carries the filters in force (`searchParams.filters()`; none without a
  store), so the server names the chips, the quick search input's text as `q`, and the `view` and `triaged` of the
  search the panel will run (`pickOfPanelSearch`): in Triage the Triage view; in Browse the repository view with the
  triage filter in force; anywhere else the repository view with the remembered choice, the tab's or the browser's
  (`rememberedTriaged`), for a member alone (`context.seesTriaged()`), since a Guest is refused the filter. A folder's
  Search here is Triage's from Triage, as any opening there is.

  The read goes through the axios client, not htmx, so only the latest opening's answer is put in; a failure is an
  error snackbar and closes the panel. The panel is invisible while empty (`.search-panel:empty`). Focus goes to
  Describe with the caret after its text (`focusAtEnd`), so typing adds to a description in force. Closing empties the
  panel, which removes its components with their listeners and calendars, and drops what was changed and not searched.

  `openSearchPanel(filters)` opens it from a script with `filters` laid over the ones in force, or reloads an open
  panel: a folder's Search here passes `{ folderId }` (**Context menus**), a filtered search's Edit nothing (**Results
  title**). A closing panel returns focus to what had it at opening. A menu entry is gone by then (the opening closed
  its menu), so with focus inside another popover `openSearchPanel` first moves it to the filter button.
- **Search in.** The form's first row, a member's alone: a toggle group picking the assets the search covers. It adds no
  parameter: a pick is the search's `view` and `triaged`, in the row's hidden inputs. **Library** is the repository
  view with `triaged=false` (the sorted assets), **All** the repository view with `triaged=true`, **Triage** the Triage
  view, which holds no filter. Library here means the sorted assets alone; the glossary's Library is the whole
  (`CONTEXT.md`). The Folder field is shown under every pick. The Folder, People and Locations fields request their
  options with the two inputs as they stand (`data-options-params`), so a Person's count matches the search, and each
  field offers only what a search of the pick finds something of: a folder that holds such an asset, itself or in a
  folder below it, and a Location that does. So a folder of triaged assets alone is an option under **All** and
  **Triage** and not under **Library**, and an empty one under none. One already chosen keeps its chip under every pick.
  A field with nothing to offer says "Nothing to choose". The badge does not count the pick, Clear leaves it, and it
  lasts for the search it is submitted with (**Search parameters**).
- **Describe.** A `textarea` with `maxlength` from `Const.Search.MAX_DESCRIPTION_LENGTH`, the server's bound (which
  counts the description trimmed). Enter searches and Shift+Enter breaks the line (`searchOnEnter`). It opens with the
  store's `describe`. A quick search from the nav searches by its text alone and drops the description and the other
  filters (**Search parameters**).
- **Text.** The panel's Search text field and the nav's quick search input hold one value: the input's text, searched
  or only typed, is the `q` the form is requested with, and a search from the panel writes its text back into the input.
- **Search and Clear** are the form's (`x-data="searchPanel"`, `js/alpine/components/search-panel.js`). Search reads the
  form with `searchOfForm` over `FormData`: every filter is a field under its parameter's name, so the form's entries
  are the search. It trims the text, sends `peopleMatch` only as `any` with two people or more, and calls
  `searchByFilters`. Where the page shows the view the search is of (Browse or Triage), the store takes the filters
  (`searchParams.replaceFilters`) and `runSearch()` reloads in place. Otherwise (the other of the two views, whose page
  is laid out for its own, and any other page or the Trash) the window goes to the quick search form's `action` with
  the search as its query string. Clear empties every field without searching, each component through a
  `search-panel-clear` event on its root, and leaves the pick.
- **Combobox** (`filterCombobox`, `js/alpine/components/filter-combobox.js`, markup `includes/filter_combobox`): one
  component for the folder, the people and the Locations, on the ARIA combobox pattern of
  `docs/reference/alpine-components/headless-combobox.md`; `faceCombobox` stays the Face correction's own. The Import
  page's upload sections and the Watch folder form use it for a destination folder, with `picksDestination` in its
  options route. Its rules are scoped by
  `.search-panel`, so any host wears that class. The fields differ only in markup: the options route, single or
  multiple, the most chosen (`data-max-chosen`, `SearchRequestParser.MAX_IDS`) and the chip's `<template>`
  (`includes/search_chip`). Its header documents the keys and the loading states. Across files:
  - The server renders the `role="option"` elements; the client only drops the chosen ones and marks matched word
    starts by the server's rule (`SearchWords`: lower case, no diacritics, letter and digit runs, camelCase humps).
  - The chips are the state: their IDs, comma-separated, are the hidden input's value, and writing it fires `change`
    (`syncChosen`), which the filter button counts.
  - Escape with the listbox open, or options loading, is consumed by the input. `expanded` is written as the listbox is
    shown and hidden, not on the popover's later `toggle`, so a second Escape reaches `global.js` and closes the panel.
  - The listbox is a manual popover in the top layer, anchored under the field's `.box`; a click in it counts as inside
    the panel, so the panel stays open.
- **People match.** The `.switch` beside the People label is the form's state (`matchesAll`, on for all), shown once
  the field holds two people (`hasSeveral`); its value is the hidden `peopleMatch` input's.
- **Date range** (`dateRange`, `js/alpine/components/date-range.js`): Flatpickr in range mode, loaded with its
  stylesheet by the first field (`loadFlatpickr`, `js/common/vendor-loader.js`). The ISO days are the two hidden
  inputs; the read-only input shows `rangeLabel`. Its header documents the rest. Across files:
  - `rangeLabel` uses its own English `MONTHS` table, matching the server's `DateRange.label`, so the field and a
    filtered search's chip read one range alike in every browser.
  - The calendar is appended to the field (`appendTo`), inside the panel: appended to `body` it would be drawn beneath
    the panel, which is in the top layer, and a click on it would light-dismiss the panel. It is a manual popover,
    placed by CSS anchor positioning (`htmx/search_panel.css`); Flatpickr's `position` is switched off.
  - Escape with the calendar open closes it alone: the field's root takes the key on the way down
    (`keydown.escape.capture`), before Flatpickr or `global.js`.
- **Flatpickr's look.** `static/css/flatpickr.css` is the release's file, loaded as `@import … layer(flatpickr)`, so
  every rule of the bundle, which is in no layer, outranks it whatever the selectors and the load order.
  `htmx/search_panel.css` restates its colors, radii and spacing in theme tokens under `.search-panel`, so the calendar
  follows both themes.
- **Filter button.** Its badge (`data-app-filter-count`) and accessible name ("Advanced search: 3 filters") count the
  filled fields (`countSearchFilters`: each date range counts once), from one up. With the panel closed it counts the
  search in force (`searchParams.filterCount()` in an `Alpine.effect`; none without a store). With it open it counts
  the form (`showFormFilterCount`, on load and on every `input` and `change` reaching the form). This is why
  `filterCombobox` and `dateRange` fire `change` on their hidden inputs as they write them: a removed chip, a cleared
  range or Clear shows on the button before anything is searched. Closing without a search returns to the count in
  force.
- **Look.** `static/css/htmx/search_panel.css`, scoped by `.search-panel`. A `.box` wears the field style around its
  icon, chips and input (or the Describe textarea, which shares the input's rules through `.box :is(input, textarea)`),
  so the input itself sets `outline: none` (**Themes**). The rules of the box and of `.empty`, the line in place of a
  listbox's options, name the **Move to folder dialog** too (`#moveToFolder`), for its filter box and for its tree where
  nothing matches. A chip is drawn by `core.css` (CHIPS, `:is(.search-panel, .results-title) .chip`) for the panel and a
  filtered search's title alike. The style guide's Menus & dialogs section holds the form with a static listbox, and its
  navigation specimen the filter button with a badge.

**Nav** — `includes/nav` is the bar of every page behind a login, inside the page's `<nav>`, styled by the NAVIGATION
block of `core.css`. In order: the `.brand`, the Browse cell (below), the `.search` cell (the quick search form,
**Search input**, then the advanced search panel's host), one `.menu` per entry (Triage, Import, Users, Settings, Trash,
Style Guide), the account cell, and the theme switch, always last. An entry with nothing behind it is `.empty`, "(0)" in
its label and not a link. Which entries show follows the Permissions (**Controls follow Permissions**); Users shows for
an Admin and the holder of Create Users or Create Guests in any Library (`RequestContext.createsAccounts`, **Users
page**).

- **Spacing and separators.** Cells stand `--nav-cell-gap` apart. Each cell from the quick search through the account
  cell stretches to the nav's height and draws, as its `::before`, a hairline centered in the gap before it,
  `--nav-separator-length` of that height in `--nav-separator-color`. An entry's label never wraps.
- **Narrow windows.** An entry's label is a `.label` of its own, apart from its `.count`, and the entry carries a
  `title` with the label. Two `@media` steps drop text where the nav stops fitting, measured for an Admin's nav with the
  dev-only Style Guide entry and rounded up to a rem: below 98rem the brand shows its chevron alone and the account cell
  its icon alone; below 82rem each entry shows its icon and count alone. A hidden brand name or label is hidden the
  `.visually-hidden` way, so it stays in the link's name with its count; the account trigger's `aria-label` keeps the
  username. An entry added to the nav moves both breakpoints: measure again.

- **Current entry.** `aria-current="page"` is rendered by the server from the include's `current` parameter, a
  `Const.NavEntry` key: the main page's view (`IndexController` passes the `view` query parameter, `repository` by
  default), or `import`, `settings`, `users`, `style-guide`, passed as constants by those templates. Nothing marks an
  entry client-side, so a nav reload passes `current` again (**Nav refresh**).
- **Quick search form.** Its rules are `nav .search > form`, never `nav form`, since the panel beside it holds a form
  too. The form's accent glow on focus is the field's focus indicator, one of the places a rule sets `outline: none`
  (**Themes**). Focus on the filter button, where a closing panel returns it, is not focus in the field
  (`:focus-within:not(:has(.filters:focus))`), and the button draws the focus ring.
- **Theme switch.** `button.menu.theme-switch` shows the theme a press goes to. CSS picks the icon from `data-theme` on
  `<html>`, so a nav reload needs no client step, and one delegated click in `global.js` (`[data-app-theme-switch]`)
  serves every page, those without Alpine included (**Themes**).

The **account cell** (`.menu.account`, `includes/account_menu`) shows who is logged in. `data-account-type` sets
`--account-type-color` (`core.css`). The trigger, `#accountMenuBtn`, is named and titled "Account: <username>
(<type>)", since the color alone does not say the type. It requests the **account info dialog**
(`htmx/account_info_dialog`, `AccountInfoController`, `GET /htmx/account/r/<the Library>/dialogs/info`) into the
popover host, right-aligned below the trigger (`htmx/account_info_dialog.css`). The dialog shows the type's
`AccountType.description` (shared with the Add User form's type cards) and the account's Libraries through
`includes/account_libraries` (shared with the Users page's cards).

- Each time is a `<time datetime>` holding UTC text (`Util.utcText`), shown in the viewer's zone and locale by the
  `localTime` component (`js/alpine/components/local-time.js`), registered in both `alpine/components/index.js` (the
  main app) and `nav-page.js` (the nav pages). Every moment a page shows is written so, through `includes/local_time`
  (an account card's and an album's creation too), but an import time: the grid's "Imported:" and the Detail panel's
  "Date Imported" are text in the server's zone (`Util.inServerZone`), the zone a Date Imported search cuts its days in,
  so an import shows on the day that search finds it.
- "Change password…" requests `htmx/own_password_dialog` (`GET /htmx/account/dialogs/password`) into the same host;
  it sends JSON to `PUT /htmx/account/password` (`OwnPasswordController`). A refusal returns the form with the error
  under its field and nothing typed kept. A change answers with the session's new cookie and `PASSWORD_CHANGED_EVENT`,
  which `listeners/account.js` confirms in the snackbar.
- "Log out" submits the empty `#logoutForm` (`POST /logout`) beside the trigger, hidden by `nav .menu.account form`.

The Browse cell (`.menu.repository`, `includes/library_menu`) holds two targets: the **Browse** link to the current
Library's main page with no search (`/r/<id>`), and the trigger of the **Library menu**, a choice menu of the Libraries
the account can see, opened by the current Library's name. Its host, `#libraryMenuHost`, carries
`data-choice-menu="Library"`, `data-choice-menu-choice-only`, `data-choice-menu-trigger-class="nav-menu-trigger"` and
`hx-preserve`.

- The options are `RepositoryService.getAccessibleTo` (every Library for an Admin, those with a grant for anyone else;
  natural order by name), each a link to `/r/<id>`, the current one `aria-checked`. For an Admin or the holder of the
  Create Libraries flag (`decorators.mayCreateLibraries`), "New library…" follows a separator and requests the **New
  library dialog**.
- The trigger and the panel cut a name with an ellipsis at `--library-name-max-width`; the full name is in the title
  and the trigger's accessible name ("Library: <name>"). A panel in the nav takes the page's text, not its entry's
  (`nav .context-menu`).
- The main page builds the host with its first hydration; Import, Settings and Users with `startNavPage()`
  (**Template Layout**). A nav reload keeps the built host (**Nav refresh**), so a Library created in another tab
  appears at the next full page load.
- A name is a flex item in the trigger and a grid item in its entry, a bidi paragraph of its own, so a right-to-left
  name never reorders the dot or the caret. The browser tab title holds no markup, so `includes/page_title` isolates
  the name with U+2068 … U+2069.

**Controls follow Permissions** — An action control is rendered, or bound, only where the account holds what its request
needs, so no control answers 403 (`altitude/AGENTS.md`, **Permissions on routes**). Templates and scripts read the same
values the route decorators and the services read:

- Templates: `RequestContext` over the token's bitmask in the request's Library: `holds(p, ...)` (any one of them),
  `isMember` (not a Guest), `recyclesIn(view)` (Recycle in Browse, a Curate Permission in Triage, nothing in the Trash),
  `restores` (Recycle or a Curate Permission), `selectsAllIn(view)` (any op the view's Batch ops bar offers on
  everything: Purge or `restores` in the Trash, Organize or `recyclesIn(view)` elsewhere) and `createsAccounts` (Create
  Users or Create Guests in any Library).
- Scripts (`js/context.js`, `Const.permission` naming the Permissions): `context.holds(...)` reads the main page's
  `data-app-permissions` on `<body>` (`index`); `context.recyclesHere()` its `data-app-recycles`; `context.isAdmin()`
  its `data-app-admin`, for what is an Admin's whatever they hold;
  `context.seesTriaged()` the `data-app-sees-triaged` that `#searchPanel` carries for a member on every page with the
  nav, so the scripts send the triage filter for a member alone (**Search parameters**).

Where each control follows (each template's comment carries the detail):

- Nav (`includes/nav`): Triage and Trash for a member, Import for Import, Users for `createsAccounts`, New library for an
  Admin or the Create Libraries flag, Settings for an Admin.
- Batch ops (`includes/batch_ops`, given the page's `view`): the Move to menu, whole, and the two removals for Organize;
  Recycle by `recyclesIn(view)`; Restore by `restores`, since the Trash holds assets recycled from a folder and from
  Triage alike and the server checks each; Curate Selected for a Curate Permission, in Triage alone; Purge and Purge
  recycle bin (`htmx/trashbin_header`) for Purge.
- Select all (`includes/search_results`) by `selectsAllIn(view)`, so where the bar would have an op for what it selects:
  a Guest never sees it. Curate Selected does not count, since it takes picked assets alone; its holders still see
  Select all in Triage, for the Recycle the same Curate Permission gives them there. A new Batch op, or a change to who
  a bar's button is for, changes that rule too (`SearchResultsControllerTests` compares the two for every Permission).
- Triage's row (`includes/search_results`): the button that moves assets out of Triage for Organize, as its sort routes
  are; Curate All for a Curate Permission (below).
- Explorer (`js/common/folder-tree.js`, `album-list.js`, `location-list.js`): the ⋯ menus' actions and the add buttons
  for Organize, but a folder's Search here, every account's (**Context menus**): a Guest's menu of an empty folder opens
  on that one option, disabled, so every folder's row looks the same to them. A menu with no action left is
  `buildNoMenuCell` (`js/common/context-menu-markup.js`), so the row keeps its grid columns; without Organize each tab
  opens with `includes/cannot_organize` instead of its add controls. A folder's Delete is there for Organize and disabled
  without Recycle while the folder is not empty (`Folder.isEmpty()`, by its recursive count on show, of sorted assets
  alone unless the tree was asked for the triaged ones: **Folder asset counts**), since a delete recycles what it holds.
  It is disabled and not left out because the count changes under a menu that stays. "Add External folder" and an
  External folder's actions are an Admin's, and the folder's own actions are offered on none of its rows
  (**External folders in the explorer**). The server checks every
  asset the delete recycles, a triaged one taking a Curate Permission rather than Recycle, and refuses a delete it may
  not make, whatever the count said.
- People: the rename pencil (`htmx/people_list`) and the results title's name editor (`htmx/view_person_name`) for Edit
  metadata; the cover choice, Hide / Show / Discard (`includes/results_title_inner`) and "Merge into …"
  (`includes/person_name_taken`) for Organize. The Detail panel's People section (`htmx/detail_panel_people`) is
  read-only without Edit metadata; its Change combobox (`js/alpine/components/face-combobox.js`) merges into a named
  Person only for Organize and otherwise moves this Face alone ("· this face").
- The View settings dialog's "Show triaged items" for a member.
- Drag and drop (`js/dragdrop/index.js`): folders and People drag, and a folder, an album, a Location and a Person take
  a drop, for Organize; `#trash` takes one where `context.recyclesHere()` holds; the thumbnails drag for either.
- Asset detail: the Edit toggle (`includes/html_common`), the Edit panel and its stage tools
  (`htmx/view_image_detail_modal`) for Edit images; Show original and the "Edited" badge are every viewer's.
- Curation is a Curate Permission's, as its routes are: every way in (Triage's Curate button, a Sequence header's in
  `htmx/results_grid_grouped`, which with Curate own alone needs two frames the account owns,
  `CurationService.curatableFrameCounts`; Curate Selected; the Detail panel's row; the `?curate=` address, which
  `js/listeners/curation.js` ignores without one) and the queue's count (`js/stores/sequences-to-curate.js`). Inside,
  every control is offered, since a set holds only the frames the account may curate (`AssetRules.curatedOwner`).
- Import page (**Import page**): each upload section's destination option for Organize; without it the sections upload
  to Triage, and the server refuses a destination all the same. The Watch folder controls are an Admin's.
- Users page (**Users page**): Add User as the page itself (`createsAccounts`); each card's ⋯ menu an Admin's; the Add
  User form renders nothing above the creator's ceiling.

**Nav refresh** — After any successful asset mutation, reload the nav for fresh counts with `FrontendApp.reloadNav()`
(`app.reloadNav()` from a listener). It loads `/htmx/nav/r/<repoId>?current=<view>` into `nav`, the view read from the
search parameter store, since nothing marks the current entry client-side, and reloads the Triage summary and the
TODO rows (`reloadTriage`, **Triage summary**): the rows of the assets named in `{ assetIds }`, of every loaded cell
with none named, and of none for `NONE` (or an empty list; **TODO row**); `reloadLocationCounts({ assetIds })` does the same. A folder delete recycles its whole subtree, so the `folderDeleted`
listener (`js/listeners/folders.js`) reloads the nav before awaiting the folder-tree refresh.

A reload must keep three `hx-preserve` elements: the quick search form (its listeners and the text being typed), the
Library menu's host (`includes/library_menu`) and the advanced search panel (`#searchPanel`). The reload (`NavController`,
`includes/nav`'s `reload`) renders the host and the panel empty, by ID, because htmx 4 keeps the page's element: it
parks each page element a response's `hx-preserve` element names by ID, swaps, and moves the parked one into place. So
the Library list is the page load's. The move is `Element.moveBefore` where the browser has it, which keeps an open
popover open, and `insertBefore` elsewhere, which closes it; so the Import page's nav poll (`pipeline.scala.html`,
`current=import`) skips a tick while the nav's menu panel, `#searchPanel` or `#popoverDialog` is open, in any browser.

`refreshCounts` in `js/assets/asset-actions.js` runs after every asset mutation and makes every count reload: the nav;
`app.reloadFolderCounts()` (**Folder asset counts**); `app.reloadAlbumCounts()` and
`app.reloadLocationCounts()` (the same for their lists, fetching nothing while another explorer tab is active); the
Sequences to curate (`Const.state.sequencesToCurate`, **Curation**); and `peopleChanged`. A caller that knows the
assets it changed passes them (`refreshCounts({ assetIds })`), and they go to the nav's and the Location counts' reloads
and in `peopleChanged`'s detail, so only their TODO rows are read again; one that searches again beside it passes
`NONE` (`search-results/todo-refresh.js`), so none are (**TODO row**). The folder and Location count
refreshes render their list in full when more than counts changed, as when a sort, a move or an add to a Location takes
a Triaged folder or Location into Browse, so no mutation reloads a list of its own for that (**Folder asset counts**).
Folder operations (add, rename, move, delete) use `reloadFolderTree`, which rebuilds with fresh counts. So does a move
of assets that made its folder, beside `refreshCounts` (**Move to folder dialog**).

`js/assets/asset-actions.js` owns the move, recycle, sort and membership flows on assets given by ID, and
`js/dragdrop/` the interact.js bindings; listeners reach them through `app.assetActions` /
`app.searchDetailCoordinator`, and `FrontendApp` is the composition root that wires them. A recycle, a purge and a sort
out of Triage end the same way (`assetsLeftView`): the cells leave the grid, which lowers the total, the assets are no
longer picked (`unpickTaken`, as after every action; **Selection**), and every count reloads. A recycle answers
`{recycled, external}`, how many assets it took and the IDs of the External ones it left, and the snackbar says both numbers,
as a warning when it took none or left any. A purge and a restore have
no flow of their own there: their dialog sends them (**Batch op confirmation**), and the listener of the dialog's
success calls `assetsLeftView`, but for a restore that left some in the Trash. A sort (`sortAssets`, `PUT
/api/asset/r/:repoId/sort`) answers `{sorted}`, the number the server sorted, which the snackbar reports ("Moved 12
assets out of Triage", "Moved 1 asset out of Triage", and as a warning "No assets moved out of Triage"). It can be fewer
than were asked, since an asset recycled or sorted meanwhile is left out; none of the asked ones is in Triage any
longer, so every cell leaves all the same. A refusal is an error in the snackbar and nothing leaves. An op on a whole
search takes no cell off the grid: it searches again, and is reported in the same words (**Batch op confirmation**). An
asset whose content was imported again after it was recycled stays in the Trash when it is restored, and the snackbar
warns about it. So it does when it is moved, since a move takes an asset out of the Trash too: it answers `{moved,
restored, duplicates, external}`, a number and three lists of IDs, and every cell but the `duplicates`' and the
`external` ones' is moved (and leaves the grid in the Trash, or in a folder's results, Browse's or Triage's, the
destination is outside of), both of those stay selected while the moved ones are deselected, and `reportWithLeft`
words every such snackbar: what was done, and then what was left. What follows a move is one function's (`assetsMoved`), by a drop and by
the Move to folder dialog. Each hands it the path of the folder the assets went to, as IDs from the root folder's down,
and it decides once the answer is in whether the cells leave, by the folder of the results on show (`shownParams()`,
**Search parameters**): others can have landed since the choice. A drop reads the path off the explorer's tree. Of a
folder that tree does not list it is that folder's ID alone, so the cells leave the results of any other. The function
also keeps the folder the path ends in as a Recent destination, where any asset moved (**Move to folder dialog**), and puts
it on the cells that stay, before the counts reload: the folder tree read for the counts then gives them its path
(**Folder path row**).

**A move and a recycle leave the External assets** (**What a user does with its assets** in `altitude/AGENTS.md`), and what
follows is of the others alone. Their cells stay in the grid with their folder and their pick, so what is still picked then
is what was left. Which they are is told in two ways:

- After a drop and the Recycle button by the JSON answer, whose `external` names them (`withoutLeft`,
  `js/assets/asset-actions.js`), so one whose page is folded away stays picked too.
- After the Move to folder dialog by the cells. Its submit answers in a header, as every dialog's does, which says how
  many and cannot hold thousands of IDs. The cell of an External asset has `data-is-external` (`htmx/result_cell`), which
  never changes for an asset, and the listener leaves those assets out (`isExternalAsset`, `js/search-results/cells.js`).
  One whose page is folded away has no cell to ask: it is unpicked with the others, and nothing else of it is on the page.

After an op on a whole search the search runs again, and shows them.

The message says how many were left, in the words of the dialog, so it explains what is still picked: "12 assets moved to folder
"Trips"; the 3 in External folders stay as they are", as a warning. Of External assets alone it says that there is nothing to
do: "There is nothing to move. The 3 in External folders stay as they are." Where the page can tell that the Selection holds no
other, `startBatchOp` (`js/assets/batch-op.js`) says it at once and sends nothing, for a button and for a drop: each picked asset
has a cell that says so, or after Select all the results on show are those of an External folder (`externalFolderIds`,
`js/common/folder-tree.js`). Anywhere else the dialog says it, or the answer. The dialog of picked assets says nothing of the
assets, so nothing of these either. The words are in `MESSAGES.md`.

**Control states** — The action buttons, a toggle group's segments, the filter chip, the menu trigger, a context menu's
actions and the switch share one transition rule in the DEFAULT CORE section of `core.css`. The hover lift and the press
scale live in one `@media (prefers-reduced-motion: no-preference)` block, so nothing moves under reduced motion while
colors and shadows still change. A disabled button takes neither the hover nor the press look
(`:hover:not(:disabled)`, `:active:not(:disabled)`) and is dimmed whole, whatever its variant, a link button included
(`:is(.action-button, .link-button):disabled`). A disabled action of a context menu has no hover tint and the default cursor too, and its text
alone is dimmed, by its color at 0.5: the line above an action is drawn by its button, and an opacity would fade it. A
button inside a container that already dims is not dimmed twice (the upload sections' Choose buttons,
`includes/upload_sections.css`). `.action-button.primary`, the accent call to action, is a dialog's or a
form's main action (Add, Move, Merge, Save, the upload sections' Choose buttons, the empty lists' "Add your first …"); a
destructive confirmation stays `.error`, which only the **Batch op confirmation** fills solid. A button that reads as a
link is a `.link-button`, underlined at all times: Add folder's "Add multiple", and the Edit panel's Reset, whose own
rule takes the underline off.

**Themes** — The app has a light and a dark theme and ships in the dark one (`color-scheme: dark` on `:root` in
`core.css` and in the meta tag of `includes/header_common`); with nothing remembered it stays dark.

- `chooseTheme` of `js/common/theme.js` owns the switch, for the nav's theme switch (**Nav**) and the style guide's
  switcher: it declares `color-scheme` and `data-theme` on `<html>`, remembers the theme (`Const.localStore.theme`) and
  announces `Const.events.themeChanged`. `js/theme-boot.js`, a blocking script of `includes/header_common` keyed by its
  `data-key`, declares both before the first paint; the setup page passes `themed = false` (no nav, a palette of its
  own). The design tweaks panel sets the scheme by itself (**Design tweaks**).
- An element over a pane that is dark in either theme declares `color-scheme: dark` on itself, so its tokens take their
  dark side: Curation's `.pane-tag`, `.loupe` and clipping overlay (`htmx/curation_set.css`) and the Histogram strip
  (`includes/histogram.css`).
- The color rules are in **Do**; what each token is for is documented here, not in `core.css`.

The theme colors:

- `--theme-primary`, the one hue (indigo): the selected tab, the focus ring, selection, drop targets, chips and pins, the
  brand gradient's start, the nav bar's tint. `--theme-primary-text`: the primary as text or a thin edge where the
  primary misses 4.5:1 (the filter chip). `--theme-on-primary`: text and glyphs on the primary fill, dark in the dark
  theme, and on a semantic color used solid: an excluded cell's minus, Curation's Keep chip.
- `--theme-secondary`: the supporting surface lifted off the page (a button, a hovered tab, row or menu action, a count
  pill; at 0.5 a toggle group's track).
- `--theme-accent` (teal): where you are and what to do next: the current nav entry, Triage's stripes, tint and view
  band, the brand's mark, the fill of `.action-button.primary`, a Triaged folder's or Location's icon in the explorer.
  `--theme-on-accent`: text on that fill, and on the solid warning or error fill of the **Batch op confirmation**'s action.
- The neutral scale, `-1` lightest to `-4` darkest in the light theme: `-1` is never a surface, only a sheen or hover veil
  at a low alpha; `-2` the page surface, a small button's fill, the pressed toggle segment and, at 0.84, a floating
  surface; `-3` lines and secondary text (4.5:1 on the page and the secondary surface); `-4` text. The dark side is out
  of lightness order and `-1` and `-4` hold one value there by design; the style guide flags neither.
- `--theme-magenta`: the Tint track's magenta end, its one use.
- Text on a semantic fill or over an image reads `--theme-neutral-4`; on the primary fill, or a semantic color used
  solid, `--theme-on-primary`; on the accent fill, and on any action of the **Batch op confirmation**, `--theme-on-accent`.

The other colors:

- The channel colors (`--histogram-red`, `-green`, `-blue`): drawn as light on a strip dark in either theme, so each pair
  holds one color.
- The semantic colors are a status's text, icon and edge, each at least 4.5:1 on the page surface; `--info-color` is a
  blue cooler than the primary so a notice does not read as a selection. A fill (`--*-background-color`, one HSL recipe
  per scheme, so the four sit at one lightness) carries `--theme-neutral-4` text and its color only as an edge, since the
  color on its own fill reads about 3:1. A success, warning or error button takes its color at 0.16 as its fill and the
  color itself as text and edge, but for the action of the **Batch op confirmation**, solid in its color. A status chip
  (`.status-chip`, a Watch folder's card, an External folder's dialog) has its color at 0.16 as its fill and at 0.6 as its edge,
  and its words in `--theme-neutral-4`: at its small size a color on its own tint misses 4.5:1.
- `--shadow-color` is the ink of shadows and scrims. A veil (listed in **Do**) follows the pair of the color it reads;
  `--popover-backdrop-filter` and the more blurred `--search-panel-backdrop-filter` are the frosts.

Borders and shadows:

- A border token holds a width and a style (`--border-hairline`, `--border-heavy` with its width `--border-heavy-width`,
  `--border-double`, `--border-band`, `--border-dashed`, `--border-hairline-dashed`, `--border-hairline-dotted`); the rule
  writes the color after it, by convention:
  `--theme-neutral-3` around a cell, a menu, a quiet control and on a modal's heavy edge; at 0.3 between a context menu's
  actions; at 0.45 around a button (a semantic or accent button's edge is its own color); at 0.25 around a field
  (`--theme-accent` focused, `--error-color` in error); `--popover-border-color` around a floating surface;
  `--theme-primary-text` at 0.4 around a chip; `--panel-border-color` around or inside a chrome panel;
  `--theme-secondary` on a list's double trace; `--theme-neutral-3` at 0.28 on a ghost cell's dashed hairline (the
  empty state); `--action-color` at 0.6 on the dotted line under the title of a dialog that confirms a Batch op.
- The shadow tokens: `--drop-shadow` (a modal, a panel, a pin, the check and the minus), `--float-shadow` (a floating
  surface), `--field-focus-shadow`, `--crop-dim-shadow` (dims the stage outside the crop), `--text-shadow` (transparent
  on the light side), `--box-shadow` (the light line under a panel's edge), and for buttons `--sheen-shadow` (every
  button's top line), `--soft-shadow` (at rest) and `--lift-shadow` (hovered). A rule lists the ones it draws
  (`box-shadow: var(--sheen-shadow), var(--soft-shadow)`).
- No two border or shadow tokens hold one value: a rule writes the token that has the look, and a new value is a new
  look, described here.

Colors derived in a rule:

- A color taken from a token at an alpha is written in relative color syntax, so it follows the pair: the view tints
  (**Triage's and the Trash's look**), the nav bar (primary at 0.1), the current nav entry (accent at 0.16), hover glows
  and tints over `currentColor`.
- A hovered button lightens its fill with one rule for every variant,
  `oklch(from var(--button-fill) calc(l + 0.04) c h)`: each variant declares `--button-fill` and `background` reads it.
- The filter chip and a chosen name's chip in the advanced search panel share `--chip-fill`, declared by one rule.
- A TODO badge's name is its to-do's color with its HSL lightness stepped,
  `light-dark(hsl(from var(--todo-color) h s calc(l - var(--todo-step-light))), hsl(from … calc(l + var(--todo-step-dark))))`,
  each to-do's rule declaring its steps, and its fill the color at 0.18 (**TODO row**).
- The Edit panel's slider tracks are `:root` gradient tokens (`--edit-track-*`): each end shows what it does to the
  picture, `--theme-neutral-3` at 0; the component sets `--edit-slider-track` on a slider to one.
- Literals stay only in the SVG data URI of `htmx/view_image_detail_modal.css`, since a data URI cannot read a token;
  the check and the minus of `includes/search_results.css` are masks, colored by their element's background.

Keyboard focus is the `:focus-visible` ring of `core.css`, inset (`outline-offset: -2px`) where a panel clips its rows.
The browser withholds it after a pointer, including the focus a closing dialog returns, so no rule removes an outline
to hide it after a click. The three fields that draw their own indicator (**Do**) are a text-like field (**Forms**),
which matches `:focus-visible` after a pointer too and keeps its `--error-color` edge with no ring in error; the nav's
quick search (**Nav**); and an input in a `.box`, which draws the edge on `:focus-within` (**Advanced search panel**,
**Move to folder dialog**). The setup page recolors the ring to `--setup-form-accent` (**Setup background**).

**Style guide** — `views/style_guide.scala.html` is a dev-only page (`/style-guide/r/:repoId`, `StyleGuideController`,
whose routes `App` registers in dev alone; the nav shows its button only in dev) with a section per foundation and per
shared primitive of `core.css` and `tabs.css`, plus a token audit. It starts the whole app (`initApp()`), so it loads
`lib/interact.min.js` and `lib/json-enc.js` itself.

- **Discovered, nothing to maintain:** the tokens and the icons. The server scans the sources on every request
  (`StyleGuideScan`) and embeds the result as JSON (`#styleGuideScan`); the `styleGuide` Alpine component
  (`js/style-guide.js`) resolves each `:root` token against the loaded stylesheets, and `x-for` templates render the
  cards (**Rendering a page's own data**), each section asking for its own with `@tokenCards(kinds, group)`.
  A card's note is the comment directly above the token's declaration. The token audit lists tokens declared outside
  `:root`, tokens set only from JavaScript, and the color and length literals with their locations, each color naming
  the token that already holds it. The kinds and groups are `js/common/token-kinds.js`'s (`TOKEN_KINDS`, `kindOf`,
  `groupOf`); the design tweaks adapter configures the same sections.
- **Token cards:** a token's group follows from its name (a length's also from what it references): the colors
  **Theme colors** (`--theme-*`), **Status, shadow and channels** and **Derived** (the veils); the lengths **Scale**
  (`--space-*`), **Roles** (a length referencing a step) and **Sizes**. The typography tokens are a kind by name, since a
  font size is a length and a weight a bare number. "Off palette" marks a color, border or shadow token outside the
  first two color groups whose declaration writes a color literal (a relative-color recipe is none), which keeps the
  palette in the theme and semantic tokens. "Same value as" flags tokens of one kind that resolve alike (a color in both
  themes), except two that read their color from the same tokens, which share it by design; two recipes computing one
  color are flagged, since they should be one token.
- **Hand-written, keep in sync:** the specimens. **A new or changed shared primitive in `core.css` or `tabs.css` (a
  class meant for reuse) adds or updates its specimen in `style_guide.scala.html` in the same change.** A feature's own
  conventions can have one too (Curation, the Detail panel, the Edit panel, the People tab, the Results title, the
  explorer lists' viewed and triaged rows, the results toolbar's Select all and Batch ops bar, the Add folder dialog,
  the Batch op confirmation, the Move to folder dialog, an External folder's rows and dialogs, a selected and an excluded cell,
  Triage's row, the TODO row, the folder path row, the badge of an External asset, the empty state, the advanced search panel and
  more). Specimens use the real classes;
  `static/css/pages/style_guide.css` (`sg-` classes, bare elements under `body.style-guide`) only lays the page out,
  from the `:root` variables. A specimen of a scoped feature stays inert:
  - It is the template's markup, hand-written inside an element carrying the ID or class the feature's rules are scoped
    by (`#editPanel`, `#people` with `--face-box` set, `#assets` with `--preview-box` set, `#rootFolderList`,
    `#locationList`, `#triageRow`, `#emptyResults`, `.search-panel`), with no `x-data`, `data-app-fragment`, `drag-drop` or `dropzone` class or search
    trigger, so nothing binds. The explorer lists' rows carry no element ID, since the list modules find rows by ID.
  - Triage's row is the narrowed results' form (the Triage-only notice, not the `#triageSummary` host, which
    `reloadTriageSummary` would load into), and `#sortOutOfTriage` has a static label in place of its `sortOutOfTriage`
    component. `.sg-triage-row` sets the row `position: relative`, so it stays in place instead of sticking and remains
    the containing block of its line (`::before`).
  - The results toolbar's lead (`#searchControl`, set `position: static`) shows Select all and the Batch ops bar with
    nothing selected, with everything, and with Exclusions. Its labels are static, the button has no `selectAll` ID,
    which the Ctrl/Cmd+A listener looks for, and the Move to menu is its trigger alone, with no panel, so no press or key
    there starts a Batch op.
  - The Add folder dialog's is the form with its additional fields (`#addFolder`), in the page rather than in the
    popover dialog, so `.sg-add-folder` gives it the width it has there. It names no route and its button submits
    nothing. What its fields show as they are filled and emptied is CSS alone, so it is live.
  - The **Batch op confirmation** and the **Move to folder dialog** are a `<template>` each, which a button opens in the
    general modal (`data-app-open-dialog`, **Modals**), since their look is the host's too. Each has the real one's ID,
    sends nothing, and is closed by both its buttons. The first is no form. The second is one, since the rules of a
    field in error are a form's (**Forms**), but it names no route and its submit is stopped. It is bound by its
    `data-app-dialog-kind` to the real script, so its filter box, its branches, its choice and its New folder button are
    live, and it opens as a form answered again: a new folder whose name is refused, the one state nothing pressed or
    typed there leads to. Its Recent destinations are written by hand, in the markup the script writes: that lists
    folders this browser remembers, and the specimen's tree has none of them. Each has the ID of a folder of that tree,
    by which the script finds the folder, so they are live as well. A second template for another state would repeat its
    IDs, so the notes say what to type to see the tree filtered. The script reads every part of the dialog as it binds,
    so a part the template gains is added here too, and so is a change to the markup of a Recent destination.
  - An External folder's form and its dialog are a `<template>` each too, with the real IDs and no route. The form is bound by its
    component, so it proposes a name, and its submit closes it. The buttons of the dialog, which is on a Removal hold, do nothing.
    The confirmation of its deletion is in the page, as the Add folder dialog's specimen is. The folder tree has a row in each
    state of an External folder.
  - The TODO row's cells hold the real `includes/todo_row`, the folder path row's the real
    `includes/folder_path_row` and those of External assets the real `includes/external_badge`, which bind nothing; a stand-in (`.sg-thumbnail`) takes the thumbnail's place, and the
    cells carry no drag-drop box or asset ID. The selected, excluded and plain cells after them wear the grid's
    `selected` and `excluded` on that stand-in.
  - A real include is bound to the `styleGuide` component or to nothing: the Edit panel's Histogram draws a sample with
    the real `channelPaths`; the advanced search panel's real form has its submit stopped by the wrapper; the Results
    title's real filter chips are bound only by the results hydrator, which the page does not run.
  - The Edit panel's warning (`dialog#editLeaveDialog`) is hand-written to `includes/edit_panel`'s markup and shown
    open in place (`open`), not modal.
  - The gradient tracks are seen only in the `.edit-slider` specimen, since a token card draws no gradient.

  Three more things keep the page current:
  - A changed size, font, or icon set updates the values the specimens state in text.
  - `core.css` comments its boxed section headings (`/* NAVIGATION */`) and, in a line or two, a rule whose selector or
    values need a reason, pointing to this guide for the detail. A `:root` token may carry a short note in the comment
    directly above it, which its card shows; what a token is for in full, and what a rule draws, is documented in this
    guide and in the style guide's prose.
  - A new section also needs its `#styleGuideToc` link and its ID in `StyleGuideControllerTests` (`sectionIds`), which
    also fail on an ID that is twice on the page, a `<template>`'s included.
- **Live specimens:** `initStyleGuide()` builds an Add button and a folder-shaped ⋯ menu, its Delete disabled, with
  `buildModalTriggerCtrl` / `buildContextMenuCtrl`, the explorer's own markup. Their dialogs open `htmx/style_guide_sample_dialog`, whose dev-only
  route validates the name and persists nothing (`Const.events.styleGuideSampleSubmitted` on success). The Forms
  section's Labelled fields button opens a page-held `<template>` dialog (`data-app-open-dialog`, **Modals**).
- **Library menu and New library:** the navigation section renders the real `includes/library_menu`
  (`#styleGuideLibraryMenuHost`); its New library opens the real `htmx/new_library_dialog` in its taken-name error state
  (`GET /htmx/style-guide/r/:repoId/dialogs/new-library`), and its form posts to
  `POST /htmx/style-guide/r/:repoId/new-library`, which applies the Library name rule alone and creates nothing.
- **Theme switcher:** `#styleGuideTheme`. `setTheme` calls `chooseTheme` (**Themes**), so the choice is the whole app's;
  on `Const.events.themeChanged` the component resolves the tokens again, cards showing the theme shown while "Same
  value as" compares both themes.
- **Font tester:** in Typography, the typed value becomes the specimen's `font-family`, and `isFontAvailable`
  (`js/common/font-availability.js`) reports whether the browser has the font, by measuring text against each generic
  family alone.
- **Alpha slider:** on the `--scrim-color` card (`ALPHA_SLIDER_TOKEN`), it replaces the alpha of the token's relative
  color and declares the value inline on the root element until reload, so Copy value gives a value to paste into
  `core.css`; of a `light-dark()` pair only the theme shown's side changes. A card is a `div`, not a button, because it
  holds the slider's input.

The scan (`StyleGuideController.excludedFiles`) leaves out the guide's own files, so a specimen never counts as a use of
its token; the vendored stylesheets (`font-awesome.min.css`, `leaflet.css`, `flatpickr.css`); `pages/setup.css`, whose
`--setup-*` palette is the setup page's own (**Do**); and `js/design-tweaks.js`, which names tokens to configure the
panel, not to use them. It skips every `lib/` directory. `GET /style-guide/scan.json` (dev only) serves the same scan to
the panel.

**Design tweaks** — A dev-only panel that changes any `:root` token of the bundle live, on the real markup and data of
the running app, so the look of every page, dialog and htmx fragment can be explored without touching a rule. It is
**currently disabled**: both of its script tags in `includes/header_common` (`lib/tokentweak-boot.js` and
`js/design-tweaks.js`, inside `@if(Environment.isDev)`) are Twirl-commented (`@* … *@`), so it loads on no page, dev
included. To
enable it, uncomment both tags; `Ctrl+Alt+T` then toggles it (there is no nav entry). The rest describes the panel once
enabled.

The panel is the vendored **tokentweak** package (`lib/tokentweak.js`, `lib/tokentweak-boot.js`, 0.3.0, refreshed by
`make vendor-tokentweak`; `lib/README.md`), whose README documents every option. `js/design-tweaks.js`, the adapter, is
the only Altitude code of the panel and passes only what the package cannot infer.

- **What the adapter configures:** the storage key `Const.localStore.designTweaks`, the bundle (`"/assets/"`), the
  shortcut, the server's scan as `sources`, the style guide's sections and the spacing and type scales. The two tokens
  the server sets inline on their containers (`--preview-box` on `#assets`, `--face-box` on `#people`) are scoped tokens,
  and the explorer size is an extra control over `js/common/explorer-dock.js`, which owns that share. It passes no
  `seed`: every theme and semantic color is a literal pair, edited with the full sliders.
- **How an override applies:** one adopted `CSSStyleSheet`, rewritten on every change: a marker rule
  (`:root { --tokentweak: designTweaks }`), one `:root` rule with every tweaked token, and one `!important` rule per
  scoped token on its container, since an inline value beats any normal rule. Adopted sheets cascade after the document's,
  so the root tokens win at equal specificity, with no `!important` and no `@layer`.
- **No flash on load:** the package stores the sheet's text and the theme under its key; `lib/tokentweak-boot.js`, a
  blocking head script naming the key in `data-key="designTweaks"`, adopts them before the first paint, and the
  adapter's deferred module finds that sheet by its marker rule and takes it over. No `window` global is involved.
- **The panel itself:** a `popover="manual"` host (`#designTweaks`) in the top layer, with a shadow root holding the
  package's own sheet, so tweaking the app's tokens never restyles the panel. A modal's focus trap marks the host inert;
  the package's `inertGuard` (a `MutationObserver`, on by default) removes the attribute, so the panel stays usable under
  a dialog, though the trap still pulls focus back from the panel's text fields.
- **Themes:** the panel's Light / Dark toggle sets `document.documentElement.style.colorScheme` alone, remembered with
  the tweaks; it bypasses `js/common/theme.js` (the two keep separate copies of the pair logic) and sets no
  `data-theme`. Editing a color edits the side of its pair for the theme shown; the export writes the full pair.
- **Dev only:** nothing of the panel ships outside dev: its tags sit inside `@if(Environment.isDev)`, its stylesheet is
  built in the shadow root rather than the bundle, and nothing else references the vendored files.
  `StyleGuideControllerTests` asserts the index and the nav of a non-dev app carry none of `design-tweaks`,
  `designTweaks` and `tokentweak`.

## Key Files

Only files whose name hides what they hold or a contract they share with another file. Paths are under `altitude/`.
A feature's files are named in its topic under **UI Patterns**, the image-edit modules in `docs/image-edits.md`, and
what each JS directory owns in **JS Directory ↔ Template Mapping**.

| File | Purpose |
|---|---|
| `static/js/context.js` | `context`, which `app.js` also exposes as `window.ctx` for the templates' inline scripts: the Library ID (set once by `index.scala.html`, read through `getRepoId()`), what the body says the account holds (`holds`, `recyclesHere`, `seesTriaged`; see **Controls follow Permissions**), the viewed album (read from the `searchParams` store), the page's view as a request value for the add dialogs and the Move to folder dialog (`viewVals`; **Explorer action dialogs**), whether a list holds the triaged ones as a request value (`triagedVals`, the People list's, the explorer's folder tree's and Location list's, the Location dialogs' and the Move to folder dialog's; `onTriagedValsChange` calls back when its answer changes), and the grid's metadata fields (**Metadata field visibility**) |
| `static/js/http/client.js` | The axios client (`http`) that every non-htmx request to a route goes through, never raw `fetch()` (two `fetch()`es ask for an original: its bytes in `edit/edit-stage.js`, and whether it is there in `common/content-urls.js`). A 401 sends the window to the login (`common/session.js`); `getHttpErrorMessage` gives a JSON refusal's reason. Override `validateStatus` with `allowHttpStatuses(...)` only on a call that handles a non-2xx answer itself (for example a `409`) |
| `static/js/common/vendor-loader.js` | Loads Leaflet, supercluster, media-chrome and Flatpickr, with their stylesheets, when a view first needs one: one request per page that every caller awaits, and a failed load is retried by the next caller. Flatpickr's stylesheet goes into a cascade layer of its own, so every rule of the app's bundle outranks it. A library with an ES module build is a dynamic `import()` instead |
| `static/js/common/anchored-panel.js` | `placeAnchoredPanel`: the viewport placement (flip, shrink, `--viewport-gap`) of the `contextMenu` component's panels, that is the ⋯ menus, the Move to menu, the choice menus and View settings, which close on scroll instead of following their trigger. The popover dialog, the Face highlights' badges and the comboboxes' listboxes use CSS anchor positioning instead |
| `static/js/common/context-menu-markup.js`, `views/includes/menu_ctrl.scala.html` | The two builders of the same menu markup, kept in step: `buildContextMenuCtrl` for the ⋯ menus of the rows the client renders (folder, album, Location), `menu_ctrl` for the menus the server renders (an account card's and a Watch folder card's ⋯, the Batch ops' Move to menu). The JS module also builds the Add and dialog triggers, and every choice menu from its server-rendered host (`buildChoiceMenuCtrl`); see **Context menus** |
| `static/js/search-results/click-suppression.js` | The one way a drag swallows the click its release fires: `suppressNextClick()` (an asset drag, a box gesture) or `suppressClickAfterRelease()`, armed at drag start (a Person, a folder), not in `end`, because with inertia a flick's `end` fires after the click. A new drag source uses it |
| `static/js/common/content-urls.js` | The one place the client builds an asset's content URLs (`previewUrl`, `displayUrl`, `originalUrl`; the server's twin is `Urls.Content`) and repoints an image at a new Preview (`repointImage`). It also asks the server whether an original is there (`isOriginalGone`; **Detail navigation**). An edited image's URL carries its revision (`?v=<rev>`) as its cache key (**Edited images and caching** in `altitude/AGENTS.md`), and an External asset's original and unedited Preview the key of their content (`?c=<key>`), as its file may be rewritten under the one ID (**Serving** under **Video** there). The server gives the key with the asset, and whoever builds one of these URLs hands it on: a cell's image has it as `data-content-key`, Asset detail as `contentKey`, a map cell as `contentKey`. It is absent for any other asset |
| `views/includes/html_common.scala.html` | Besides the snackbar and the four dialog hosts (**Modals**), Asset detail's toolbar: the title with its "Edited" badge and the toggles (Edit for a holder of Edit images, Show original, Detail panel, Face highlights, fullscreen). The fragment swaps in below it |
| `views/htmx/view_image_detail_modal.scala.html` | Asset detail's fragment for every media type, a Video included (**Detail navigation**); its data attributes are under **DOM Addressing Convention** |

## Search parameters

Every search request goes through **one** function, `runSearch` in `js/search-results/search.js`: the initial load, the
explorer, the Search input, the Sort, Group and layout menus, continuous scroll, the detail modal's page at the end of
the grid. A caller passes only the parameter it knows; the `searchParams` store supplies the rest. Nothing else builds a
URL for `/htmx/search/r/:repoId`; other URLs built from the store (the map's cells in `map-view.js`, a navigation to
Browse, the Triage-only notice's link through `allResultsQueryString`) use its `toQueryString`, so they carry the same
parameters.

`js/stores/search-params.js` owns the parameters (`DEFAULTS`, in serialization order) and every rule for combining
them; its comments are the detailed spec. The store holds no position: a search starts at its first page, and a later
page is one request's `after` cursor.

**The search on show.** The store says what was last asked for, which is not always what the page shows: `runSearch`
writes the parameters before it sends the request, so a search in flight, one that failed and one htmx dropped (it keeps
one request waiting behind the one out) leave the store ahead of the grid and its total. `shownParams()` is the search
whose results are on show, as their total counts it. Whatever acts on everything the total counts sends this one: the
dialog of every Batch op on the whole results (**Batch op confirmation**), Triage's button (**Results title**).

- It answers the parameters of the request that brought the results, by name, each a text, in an object of the caller's
  own; nothing (`{}`) before the first results land.
- `includes/search_results` writes that request's query string on the fragment (`data-results-request`), and the results
  hydrator hands it to the store (`resultsLanded`) as it sets the `resultsTotal` store, so the two always speak of the
  same results. It is never taken from the store as results land, which may describe a newer search by then.
- `shownAlbumId()` and `shownLocationId()` read the album and the one Location off it, for the removals (**Batch ops**).
- `searchAgain` (`search.js`) runs this one again, for a change to everything it matched (a confirmed Batch op), so the
  old results never stay on show: `runSearch()` with nothing changed would ask for the later search instead. With a
  search of the pane still out (`isSearchOut`: htmx marks `#content` with `htmx-request` meanwhile) that one is what the
  user asked to see, and runs again behind itself, since the server may have read it before the change. With none out a
  later search is one that failed, which could fail again, so the store goes back to the one on show first
  (`returnToShown`), as the URL never left it. Where the two are one search the store stays as it is, with the area of
  an open crowded-pin panel.
- `shows(search)` tells whether the results on show are still those of a search `shownParams()` answered earlier, for
  what ends long after it began (**Batch op confirmation**).
- Only a results fragment in the page's own pane sets it. A continuation and a reloaded page are no fragment, and the
  crowded-pin panel's leaves it alone, as it leaves the total (**Crowded-pin panel**).
- In map layout it has no `bbox`: the area narrows the crowded-pin panel alone and the total behind it is the whole
  search's, while the Batch op routes narrow by a `bbox` whenever one is sent. On the grid the area narrows the results
  and stays.

**Places and `CLEARS`.** The five places (`PLACES`) are a folder, a person, an album, a Location and a Triage subset.
Choosing one clears the other four, and a view clears all five. Search text (`q`) is one more place, the whole of the
view it is typed in, so it clears the five and keeps the view. The map area (`bbox`) belongs to the search it was drawn
on. "The panel's six" are `PANEL_FILTERS` (below).

| Changed | Cleared (back to its default) |
|---|---|
| `view` | `folderId`, `personId`, `albumId`, `locationId`, `subset`, the panel's six, `bbox`, `q`, `triaged` |
| `folderId`, `personId`, `albumId`, `locationId` or `subset` | the other four, the panel's six, `bbox`, `q` |
| `q` | `folderId`, `personId`, `albumId`, `locationId`, `subset`, the panel's six, `bbox` |

A place set to nothing still clears the others, so a trigger with one empty literal (the Results title's ×, the Triage
summary's total) returns to the whole view; an empty value is never sent. Layout, grouping, `rpp` and sort only
narrow or reorder, so they survive every change; with no sort chosen the server's default applies (Relevance with
text, newest import without).

**Combined filters.** The advanced search panel is the one widget that combines parameters (**Advanced search panel**).

- `personId` and `locationId` may hold several comma-separated IDs (`idsOf`, `ID_LISTS`), at most `Const.search.maxIds`,
  the client's copy of `SearchRequestParser.MAX_IDS`. `PANEL_FILTERS` (`describe`, `peopleMatch`, the two date ranges)
  are set by the panel alone; it sends `peopleMatch` only as `any`, since `all` is the server's default.
- A panel search bypasses `CLEARS`: `replaceFilters(filters)` (`applySearchFilters`) sets every filter as given (one
  left out is no filter) and resets `albumId`, `subset` and `bbox`. Filters that name a `view` carry the "Search in"
  pick, setting `view` and `triaged` together; filters without one (a Guest's panel, a chip's × in the
  **Results title**) keep both, except that a panel search never searches the trash.
- `replaceId(param, fromId, toId)` swaps or drops a searched Person or Location, keeping every other filter: a merge or
  deletion of a Person and a deletion of a Location use it (**Event Flow**, **Detail panel**, **Locations**).
  `viewedPersonId()` is none when a search names several.

**A pick lasts one search.** `replaceFilters` writes nothing to `localStorage`, so a pick of Library or All, like a
`triaged` named by the URL of any page but the tab's first, belongs to its search. A change that looks elsewhere (a name in `CLEARS`), or removing a
Filtered search's last filter, restores the remembered choice (`withRememberedTriaged`); sort, grouping, layout, `rpp`
and paging keep the pick. The "Show triaged items" switch reads the store, so it shows the search's value, and turning
it is remembered as always.

**The triage filter** (`triaged`) belongs to the repository view: the View settings switch is shown only there
(**Inline dialogs**), a change of view clears it, and the store drops it from any other view.

- With no `triaged` the server leaves triaged assets out, while the switch is on until turned off. So a member's store
  always holds `true` or `false` in the repository view, and every request and the bookmarkable URL say which.
- Seeding takes it from the URL when that names a valid value, else from the tab's own choice, else from
  `localStorage` (`rememberedTriaged()`, `true` when nothing valid is kept). `merge` writes it only when the change
  names `triaged`, which only the switch does.
- **The tab's own choice.** A tab whose first page's URL names a valid filter in Browse keeps it for the tab in
  `sessionStorage` (`Const.sessionStore.showTriaged`, written by `seedFromLocation` through `adoptTabTriaged`), ahead
  of the browser's: Triage's "Show all results (in new tab)" and the Detail panel's People search open Browse with
  `triaged=true`, and the tab keeps showing triaged items through every place, view and reload, while other tabs and
  the saved switch are untouched. A first page naming none, or naming it in another view, marks the tab as following
  the browser (`browser`); a later page's URL (a reload, a pick sent to Browse from Triage) lasts its search alone.
  Flipping the switch in the tab is the browser's choice, and the tab follows the browser from then on. A link opens
  its tab with an empty `sessionStorage`, as `noopener` (implied by `target="_blank"`) leaves nothing copied.
- `seesTriaged` (`context.seesTriaged()`, passed by `index.scala.html`) is false for a Guest, who is refused
  `triaged=true` (a 403): its store is seeded none, reads nothing remembered, and keeps a `triaged=false` from its URL.
- A search that leaves the Trash for Browse is sent without the filter, which Browse then seeds; a panel search sent to
  Browse from Triage carries its pick.
- The People tab, the explorer's folder tree and Location list, and the panel's form request read it, so their rows and
  counts follow it (**People tab**, **Folder asset counts**, **Locations**, **Advanced search panel**).

**Refused combinations and hand-edited URLs.** The store settles what the server would refuse, so no stored state
produces a 400.

- `withoutRefusedCombinations` runs on seeding and after every change: `q` or a panel filter leaves the trash for the
  repository view; a reversed date range is dropped; a Filtered search (`combinesFilters`, the server's rule) drops an
  album and a subset; `sort=relevance` without `q` and `sort=similarity` without a description drop the sort, while a
  column sort stays.
- `normalize` turns any value the server would refuse into the default: `rpp` outside 1 to `Const.search.maxRpp`, an
  unknown `subset`, `peopleMatch` or `triaged` (`ALLOWED_VALUES`), a non-ISO day, an empty or overlong description,
  repeated or excess IDs. The `Const.search` limits are the client's copies of the server's (`Const.Search.MAX_RPP`,
  `MAX_DESCRIPTION_LENGTH`, `SearchRequestParser.MAX_IDS`); change them together.
- A parameter at its default is left out of the request, so a default is never spelled out on both sides. The
  exception is `view`, always sent, whose values match `Const.Search.View.*` verbatim.

**Search input.** `#searchForm` in `includes/nav` is in every page's nav (**Nav refresh**). `bindSearchInput()`
(`js/search-results/search-input.js`) binds it on the pages that run `FrontendApp.start()`; elsewhere (import,
settings) the form's native GET of `/r/:repoId` opens Browse with the text as `q`. The input holds no state: an
Alpine effect writes `searchParams.q` into it. An empty submit with no `q` in the store does nothing, so it never
leaves the folder or view being looked at. Text searches Browse or Triage in place; the Trash page is laid out for
its own view, so from there the store is merged and the browser navigates to `/r/<repoId>?<the store's query string>`.

**What the toolbar offers.** The toolbar offers nothing the server refuses. `includes/search_results` puts the matched
Search text on the fragment (`data-results-q`), and the Sort menu offers "Relevance" only then. A description
(**Describe search** in `altitude/AGENTS.md`) is not a template parameter: it rides on the first filter chip
(`data-app-filter-describe`), and the template reads `isDescribed` off the filters. A described search's Sort menu
offers "Similarity" first and its layout toggle has no Map segment (**Context menus**, **Map view**); sorted otherwise
or grouped, its grid shows the weaker matches last under their header (**Group headers**).

**A description in the store.** `describe` is an ordinary panel filter: seeded from the URL, sent with every request
built from the store (continuations included), and cleared by a place, a view or new quick search text.

- It drops an album, a subset, the map area and the trash from the store, and searches Browse or Triage.
- The layout stays in the store but is left out of the request (`DESCRIBED_UNSENT` in `serializeSearchParams`), as
  the server's URL leaves it out, and applies again once the description goes. So the store's `layout` may say map
  over a grid: ask `showsMap()` (as Curation's closing does), and read the fragment's `data-results-layout` for how
  the page was rendered.
- A panel search with a new or changed description takes the Similarity sort (`applySearchFilters`) whatever sort was
  in force, so it opens most alike first. An unchanged description keeps its sort, and a sort picked later stays. With
  no description left, the Similarity sort is dropped.

**Grouping.** Each Group menu option carries both `groupBy` and `groupDirection`; `location` and `sequence` have a
fixed order and an empty direction, and "No grouping" sets both empty (`null` in the store). The menu offers Sequence
only in Triage. Elsewhere the server groups nothing for `sequence`, while the store and URL keep it, so a return to
Triage groups by Sequence again. There is no page number, grouped or not: the grid continues by its last cell's
`after` cursor.

**What is remembered.** Every parameter lives in the store and the bookmarkable URL. Only the layout
(`Const.localStore.resultsLayout`) and the triage filter (`Const.localStore.showTriaged`) are also remembered in
`localStorage`: `merge` writes a change, and seeding takes the URL first and `localStorage` second, so a map user opens
on the map; the triage filter consults the tab's own choice before `localStorage` (**The triage filter**). Grouping is
not remembered.

**The URL.** The browser URL is authoritative once, at page load: `index.scala.html` seeds the store from
`window.location.search`, so a bookmarked or shared search opens. After that the store is the source of truth, and
the URL the server pushes back (`HX-Replace-Url`) is a projection of it, never read back. The server reads only its own
query parameters: it takes nothing from `HX-Current-URL` but the `#tab` fragment (`UrlService.getBrowserViewUrl`), and
there is no "new search" flag. While Asset detail is open the pushed URL waits for the closing (**Detail navigation**).

**Triggers** are declarative and hydrated centrally by `bindSearchTriggers` (`search-triggers.js`), called from
`js/fragments/index.js` and from the explorer lists that build their rows after their tab has settled
(`reloadFolderTree`, `reloadAlbumList`, `reloadLocationList`):

```html
<a data-app-search="click" data-app-search-person-id="abc">          <!-- literal parameter -->
<button data-app-search="click" data-app-search-sort="filename0">     <!-- a choice menu's option: literals too -->
<button data-app-search="click" data-app-search-group-by="dateTaken" data-app-search-group-direction="desc">
<button data-app-search="click" data-app-search-bbox="">             <!-- an empty literal clears the parameter -->
```

The hydrator is the single owner of where a trigger's click goes in the current view (`routeOf`), so the rule is not
in markup and holds for every trigger:

- **Trash** has no explorer: a trigger carrying `folderId` silently does nothing.
- **Triage** finds only triaged assets: a trigger naming the root folder does nothing (`isRootFolder`), since every
  triaged asset is there. Any other searches, and a folder, Person or Location without triaged assets gets the empty
  state (**Results title**). An empty value searches, so the Results title's × still clears a scope there.
- Everything else searches.

`runSearch` called directly is not routed, so the caller decides, as the `personMerged` listener does by searching only
when the search names one of the merged people (**Event Flow**). Its `transient` option holds per-request values that
must never reach the store (`isContinuousScroll`, a continuation's `after` with the layout and grouping its fragment was
rendered with, the crowded-pin panel's grid layout); `target`, `swap` and `source` are documented in `search.js`. A
server-side action that should change what is displayed reports a custom event and lets JS run the search, as the
people merge does with `personMerged`, rather than redirecting to a search URL of its own.
