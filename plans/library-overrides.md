# Library Overrides

## Context

Commit c0174589 added the Settings menu (Defaults, User Preferences). Every Setting is server-wide today: one `setting`
table with no `repository_id`, one immutable snapshot in `SettingsService`, read as `app.settings.current` at ~40 call
sites. The goal is a third page, **Library Overrides**, where some Settings (e.g. Cosine distance threshold, Sequence
DINOv2 similarity) get a per-Library value, and every Setting a Library does not override keeps following Defaults.

## What it changes in the current design

1. **Storage.** `setting` is the one table outside the "every row belongs to a Library" rule. Overrides are Library
   rows, so they need their own table with `repository_id`.
2. **"Setting" stops meaning "system-wide".** `SettingDef` needs a scope (Server or Library). The glossary entry and
   **Settings** in `docs/runtime.md` change with it.
3. **The read path needs a Library.** `current` has no Library. A Library-scoped value has to be read where a Library
   is bound (`RequestContext.repository`). Import stages, Video sampling and the refresh queue already bind one through
   `PipelineUtils.withContext`; requests bind it through the decorators.
4. **Cross rules span two layers.** If a Library overrides `enroll_threshold` and an Admin later raises the default
   `keep_threshold`, that Library's effective pair can break. The same goes for `hnsw_ef_search` (server-only) and
   `match_count` (could be per-Library). Rules have to be checked against every Library's effective values, not only
   the Defaults.
5. **Snapshot model.** One snapshot becomes: Defaults plus one effective snapshot per Library that has overrides. All
   of it is replaced in one step on load or save, which keeps the "a reader never sees a half-written set" guarantee.
6. **Already-stored data.** Same as today, but more visible: face and Sequence Settings apply to future imports only.
   Existing Faces, People and Sequences of the Library are not recomputed. Curation and Describe search apply at once.
   No tool re-runs detection or sequencing.
7. **Reset means two things.** On Defaults, Reset fills the registry's `default_value`. On Library Overrides, the button
   reads "Revert to default": it fills the Default (the value saved on Defaults), and Save deletes the override row.

## Each Setting

| Group | Setting | Read where | Library bound? | Verdict |
|---|---|---|---|---|
| Face detection | confidence, NMS | `FaceDetectionService.extractFaces`, set on the thread's YuNet before each detection | Yes (import) | **Library**. Applies from the next detection |
| | box size, smallest face | same | Yes | **Library**. Their cross rule stays inside the scope |
| Face recognition | cosine distance | `FaceRecognitionService` (each asset, each Video), `PersonService.suggestedFor` (request) | Yes | **Library**. People are per Library, so they never conflict across Libraries. Existing People are not re-clustered |
| | match count | `FaceRecognitionService.currentRecognition` | Yes | **Library**, but its rule `ef_search >= 4 × match count` links it to a server Setting: checked for each Library |
| | vector index search width (PG) | `TransactionManager`, `SET LOCAL` as each transaction opens, also widens Describe searches | No: transactions open before and without a Library | **Server** |
| | enroll, keep | `extractFaces` | Yes | **Library**. Stored Faces keep their tier |
| Video | sample interval, max frames, min cluster frames, preview brightness | `VideoService(() => Settings)`, `FaceRecognitionService` | Yes (import, refresh) | **Library**. The function passed to `VideoService` reads the bound Library |
| Triage | gap, DINOv2, SigLIP 2, hash distance | `SequenceService.assign` (import) | Yes | **Library**. Future imports only; existing Sequences stay |
| | 7 Curation rules | `CurationService` when a Curation set is assessed (request) | Yes | **Library**. Takes effect the next time Curation opens |
| Search | Describe threshold, limit, weaker ratio | `SearchService.rankingBy` (request) | Yes | **Library**. The limit is passed to the transaction, so `ef_search` still widens to fit it |
| Map | tile URL, attribution, place-name search, geocoder URL | `SearchResultsController`, `LocationActionController`, `GeocoderService` | Yes | **Server**. Network and privacy policy (who learns what the users look at) is server-wide. Possible later |
| Operations | read statement timeout | `TransactionManager` | No | **Server** |
| | pipeline shutdown timeout | queue drains at stop | No | **Server** |
| | import parallelism | sizes the dispatcher (Restart) | No | **Server** |
| | Watch / External folder scan intervals | one scheduler for all Libraries | No | **Server** |
| | import history days | daily prune, by `forEachRepository` | Yes | **Server**. Feasible as Library, low value |
| | External folder removal limit, recovery days, history days | scans, purges, `RecoveryWindow.of` in ~15 places, Admin controllers | Mostly | **Server** for now. Feasible, since External folders belong to a Library. But it changes data-retention rules, and it adds the history ≥ recovery rule for each Library |

