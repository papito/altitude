# Frontend – Agent Guide

The rules for every change to Twirl templates, `altitude/static/js/` and CSS. Each screen and shared component has a topic
doc in [docs/ui/](../../docs/ui/): the root [AGENTS.md](../../AGENTS.md) says which to read before you start.

## Do

The rules of [altitude/AGENTS.md](../AGENTS.md) **Do** apply here too. For frontend work:

### Checking in the browser

- If localhost:8080 is unreachable or the repo is not initialized (setup form shown), prompt the developer to run
  `make db` and `make watch`. A Library with no assets is filled with the sample images (next point).
- A Library that a check needs filled, on a scratch instance or the dev server, gets the sample images: import the
  folder that `make sample-images` prints, the `images` folder of the public `altitude-doc-images` repository,
  downloaded once into the per-user cache; its `people/` and `groups-of-people/` subfolders give faces and People. The
  files under `altitude/test/resources/import/` are the Scala tests' fixtures: import them only for what the photos
  lack, such as GPS and orientation (`images/exif/`).
- A browser check needs the login out of the way: every page redirects to `/login` unless `dev.user` and `dev.password`
  are set in `application-dev.conf` (project root, gitignored). A form login is lost on each dev server restart (every
  CSS or Scala change under `make watch`).
  - If the two lines are commented out, uncomment them for the check without asking, and comment them out after.
  - They are read once at startup and `make watch` does not watch the file, so the server must restart: make a real
    edit to a watched source (CSS or Scala; touching a timestamp does not count). The gate is gone once `/` redirects to
    `/r/<repoId>`.
  - Never repeat the two values anywhere: doc, log, commit or reply. If the file or the lines are missing, ask the
    developer.
- Run no Scala tests for a frontend-only change. After a change to a module that `scripts/test-js/` imports, run
  `make test-js`, and keep such a module as free of the DOM as it is.

### Templates and JS

- A template takes a route's URL from `Urls` (`hx-get="@Urls.Album.tab()"`), never from a path written in it
  (**Route Layout**, `docs/requests-and-access.md`).
- An action control is rendered, or bound, only where the account may use it (**Controls follow Permissions**,
  `docs/ui/pages.md`).
- A partial carries markup only: no `<style>` and no module script. Its behavior is declared by `data-app-*` attributes
  that `static/js/fragments/` hydrates (**Template Layout**, `docs/ui/wiring.md`).
- A request that is not htmx's goes through the shared axios client `static/js/http/client.js`, never raw `fetch()`.
- JS finds an element by its `data-*` identity, never by its position or a class (**DOM Addressing Convention**,
  `docs/ui/wiring.md`). It reaches a store by `Const.state.*` and `Const.context.*`, never by the key's string.
- Feature logic lives in the module folder of its concern, never in `frontend-app.js` (**JS Directory ↔ Template
  Mapping**, `docs/ui/wiring.md`).
- The snackbar is written through `showSuccessSnackBar`, `showWarningSnackBar` and `showErrorSnackBar` alone.
- This is **htmx 4**, whose events, attributes and defaults differ from earlier versions: read **HTMX 4 conventions**
  (`docs/ui/wiring.md`) before you write an `hx-` attribute or an htmx listener.

### CSS

- Use the fewest properties, tags and CSS/HTML features that do the job. Always prefer CSS Grid and Flexbox.
- Do not assume aesthetic preferences (color, spacing, padding) unless specified. The style guide
  (`views/style_guide.scala.html`, dev only, `/style-guide/r/:repoId`) records the design conventions: read its usage
  notes before choosing a color, spacing or component, and edit it only as **Style guide** (`docs/ui/themes.md`) allows.
- CSS is one bundle: `static/css/app.css` `@import`s, in cascade order, `core.css`, `tabs.css`, then one file per
  template under `pages/`, `includes/` and `htmx/`, named after it. The build inlines it into one content-hashed file
  served from `/assets/`, so CSS URLs are absolute or `data:`.
  - A template's styles go in its own file (the folder tree's in `htmx/folders.css`), never in a `<style>` block.
  - The bundle applies on every page: scope a rule by an element only its template renders (usually an ID), and a
    page's own rule by its body class at zero specificity (`:where(body.setup) main`).
  - A Scala value reaches CSS as a custom property the template sets on the container (`style="--preview-box: ...px"`).
  - A nested rule extends its parent only by a pseudo-class or pseudo-element (`&:focus-visible`,
    `&::picker(select)`); a descendant gets its own rule, because the design tweaks panel's element picker matches with
    `closest()`, which cannot match a nested descendant selector (`& option`).
