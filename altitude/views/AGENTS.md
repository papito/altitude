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

## Where things are

| Under `altitude/` | What it holds |
|---|---|
| `views/*.scala.html` | Full pages |
| `views/includes/` | Fragments included into a page or another template |
| `views/htmx/` | Partials that `routes/web/partial/` returns |
| `static/js/` | ES modules by concern: `fragments/`, `listeners/`, `search-results/`, `assets/`, `edit/`, `map/`, `dragdrop/`, `stores/`, `common/`, `alpine/components/` |
| `static/css/` | `core.css` (tokens and shared components), then a file for each template |

`index.scala.html` is the main app. The Import, Users, Custom fields, Help and settings pages carry the nav outside it,
each with a page module that calls `startNavPage()`. The login, the setup and the migration page have no nav. A page's
state is in the Alpine stores, and the search parameters store is the one source of what is searched (**Alpine.js
Stores** in `docs/ui/wiring.md`, **Search parameters** in `docs/ui/search-panel.md`).