Result: 26 Library-scoped, 14 Server-scoped, 40 in all. No Restart setting and no Flag is Library-scoped.

## Possible paths

**Storage**
- **A. Override table (recommended).** `setting_override(repository_id, name, value, updated_at)`, PK
  `(repository_id, name)`, FK to `repository` ON DELETE CASCADE. No row means "inherit". Repository-scoped like
  every other row, and it keeps per-field history (`updated_at`).
- B. Copy on create: each Library gets every row, and Defaults become a template for new Libraries. Reads are simpler,
  but a change to Defaults would no longer reach existing Libraries. That is a different feature.
- C. A JSON column on `repository`. One table fewer, but JSON in both engines, no per-field `updated_at`, and harder
  to validate and query.

**Read side**
- **Explicit (recommended).** Two snapshot types: `ServerSettings` (Map, Operations, `ef_search`) and
  `LibrarySettings` (the rest). `app.settings.server` and `app.settings.library`. The second reads the bound Library
  and throws when there is none, the same way `RequestContext.getRepository` does. Then the compiler rules out
  reading a Library value without a Library. Every call site is edited, but the edits are mechanical (~40).
- Ambient: `current` returns the bound Library's effective snapshot, and Defaults when no Library is bound. Almost no
  call site changes, but a Library value read on an unbound thread silently gets the Default, and no test would catch
  it.

**Cross rules when Defaults or an override change**
- **Judge each rule on every Library's effective values (recommended).** A save (Defaults or override) is refused when
  any Library's effective set breaks a rule, and the error names the Library. One mechanism covers same-scope pairs and
  the cross-scope `ef_search`/`match_count` rule.
- Override a rule's pair together: overriding one field copies the other's current Default into an override. That is
  simpler for same-scope pairs, but it does not cover `ef_search`/`match_count`.

## Decisions (from the user)

- Only an Admin edits overrides (`@requireAdmin()`, as on Defaults). No new Permission.
- All 26 Library-scoped Settings in the table can be overridden. Map and Operations stay Server.
- The page edits the current Library (`/r/:repoId`).
- A save that breaks a rule in any Library's effective values is refused, and the error names the Library.
- The look of both pages is set in step 5, from the playground (`plans/library-overrides-playground.html`).
- Decided (mine, can be undone): storage path A (the override table) and the explicit read side
  (`server` / `library`), so the compiler rules out reading a Library value without a Library.

## Approach

1. **Registry.** `SettingScope { Server, Library }` on `SettingDef`, set per the table above. Split the accessors into
   `ServerSettings` and `LibrarySettings`, keeping `Settings.validate` working on a merged name→text map. Each
   `CrossRule` also gives the bound each side puts on the other ("{n} or higher", "under {n}"), for the Defaults
   error that names a Library (step 5).
2. **Schema.** `setting_override` in both `all.sql` files (no migration; databases are recreated, **Schema
   migrations**). `SettingOverrideDao` (jdbc/sqlite/postgres variants as other DAOs), repository-scoped.
3. **Service.** `SettingsService` holds one `AtomicReference[SettingsState(defaults, overrides: Map[repoId, Map[name,
   text]])]`, replaced whole. `library` = Defaults merged with the bound Library's overrides (cache the effective
   snapshot per Library). `saveOverrides(edited)` takes only the edited fields: it deletes the row of each one equal to
   the Default and writes the rest. It validates, writes in one transaction and logs at INFO
   ("Library [id] setting [x] overridden [a] → [b]" / "returned to the Default"). `save` (Defaults) also validates
   every Library's effective set, and reports a break under the changed field, naming the Library (step 5). Load
   ignores (WARN) override rows for unknown or Server-scoped names.
4. **Call sites.** Library-scoped readers → `app.settings.library`. Server ones → `app.settings.server`.
   `VideoService(() => app.settings.library)`. `TransactionManager` keeps `() => Option[ServerSettings]`.
