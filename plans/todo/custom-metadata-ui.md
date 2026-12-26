# Custom fields: the pages, the routes and the drags

## In plain words

Altitude can already keep labels that a Library makes up for itself, such as "Mood" or "Client". But there is nothing to
click yet. This plan adds the screens: one place to make the labels, and three ways to put them on photos.

```
 Custom fields page               makes the labels and their lists of answers
        │
        ▼
 ┌─ One photo ───────────┐   ┌─ Many photos ─────────┐   ┌─ Drag and drop ───────┐
 │ a form beside it      │   │ Tools → Edit fields…  │   │ photos onto an answer │
 │ that photo alone      │   │ see, choose, Apply    │   │ or answer onto photos │
 └───────────────────────┘   └──────────┬────────────┘   └──────────┬────────────┘
                                        └────── both offer Undo ─────┘
```

What happens when photos are dropped on "Rating: 5":

```
 Were all photos chosen with Select all? ──yes──► the dialog opens first
        │ no
 Does the label have a list of answers? ──no──► the dialog asks for the answer
        │ yes
 saved at once ──► "Set Rating to 5 on 4 assets. 2 had another value."  [Undo]
```

| Who | Can |
|---|---|
| A Guest | See the labels on a photo, notes too |
| Someone with Edit metadata | Put labels on photos and take them off |
| Someone with Manage metadata | Make, change and delete the labels and their lists |

The work comes in four parts, each useful by itself: the page, the form beside a photo, the dialog with its Undo, and then
the dragging. Clicking an answer to find its photos comes later.

## Goals

- Give the Custom fields that the server already has (`plans/todo/custom-metadata.md`, branch `custom-metadata`) their
  screens: a page where fields are managed, a form in Asset detail, a dialog for many assets, and drag and drop.
- Add the routes for these screens, and what the services still lack for them.
- Give every change of many assets an Undo, as the app's other Batch ops have one.

The working mock is [custom-metadata-choices-playground.html](custom-metadata-choices-playground.html).

## Before this starts

- `custom-metadata` is merged. This plan was written against its commit `9b1391849`, which has every service named here.
- That merge brings the schema version that the freeze now asks for (`b8b707acf`). **This plan changes no table.**

## Decisions the user would notice

| # | Question | Decision |
|---|---|---|
| 1 | The Custom fields page | A table: color dot, name, type, one or several values, all Presets as chips, number of assets. A filter by name and Add field |
| 2 | Where a field opens | In a dialog over the table, a new one too. Save and Cancel. A new field's type is chosen from six cards |
| 3 | One asset | An open form in the Detail panel: People, **Fields**, Details. Fields with no value are shown too |
| 4 | Which fields are buttons in that form | Boolean fields, and number fields that take one value and have one to five Presets. A second press clears the value |
| 5 | When that form saves | A Preset or a button at once. A short typed value with Enter. A text with its Save button |
| 6 | Leaving with something typed and not saved | A step, a close and closing the panel ask first, as the Edit panel does |
| 7 | An asset that is a Stack's primary | Asset detail changes the asset on show alone. The dialog and the drops take the whole Stack |
| 8 | Many assets | Tools → **Edit fields…** opens a dialog: a row per field with what the assets have now, an action and the new value. Applied whole or not at all |
| 9 | Drag and drop | Assets onto a value in the explorer's new **Fields** tab, or a value onto an asset or the Selection |
| 10 | A drop on a field without Presets | Opens the dialog with that field alone |
| 11 | A drop that replaces other values | Runs at once. The message says how many assets had another value |
| 12 | A drag over a tab or a closed field | Held there, it opens the tab or the field. No drag changes the tab by itself |
| 13 | A long list in the Fields tab | Fields fold as folders do: open at first, the closed ones remembered |
| 14 | A click on a value in the Fields tab | Nothing for now |
| 15 | Undo | In the message after a drop and after the dialog. Not in Asset detail |
| 16 | Guests | See every value of an asset in Asset detail, read-only, texts included. The Custom fields page says so |

Decided without asking, and easy to change:

- **The Fields tab shows for holders of Edit metadata alone**, as it does nothing but give values, and only if the Library
  has a Custom field. Another tab makes the explorer wider for everybody.
- **Custom fields are no Feature.** A Library without fields shows neither the tab, the section nor the menu item.
- **Whoever may not change an asset's values** (a Guest, no Edit metadata, an asset in the Trash) sees only the fields that
  have a value, as text.
- **An Undo of a very large change of texts is not offered**: past 20 million characters of former texts, as they are kept
  in memory.

## Routes

**MM** is Manage metadata, **EM** Edit metadata. Every URL that a template uses goes in `Urls`, and every route gets its
row in `RouteTableTests`.

### The Custom fields page

