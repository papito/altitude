# Frontend – Agent Guide

The rules for every change to Twirl templates, `altitude/static/js/` and CSS, on top of
[altitude/AGENTS.md](../AGENTS.md). Each screen and shared component has a topic guide: see the root
[AGENTS.md](../../AGENTS.md).

## Do

### Checking in the browser

- If localhost:8080 is unreachable or shows the setup form, ask the developer to run `make db` and `make watch`.
- Fill an empty Library, on a scratch instance or the dev server, by importing the folder that `make sample-images`
  prints; its `people/` and `groups-of-people/` subfolders give faces and People. The Scala tests' fixtures
  (`altitude/test/resources/import/`) are only for what those photos lack, such as GPS and orientation (`images/exif/`).
- Every page redirects to `/login` unless `dev.user` and `dev.password` are set in `application-dev.conf` (project root,
  gitignored).
  - If the two lines are commented out, uncomment them for the check without asking, and comment them out after.
  - They are read once at startup and `make watch` does not watch the file, so make a real edit to a watched source (CSS
    or Scala; touching a timestamp does not count). The gate is gone once `/` redirects to `/r/<repoId>`.
  - Never repeat the two values anywhere: doc, log, commit or reply. If the file or the lines are missing, ask the
    developer.
- Keep a module that `scripts/test-js/` imports as free of the DOM as it is.

### Templates and JS

- A template takes a route's URL from `Urls` (`hx-get="@Urls.Album.tab()"`; **Route Layout**,
  `docs/requests-and-access.md`).
- An action control is rendered, or bound, only where the account may use it (**Controls follow Permissions**,
  `docs/ui/pages.md`).
- A partial carries markup only. Its behavior is declared by `data-app-*` attributes
  that `static/js/fragments/` hydrates (**Template Layout**, `docs/ui/wiring.md`).
- A request that is not htmx's goes through the shared HTTP client `static/js/http/client.js`.
- JS finds an element by its `data-*` identity, never by its position or a class (**DOM Addressing Convention**,
  `docs/ui/wiring.md`), and a store by `Const.state.*` and `Const.context.*`.
- Feature logic lives in the module folder of its concern, never in `frontend-app.js` (**JS Directory ↔ Template
  Mapping**, `docs/ui/wiring.md`).
- The snackbar is written through `showSuccessSnackBar`, `showInfoSnackBar`, `showWarningSnackBar` and
  `showErrorSnackBar` alone.
- This is **htmx 4**, whose events, attributes and defaults differ from earlier versions: read **HTMX 4 conventions**
  (`docs/ui/wiring.md`) before you write an `hx-` attribute or an htmx listener.

### CSS

- Use the fewest properties, tags and CSS/HTML features that do the job. Always prefer CSS Grid and Flexbox.
- Do not assume aesthetic preferences. Read the usage notes of the style guide (`views/style_guide.scala.html`, dev only,
  `/style-guide/r/:repoId`) before choosing a color, spacing or component, and edit it only as **Style guide**
  (`docs/ui/themes.md`) allows.
- CSS is one bundle: `static/css/app.css` `@import`s, in cascade order, `core.css`, `tabs.css`, then one file per
  template under `pages/`, `includes/` and `htmx/`, named after it. The build inlines it into one content-hashed file
  served from `/assets/`, so CSS URLs are absolute or `data:`.
  - A template's styles go in its own file (the folder tree's in `htmx/folders.css`).
  - The bundle applies on every page: scope a rule by an element only its template renders (usually an ID), and a
    page's own rule by its body class at zero specificity (`:where(body.setup) main`).
  - A Scala value reaches CSS as a custom property the template sets on the container (`style="--preview-box: ...px"`).
  - A descendant gets a rule of its own, never a nested one (`& option`).
- **Take every color, spacing, radius, font size, weight, tracking and leading from a `:root` token of `core.css`.**
  Stylelint refuses most literals. An exception that `docs/ui/themes.md` allows says so in a `stylelint-disable-next-line`
  comment with its reason.
- Add a `--theme-*` `light-dark()` pair only when no existing role fits, and a veil token when the color must be
  translucent (**Color tokens**, `docs/ui/themes.md`).
- **Keyboard focus is one ring**, drawn on every control by `core.css`'s `:focus-visible` rule (**Keyboard focus**,
  `docs/ui/themes.md`). A new flow that gives the focus back, or a rebuild that keeps it, goes through
  `js/common/focus.js`.
- Sizes are in rem; border widths, shadow offsets and server-set pixel sizes stay in px (**Spacing and sizes** and
  **Type**, `docs/ui/themes.md`).

### Menus and dialogs

- Folder, Album and Location actions, Add controls and category actions included, open popover dialogs through
  `static/js/common/modal.js`, anchored to the row's ⋯ trigger or the Add button. Add location instead opens a centered
  modal, with room for its map editor. Their context menus stay action lists (**Adding a dialog**,
  `docs/ui/dialogs.md`).
- A control that picks one of several values is a **choice menu**, built by `buildChoiceMenuCtrl`
  (`static/js/common/context-menu-markup.js`) from a server-rendered host of option buttons. Never a `<select>`, which
  stays a form field.
- A dialog is never sent on other assets than the page shows as selected, and one over a whole search or the listed
  matches of a Describe search, a purge or a restore says what it acts on (`docs/ui/batch-ops.md`).
- Every menu panel wears the popover dialog's frosted surface.

## Stack

- **HTMX 4** for server-driven fragments, with no SPA routing, and **Alpine.js** for reactive state.
- **No bundler**: JS is native ES modules, served as written.
- Libraries are vendored in `static/js/lib/`, whose [README.md](../static/js/lib/README.md) lists them with their patches
  and says how to add one (**Adding a library**).
- htmx alone is a plain blocking script, and must stay one: `includes/header_common.scala.html` says why. A library that
  only some views need is never linked by a page: the first view that needs it loads it through
  `js/common/vendor-loader.js`.

## Where things are

| Under `altitude/` | What it holds |
|---|---|
| `views/*.scala.html` | Full pages |
| `views/includes/` | Fragments included into a page or another template |
| `views/htmx/` | Partials that `routes/web/partial/` returns |
| `static/js/` | ES modules by concern: `fragments/`, `listeners/`, `search-results/`, `assets/`, `edit/`, `map/`, `dragdrop/`, `stores/`, `common/`, `alpine/components/` |
| `static/css/` | `core.css` (tokens and shared components), then a file for each template |

`index.scala.html` is the main app. The Import, Users, Custom fields and settings pages carry the nav outside it, each
with a page module that calls `startNavPage()`. The login, the setup and the migration page have no nav. A page's state
is in the Alpine stores, and the search parameters store is the one source of what is searched (**Alpine.js Stores** in
`docs/ui/wiring.md`, **Search parameters** in `docs/ui/search-panel.md`).