5. **Page.** `Urls.Page.libraryOverrides = /settings/library/r/:repoId`, in the Settings menu between Defaults and User
   Preferences. It edits the current Library only and has no Library picker of its own: the nav's Library menu switches
   the current Library.
   - **Defaults** is unchanged, except that each of the 14 system-wide (Server-scoped) Settings has a small
     "System-wide" pill after its label. Map and Operations, where every Setting is system-wide, carry the pill on
     their group heading instead. Vector index search width keeps its own.
   - **Library Overrides** opens with the heading "Library overrides · <Library name>". Under it, a "Show only
     overridden (N)" checkbox hides the Settings that follow Defaults. The page shows only the 26 Library-scoped
     Settings, grouped as on Defaults.
   - On this page, "Default" means the value saved on Defaults, not the registry's `default_value`. A Setting the
     Library does not override shows the Default in its field, as is, with no mark.
   - A saved override has an "Overridden" badge after its label, and an accent chip "Default: <value>" right of the
     reset button: Sequence DINOv2 similarity overridden to 0.72 shows "Default: 0.80". The help line no longer ends
     with "Default: X" on this page.
   - The reset button reads "Revert to default" and shows only on a row that is overridden or edited. It fills the
     field with the Default, and Save then deletes the override row, so the Setting follows Defaults again.
   - Save writes only the fields that were edited. A field saved with the Default's value deletes its override, so a
     later change on Defaults still reaches it, and an untouched page writes no override.
   - Decided (mine, can be undone): the page submits only the fields whose value differs from the one it rendered.
     Otherwise a Defaults change between page load and Save would turn an untouched field into an override, since
     it would still hold the old Default.
   - **Messages**, in the style of `docs/ui/user-facing-messages.md`. Decided (mine, can be undone):
     - Snackbar after Save on Library Overrides: "Settings saved", as on Defaults.
     - On Library Overrides, a rule between two Library Settings is judged on the Library's effective values, with
       the edited fields as `changed`. Its error reads and lands as on Defaults.
     - On Library Overrides, under Match count, when the system-wide Vector index search width is under four times
       it: "Vector index search width is {width} for every Library. Use {max} or lower." `{max}` is the width
       divided by 4, rounded down. The rule's own message would land under the search width, which this page does
       not show.
     - On Defaults, under the field just changed, when the new Default breaks a rule against a Library's override of
       the other Setting: "“{library}” overrides {setting} with {value}. Use {bound} here, or change that
       override." `{bound}` is "{n} or higher", "{n} or lower", "under {n}" or "over {n}", by the rule and which
       side changed: "“Family photos” overrides Smallest face with 60. Use 60 or higher here, or change that
       override." When several Libraries break it, the error names the one with the tightest bound, so a value that
       meets it meets them all.
6. **Gate, routes, tests.** `@requireLogin()`, `@requireAdmin()`, `@rememberRepository()`, like `defaults`. A row
   in `RouteTableTests` for the page and for its form's save.
7. **Docs.** `CONTEXT.md` (Setting, new "Library override", "System-wide" as the UI's word for a Server-scoped
   Setting), `docs/runtime.md` **Settings** / **Reading a Setting** / **Adding a Setting** (scope step),
   `docs/ui/pages.md` (Settings menu, Settings screen), `docs/database.md` if it lists `setting` as the unscoped
   exception, `docs/READINESS.md` if relevant. `docs/ui/user-facing-messages.md` **Settings**: the "System-wide"
   pill, the "Overridden" badge, the "Default: {value}" chip and the new rule errors, written in the style of its
   current messages ("Use Smallest face or higher."). The Stop hook `check-messages.sh` blocks when the app's words
   change and this file does not.

## Critical files

- `altitude/src/altitude/core/models/Settings.scala`: registry, scope, accessor split, validate
- `altitude/src/altitude/core/service/SettingsService.scala`: state, load, save, saveOverrides
- `altitude/src/altitude/core/dao/` (new `SettingOverrideDao` + engine variants), `Altitude.scala` (`object DAO`)
- `altitude/resources/migrations/{sqlite,postgres}/all.sql`
- `altitude/src/altitude/core/routes/web/SettingsController.scala`, `routes/web/partial/SettingsFormController.scala`,
  `Urls.scala`, `views/includes/nav.scala.html`, `views/htmx/settings_form.scala.html` (reused with a mode), new page
  template, `static/js/settings-page.js` (Revert to default, Show only overridden, submit only edited fields),
  `static/css/htmx/settings_form.css` (pill, badge, chip)
- Call sites listed by `grep -rn "settings.current" altitude/src`

## Verification

- TDD (integration): `SettingsServiceTests` (overrides apply for the bound Library only; inherit on clear; Defaults
  save refused when it breaks a Library's rule; load ignores Server-scoped override rows; Library delete cascades),
  `SettingsControllerTests` + `RouteTableTests` (gate, page renders only Library Settings), one import test proving a
  Library's cosine threshold changes recognition in that Library and not in another.
- `make compile`, `make test-unit`, `make test-sqlite`, `make test-controllers`, `make test-psql`.
- Browser: two Libraries, override Sequence DINOv2 similarity in one. Check the "System-wide" pills on Defaults; on
  Library Overrides, the value shown as is, the badge and chip after Save, Revert to default, Show only overridden,
  and the Library menu switch. Change a Default with the page open, then save another field: the untouched field
  stays inherited. Then run Defaults saves that would break an override's rule.
