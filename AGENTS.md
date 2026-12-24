# Altitude – agent entry point

This file only routes. Each guide in the two tables opens with a binding **Do** section. Guidance goes in the guide that owns the area, never here; a new guide gets a row.

**Always read [altitude/AGENTS.md](altitude/AGENTS.md)**: the rules for every change, the architecture, the build and test commands. For anything in Twirl templates, `altitude/static/js/` or CSS, also [altitude/views/AGENTS.md](altitude/views/AGENTS.md). Then read every guide whose row matches what you will do. Where a row only touches your task, read that guide's **Do** and the sections it cites.

Guides and code comments cite a section by its name in bold, such as **Lock order**. A cited name belongs to one section: search the guides and `docs/` for it, and keep the name when you edit or move the section.

## Server

| Before you change | Read |
|---|---|
| A table, a column, a DAO, hand-written SQL, a transaction | [docs/database.md](docs/database.md) |
| A lock, a write of several rows or kinds of row, work on another thread | [docs/concurrency.md](docs/concurrency.md) |
| A route, a gate, a Permission, accounts, Libraries, the login, what is logged of a request | [docs/requests-and-access.md](docs/requests-and-access.md) |
| A config key, an environment variable, a Setting, logging, model files, the start or the stop | [docs/runtime.md](docs/runtime.md) |
| An import stage, uploads, the file names that uploads and scans pass over, Import records, videos, how content is served | [docs/import.md](docs/import.md) |
| Watch folders, or anything that scans or deletes files of a directory on the server | [docs/watch-folders.md](docs/watch-folders.md) |
| External folders, or anything given an asset's original file | [docs/external-folders.md](docs/external-folders.md) |
| Recoverable assets, their return, the Recovery window, Purge now, Restore, the External folder history | [docs/external-recovery.md](docs/external-recovery.md) |
| Moving, recycling, restoring, sorting, purging or exporting assets, Library stats, an operation on a whole search | [docs/library-operations.md](docs/library-operations.md) |
| Background tasks: the feed, the footer | [docs/progress.md](docs/progress.md) |
| Folders, albums, Locations, the map, Triage, names and their order | [docs/organizing.md](docs/organizing.md) |
| Search: parameters, pages, sorts, groupings, text and Describe search | [docs/search.md](docs/search.md) |
| Sequences, Image quality, the Scene and Describe models, Curation's rules | [docs/sequences.md](docs/sequences.md) |
| Face detection and recognition, People | [docs/faces.md](docs/faces.md) |
| Image edits: the Edit, its math, the two renderers | [docs/image-edits.md](docs/image-edits.md) |
| Backups, what a Backup holds | [docs/backup.md](docs/backup.md) |
| The jars, the Docker image, the workflows, a dependency with native libraries | [docs/packaging.md](docs/packaging.md) |
| A Scala test or a fixture | [docs/testing-patterns.md](docs/testing-patterns.md) |

## Frontend

| Before you change | Read |
|---|---|
| An htmx attribute or listener, an event, a store, the Selection, a new module or partial | [docs/ui/wiring.md](docs/ui/wiring.md) |
| A dialog, a menu, a form, the snackbar | [docs/ui/dialogs.md](docs/ui/dialogs.md) |
| A Batch op, what it confirms, the Move to folder dialog | [docs/ui/batch-ops.md](docs/ui/batch-ops.md) |
| The results: grid, toolbar (Sort, Group), title, groups, TODO rows, map | [docs/ui/results.md](docs/ui/results.md) |
| What the page searches for: the search parameters store, quick search, the advanced search panel | [docs/ui/search-panel.md](docs/ui/search-panel.md) |
| The explorer: folder tree, albums, Locations, People tabs | [docs/ui/explorer.md](docs/ui/explorer.md) |
| Asset detail, its Detail panel and Edit panel | [docs/ui/detail.md](docs/ui/detail.md) |
| The Curation modal | [docs/ui/curation.md](docs/ui/curation.md) |
| The nav, what a Permission shows, the Import, settings, Users, login and setup pages | [docs/ui/pages.md](docs/ui/pages.md) |
| The look of any component: a color, a size, the themes, the style guide | [docs/ui/themes.md](docs/ui/themes.md) |
| A JS test or its stand-ins | [scripts/test-js/README.md](scripts/test-js/README.md) |

## Reference

- [CONTEXT.md](CONTEXT.md): the glossary. Search it for each term you use or name in code, UI text or docs.
- [docs/ui/user-facing-messages.md](docs/ui/user-facing-messages.md): the words of every dialog and message the app shows.
- [docs/READINESS.md](docs/READINESS.md): security, data safety and operational readiness, what live use needs and where the code stands. Search it for your area first: it lists known gaps.
- [docs/curation-batch-detection.md](docs/curation-batch-detection.md): research and UX notes on Curation.
- [scripts/guide-figures/README.md](scripts/guide-figures/README.md): the user guide's animated figures.
- [altitude/static/js/lib/README.md](altitude/static/js/lib/README.md): vendored libraries.
- [docs/reference/alpine-components/](docs/reference/alpine-components/README.md): Alpine UI component notes.