- Reuse `core.css`'s `:root` variables, and never restate a value that a token holds.
- **No color literal in a stylesheet**, named colors included. A rule writes a theme color (`--theme-*`), a semantic
  color (`--success-color`, `--warning-color`, `--error-color`, `--info-color`) or `--shadow-color` by its token. A new
  color is a theme color written in the rule; a new `--theme-*` `light-dark()` pair only when no role fits; a new veil
  token when it must be translucent (**Color tokens**, `docs/ui/themes.md`).
- **Keyboard focus is one ring**, drawn on every control by `core.css`'s `:focus-visible` rule. No rule removes an
  outline, but for the three kinds of field that **Keyboard focus** names (`docs/ui/themes.md`). A new flow that gives
  the focus back, or a rebuild that keeps it, goes through `js/common/focus.js`.
- **Spacing is a `--space-*` step** or a role token over one; a radius, a font size, a weight, a tracking and a leading
  are tokens too. Steps and sizes are in rem; border widths, shadow offsets and server-set pixel sizes stay in px. The
  few literals allowed are listed under **Spacing and sizes** and **Type** (`docs/ui/themes.md`).

### Menus and dialogs

- Folder, Album and Location actions, Add controls and category actions included, open popover dialogs through
  `static/js/common/modal.js`, anchored to the row's ⋯ trigger or the Add button. Add location instead opens a centered
  modal, with room for its map editor. Their context menus stay action lists (**Adding a dialog**,
  `docs/ui/dialogs.md`).
- A control that picks one of several values is a **choice menu**, built by `buildChoiceMenuCtrl`
  (`static/js/common/context-menu-markup.js`) from a server-rendered host of option buttons. Never a `<select>`, which
  stays a form field.
- A dialog is never sent on other assets than the page shows as selected, and one over a whole search, a purge or a
  restore says what it acts on (`docs/ui/batch-ops.md`).
- Every menu panel wears the popover dialog's frosted surface.

## Stack

- **HTMX 4**: server-driven HTML fragments, no SPA routing
- **Alpine.js**: reactive state and UI behavior
- **No bundler**: JS is native ES modules (`<script type="module">`, `import`/`export`), served as written
- Libraries are vendored in `static/js/lib/`; its [README.md](../static/js/lib/README.md) lists versions, sources and
  patches, and how to add one (**Adding a library**). They are htmx, Alpine and its focus plugin, axios, interact.js
  (drags, the Crop tool), Split.js (People tab), Viselect (box selection), Leaflet (Location pin editor, map),
  supercluster (map clustering), media-chrome (video player), Flatpickr (date ranges) and tokentweak (the dev-only
  design tweaks panel, loaded on no page: **Design tweaks**, `docs/ui/themes.md`)
- Only htmx blocks the first render. Other plain library scripts are `defer`; htmx is not, so it starts on
  DOMContentLoaded after its deferred extensions and the modules (deferred, it would start before them). Libraries
  only some views need (Leaflet, supercluster, media-chrome, Flatpickr, with their stylesheets) are never linked by a
  page: the first view that needs one loads it through `js/common/vendor-loader.js`

## Where things are

| Under `altitude/` | What it holds |
|---|---|
| `views/*.scala.html` | Full pages |
| `views/includes/` | Fragments included into a page or another template |
| `views/htmx/` | Partials that `routes/web/partial/` returns |
| `static/js/` | ES modules by concern: `fragments/`, `listeners/`, `search-results/`, `assets/`, `edit/`, `map/`, `dragdrop/`, `stores/`, `common/`, `alpine/components/` |
| `static/css/` | `core.css` (tokens and shared components), then a file for each template |

`index.scala.html` is the main app. The Import, Users and settings pages carry the nav outside it, each with a page module
that calls `startNavPage()`. The login, the setup and the migration page have no nav. A page's state is in the Alpine
stores, and the search parameters store is the one source of what is searched (**Alpine.js Stores** in
`docs/ui/wiring.md`, **Search parameters** in `docs/ui/search-panel.md`).