| Route | Needs | Does |
|---|---|---|
| GET `/custom-fields/r/:repoId` | MM | The page. The filter runs in the browser |
| GET `/htmx/custom-fields/r/:repoId/list` | MM | The rows again after a change |
| GET `…/dialogs/add`, GET `…/dialogs/edit?id=` | MM | The form. An edit has the state it was opened over |
| GET `…/values?id=` | MM | The values that would become Presets, for the switch in the form |
| POST `…/add` | MM | Adds the field with its Presets |
| PUT `…/edit` | MM | Saves the whole form |
| GET `…/dialogs/delete?id=` | MM | "Delete field?" with the number of assets |
| DELETE `…/field?id=&confirmed=` | MM | Deletes it. If the number has changed, the dialog again with the new one |

A save asks first if it would lose something for good: Presets deleted that assets have (`countAssets`), or Presets turned
off while some are unused (`countUnusedPresets`), as those go with the switch. It then changes nothing, and answers the form
again with the numbers and a button that names the loss, such as "Delete and save", which sends the numbers back. If they have
changed by then, the same happens again.

### Asset detail

| Route | Needs | Does |
|---|---|---|
| GET `/htmx/asset/r/:repoId/detail-panel/:assetId` (exists) | Login | Gains the Fields section |
| PUT `/htmx/asset/r/:repoId/asset/:assetId/value` | EM | Adds the value, or sets it in a field of one. Answers the section |
| DELETE `…/asset/:assetId/value?fieldId=&value=` | EM | Removes it. No `value` is a 400, never a clear |
| DELETE `…/asset/:assetId/values?fieldId=` | EM | Clears the field |
| GET `/htmx/custom-fields/r/:repoId/options?fieldId=&q=` | EM | What can be picked: the Presets, or a keyword field's values in use |

### Many assets

| Route | Needs | Does |
|---|---|---|
| POST `/htmx/batch/r/:repoId/dialogs/confirm` (exists) | EM for this op | The dialog, for picked assets or a whole search. `fieldId` alone shows one field; with `value`, filled in |
| POST `/htmx/batch/r/:repoId/edit-fields` | EM | Applies it. A refused value answers the form again at its row. A new Preset also needs MM |
| GET `/htmx/custom-fields/r/:repoId/tab` | EM | The Fields tab |
| GET `/api/custom-field/r/:repoId/list?triaged=` | EM | Its rows: fields, Presets or Yes and No, with counts |
| PUT `/api/custom-field/r/:repoId/values` | EM | A drop, either way round. Answers `changed`, `replaced` and `undo`. Never makes a Preset |
| POST `/api/undo/r/:repoId` (exists) | As the change | The Undo |

## What the services gain

| Need | How |
|---|---|
| Counts of all fields | One query for the page, by the rule of `countAssets`, so that it agrees with the delete dialog. One for the tab per value: live assets, triaged ones only where they are in scope, without those that Stacks hide, as albums count |
| Save a form | One transaction in `CustomFieldService`. If it deletes Presets or switches them, `lockedWithAssets` comes first, over all the assets concerned. Refused if the field has changed since the form opened |
| Say which Preset was refused | The refusals of a form name the row, not only `value` |
| What a selection has now | A tally in SQL, per field the three commonest values with their numbers. `getValues` would load every value of a whole search |
| Several fields at once | One transaction: the assets once, then the fields in the order of their IDs, and the Search documents once at the end |
| A whole search | A twin over `LibrarySearchService.onMatching` |
| One asset alone | The same write without the assets that a Stack hides |
| Undo | A `LibraryChange` with what each changed asset had before |

**The Undo** puts back only what is still as the change left it, field by field. It never breaks a field's rules of that
moment: a value stays away if its field or its Preset is gone, or if the field takes only one value by then. Such an asset
counts as `left`. A Preset that the dialog added stays.

## Tasks

Each group can be reviewed and merged by itself. Write the tests of the server's tasks first and see them fail.

### Group 1: The Custom fields page

1. **Add the counts of all fields, and the Presets of all fields, in one read each.** `countAssets` reads the IDs of one
   field's assets, so a call for each row would be slow.
2. **Add the save of a whole form to `CustomFieldService`**, for a new field and for an edit, with the state it was opened
   over and the numbers confirmed: of assets per deleted Preset, and of unused Presets where Presets are turned off
   (`turnPresetsOff`). The dialog has one Save, so a refusal must leave nothing half done.
3. **Name the refused row in the errors of a form**, so that a bad Preset among twenty shows its reason beside it.
4. **Add the page, its routes and the table**, with the filter, the empty state and the line that Guests can see values.
5. **Add the field's dialog**: type cards for a new field, the type as text for an existing one, colors, the two switches,
   and Presets that are added, renamed, deleted and moved by drag or by the arrow keys. It says what turning Presets off
   loses: the unused ones and their order.
6. **Add "Custom fields" to the Settings menu** for holders of Manage metadata.

### Group 2: Asset detail

7. **Read the values in `AssetService.detailOf`**, in the snapshot of the rest of the panel.
8. **Add the write to one asset alone**, and its three routes. An asset in the Trash is refused with a 409, as the service
   would leave it as it is in silence.
9. **Add the options route**, which the dialog of group 3 uses too.
10. **Add the Fields section** between People and Details: the form, the buttons, and the plain rows for whoever may not
    change values. The colors are eight new tokens with a light and a dark shade each.
11. **Ask before typed text is lost.** The Edit panel's warning serves both, so it takes its words from whoever asks. A
    focused box or button of the form keeps the arrow keys and Space from stepping.

### Group 3: Many assets, and Undo

12. **Add the write of several fields at once**, its twin over a whole search, and the tally of what the assets have now.
13. **Add `BatchOp.EditFields`** with its dialog and submit, by the steps of **A new Batch op**
    (`docs/library-operations.md`), in every view but the Trash.
14. **Add the dialog's script and "Edit fields…" in the Tools menu**, with the messages of the op.
15. **Add the Undo of a change of values**, by the steps of **An operation that gets an Undo**
    (`docs/library-operations.md`).

### Group 4: The Fields tab and the drags

16. **Add the counts per value and the tab's two routes.**
17. **Add the Fields tab**, built from its list as the Location list is, with fields that fold and counts that
    `afterChange` refreshes in place.
18. **Add the drop route and the drop of assets on a value or a field.** Asset drags are bound only for Organize and Trash
    today, so Edit metadata has to bind them too.
19. **Add the drag of a value onto an asset or the Selection.** Both ways end in one function, so that they say the same.
20. **Open a tab or a closed field that a drag is held over.** The app has nothing like it today, and folders and albums
    gain it too. The rows that then appear take the drop, as `interact.dynamicDrop(true)` looks the zones up on every move,
    but they miss `dropactivate`, so the script marks them as targets itself.

Each group also brings its guides in step: `docs/organizing.md`, `docs/library-operations.md`, `docs/concurrency.md`,
`docs/requests-and-access.md`, and under `docs/ui/` `pages.md`, `detail.md`, `batch-ops.md`, `explorer.md` and
`user-facing-messages.md`. **Who may change them** (`docs/organizing.md`) says that no route uses the services yet.

## Tests

The essentials only, as agreed: saving, deleting, who may do what, and Undo. Integration tests run on SQLite and
PostgreSQL.

**`CustomFieldFormTests`** (new, Group 1)
1. A saved form changes the name, the color, the switches and the Presets, and adds, renames, moves and deletes Presets in
   one save.
2. A form with one refused part changes nothing, and names that part (cases: name taken, Preset invalid, Preset twice,
   several values to one while an asset has several).
3. A form opened before another change of the field is refused.
4. A save whose confirmed number is no longer right is refused with the new one, and changes nothing (cases: a deleted
   Preset, Presets turned off).

**`CustomFieldsControllerTests`** (new, Group 1)
5. A field is added, edited and deleted by the routes, and a refused form comes back with what was typed and the reason.
6. A save that deletes Presets in use, or turns Presets off while some are unused, asks first, and runs once the numbers
   are sent back.

**`CustomFieldValueServiceTests`** (grows, Groups 2 and 3)
7. A write to one asset leaves the assets that its Stack hides as they were.
8. Several fields are changed at once, or none if one value is refused (cases: picked assets, a whole search with an
   Exclusion).

**`AssetActionControllerTests`** (grows, Group 2)
9. A value is set, removed and cleared from Asset detail. A refused one answers the section with its reason, and an asset
   in the Trash is refused.
10. The section is a form for a holder of Edit metadata, and for a Guest shows only the fields with a value.

**`BatchControllerTests`** (grows, Group 3)
11. The dialog states what picked assets and a whole search have now.
12. The submit answers how many it changed and an Undo. A new Preset without Manage metadata is a 403 and changes nothing.

**`UndoServiceTests`** (its table of operations gains a row, Group 3)
13. An Undo gives each asset its former values back, with several fields and former values that differ.
14. What has changed since is left (cases: the value changed again, the field deleted, the Preset deleted, the field now of
    one value, the asset in the Trash).

**`CustomFieldControllerTests`** (new, the API, Group 4)
15. A drop answers how many assets it changed, how many had another value, and an Undo. One of a value that is no Preset
    any longer is refused and makes none.

Beside these, `RouteTableTests` needs a row for each new route, which covers who may call it and other Libraries' IDs, and
`batch-op-dialog.test.mjs` fails until it knows the new op.

Not tested, and to be tried by hand: the drags, the fold, the warning about typed text, the counts of the tab, and two
writers that change the same fields.

## Risks

- **A whole search over a large Library** writes a row and a Search document for each asset in one transaction. On SQLite
  every other write waits for it, as for the other whole-search operations.
- **Notes are visible to Guests**, in Asset detail and through the search.

## Left out

- A click on a value that shows its assets, and filters by a field in the search panel.
- Values under the grid's cells.
- An Undo for a change of a field or of its Presets, and for Asset detail.
- The user guide.
- What `custom-metadata.md` leaves for later: merging Presets, default values, reading values from files.

## Glossary updates

`CONTEXT.md` gets these with the first group, once **Custom field** and **Preset** are on trunk:

- **Field value**: one value that an asset has in a Custom field, a Preset or its own. _Avoid_: Tag, Metadata value.
- **Batch op** gains Edit fields in its list, and among the ops whose dialog takes more than a confirmation.
