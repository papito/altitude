# Custom fields: metadata that a Library designs for itself

## In plain words

Today a photo has a name, a date and a place in a folder. It has nowhere to say "this was for Acme" or "the mood is calm".
This plan lets an Admin make up such labels, called **Custom fields**, and lets people fill them in.

```
 Custom field "Mood"               a label that the Admin designs: a type, maybe a color
   ├─ Preset: calm  ◄──────┐       the answers to pick from, if the Admin wants a fixed list
   ├─ Preset: wild         │
   └─ Preset: sad          │ points at
                           │
 beach.jpg ── Mood ────────┘       change "calm" to "peaceful" once, and every photo says so
 beach.jpg ── Photographer: Ana    a field with no list takes whatever is typed
```

What happens when someone gives a photo a value:

```
 Is it the right kind of value? ──no──► refused, and no photo changes
        │ yes
 Does the field have a list? ──no──► saved
        │ yes
 Is the value on the list? ──yes──► saved
        │ no
 Did they ask to add it, and may they? ──no──► refused
        │ yes
 added to the list, then saved
```

| The Admin… | What the photos see |
|---|---|
| Renames an answer | All of them show the new name |
| Deletes an answer or a field | It goes from all of them, after the Admin confirms how many |
| Turns a list on | Whatever people typed so far becomes the list |
| Turns the list off | Nothing changes, and anything can be typed again |

The search box finds photos by these words. There is nothing to click yet: this builds the part under the hood, and the
pages come later.

## Goals

- An Admin designs the metadata of a Library: its own named fields, each of a type. The idea is that of Extensis
  Portfolio's custom fields.
- The types are keyword, text, date, number, boolean and URL. Number holds whole numbers and fractions, and 15 reads back
  as 15.
- Text has no options. Every other type can have a color, and every other type but boolean can have a list of preset
  values that grows later.
- Text and keyword are stored in the same type of column, `TEXT`, so their greatest length can be raised at any time.
- **Backend only**: the schema, the services, the text search and the tests. No page, no route.
- It starts from scratch. The old user metadata code was removed first (commit `ef5655781`), and this design takes
  nothing from it.

## Decisions the user would notice

| # | Question | Decision |
|---|---|---|
| 1 | Who can add to a list of Presets, and when? | Whoever holds the new Permission **Manage metadata**, which an Admin always does. They can add a Preset while they give an asset a value, without going to the page that manages the fields. Everyone else picks from the list |
| 2 | One value or several? | The field says. Text and boolean always hold one. A new keyword field holds several, and a new date, number or URL field holds one |
| 3 | What has the color? | The field, one color for all its values. A Preset has none |
| 4 | How is a color kept? | As one of eight names: red, orange, yellow, green, teal, blue, purple, pink. The stylesheet will give each a light and a dark shade |
| 5 | A Preset or a field in use is deleted | It goes from every asset, with no undo. The caller confirms the number of assets it was shown, and is refused with the new number if that has changed |
| 6 | A field with values gets its first Presets | The values that assets already have become the Presets, so no asset loses one. If Presets are turned off again, every asset keeps its values |
| 7 | Search | The Search text finds keyword, text and URL values. Filters by a field wait for the search panel |
| 8 | Many assets at once? | Any set of assets, whole or not at all. One asset is a set of one |
| 9 | Routes? | None in this step |
| 10 | Order | Presets are in the order that the Admin gives them. Fields are by name, in natural order |
| 11 | Does a value change the asset's Date Updated? | Yes, when it is given, changed or cleared on the asset. A change of the field or of its Presets does not |

### What each type takes

| Type | Takes | Limit | Two values are the same when |
|---|---|---|---|
| Keyword | One line of text | 250 characters | Their Name keys are equal: *Calm* and *calm* |
| Text | Any text, with line breaks | 10,000 characters | An asset has one alone |
| Date | A calendar day, with no time | Years 1 to 9999 | They are the same day |
| Number | A whole number or a fraction, with a sign or without | 15 digits in all | They are the same number: 4.5 and 4.50 |
| Boolean | True or false. No value is not false | | An asset has one alone |
| URL | An absolute `http` or `https` address | 2,048 characters, in its ASCII form | Their ASCII forms are equal |

Spaces around a value are dropped, and a blank value is refused. 15 digits is what SQLite keeps exactly in a decimal
column. A longer number would be another number on SQLite than on PostgreSQL.

## Design

### Data model

Three tables, all scoped to a Library, in both `all.sql` files.

| Table | Holds | Keys and checks |
|---|---|---|
| `custom_field` | `name`, `name_key`, `name_sort`, `field_type`, `color`, `is_multiple`, `has_presets` | Unique `(repository_id, name_key)`. A `CHECK` allows text no color, no Presets and one value, and boolean no Presets and one value |
| `custom_field_preset` | `field_id`, `position`, and a value | Unique `(field_id, value_key)`. Goes with its field |
| `custom_field_value` | `asset_id`, `field_id`, and either a `preset_id` or a value of its own | Unique `(asset_id, field_id, preset_id)` and `(asset_id, field_id, value_key)`. A `CHECK` holds that it has one of the two, never both. Goes with its asset, its field or its Preset |

- **A value** is one of `value_text` (keyword, text, URL), `value_number`, `value_date` and `value_boolean`, beside
  `value_key`: the text that makes two values of the field one value, and NULL for text.
- **An asset points at a Preset and never copies it.** So a renamed Preset is one row written, whatever the number of
  assets.
- **A value's Preset is of the value's own field and Library**, by a foreign key over all three columns.
- **`has_presets` is a column of its own**, not read off the list. If it were, deleting the last Preset would open the
  field to any value.
- `value_date` is the first `DATE` column, so the JSON copy needs a form for it on both engines.

### Services

- `CustomFieldService` defines the fields and their Presets.
- `CustomFieldValueService` reads, adds, removes and clears the values of a set of assets.
- Both name what they need as constructor parameters (**Wiring a service**, `altitude/AGENTS.md`).

**A value that is no Preset.** Adding values takes a flag that says whether a new one may become a Preset. Without the
flag it is refused as invalid. With the flag and without Manage metadata it is a `ForbiddenException`. So a typo never
becomes a Preset by itself.

**Which assets are written.** The live ones of the set, in Triage and External ones too, with those that a Stack hides
behind its primary. Those in the Trash are left out, and keep the values they have. The answer is how many changed.

### Locks

| Writer | Takes |
|---|---|
| Values added, removed or cleared | The assets (`AssetDao.lockLiveStacks`), share of the field, its Presets, the values |
| A field or a Preset deleted, Presets turned on or off, several values made one | The assets that hold a value in it, the field, its Presets, the values |
| Any other change of a field or its Presets | The field, then its Presets |

A writer of the second row finds its assets by a read made before its locks. Once it holds the field no value can be
added, so it reads them again, and is refused if they are not the ones it locked.

### Text search

- **Presets are a Search source of their own**, read by name as the search runs, as People and Locations are. So a renamed
  Preset is found by its new name in the next search, with nothing to reindex. It is worth as much Relevance as an album.
- **Values of an asset's own go into its Search document**, after the words of the file name.
- **A URL is searched without its scheme**, or *https* would find every asset that has one.
- **`SearchService.indexAsset` reads the values itself**, so that no caller, such as a rename, can write a document
  without them.

## Tasks

Each group can be reviewed and merged by itself. In each, write the tests first and see them fail.

### Group 1: Fields and their Presets

1. **Add the tables `custom_field` and `custom_field_preset`** to both `all.sql` files, with their row classes, triggers
   and indexes. A field needs a home before an asset can have a value in it. No schema version is added (**Schema
   migrations**, `docs/database.md`), so every dev database has to be recreated.
2. **Add the models `CustomField`, `CustomFieldType`, `FieldColor` and `Preset`.** The type alone says whether a field can
   have a color, Presets or several values, so the services, and later the forms, ask one place.
3. **Add `FieldValue`, which reads a typed value from text for each type**, and gives its key and its plain form. Presets
   and assets hold values under the same rules, so the rules are written once.
4. **Add the DAO and `CustomFieldService`**: add, rename, recolor and list fields; add, change and reorder Presets. A name
   follows **A new named thing** (`docs/organizing.md`), with a limit of 80 characters.
5. **Add the Permission Manage metadata**, on the next free bit, 10. The account form lists every Permission, so it shows
   there at once. Bring `docs/requests-and-access.md` and the two lists of Permissions in
   `docs/ui/user-facing-messages.md` in step.

### Group 2: Values on assets

6. **Add the table `custom_field_value`** to both `all.sql` files, with its row class, trigger and indexes.
7. **Add a form for `DATE` to the JSON copy** on both engines (`JsonCopy.FORMS`). Without it, every Backup with a JSON
   copy fails.
8. **Add the DAO and `CustomFieldValueService`**: read the values of a set of assets, add, remove and clear them. Values
   are read by field in name order, then in the order of the Presets, or in natural order in a field without Presets.
9. **Stamp Date Updated on the assets whose values changed**, and on no other, in one statement. The values are in a table
   of their own, so the trigger on `asset` does not see them.
10. **Let a holder of Manage metadata add a Preset with the value**, behind the flag described above.

### Group 3: Changes to a field that has values

11. **Add the number of assets that hold a value in a field or a Preset, and the two deletes that take that number.**
    Nothing else guards data that people typed.
12. **Turn Presets on and off for a field that has values.** Values that are the same become one Preset, spelled as most
    assets have it. The new Presets are in natural order.
13. **Let a field go from one value to several at any time, and back only while no asset has more than one.** The refusal
    gives the number of assets that do.

### Group 4: Text search

14. **Add the Search source for Presets**, with an index in each direction on `custom_field_value`: one that leads with the
    Preset and one that leads with the asset (**Two ways to match**, `docs/search.md`).
15. **Put an asset's own values into its Search document**, and write it again in the transaction of every change to them.
    That includes a field deleted and Presets turned on or off, which write the documents of every asset concerned.

### Group 5: Guides

16. **Add a section on Custom fields to `docs/organizing.md`**: the data model, who may do what, and what a change to a
    field does to its values. Name it in that guide's row of the root `AGENTS.md`, which is at its 5 KB limit, so shorten
    another row by as much.
17. **Add the writers above to `docs/concurrency.md`**, and the Presets and the values to `docs/search.md` and to the
    Search document in `CONTEXT.md`.

## Tests

All are integration tests on SQLite and PostgreSQL unless noted. The user lifted the limit on tests per file for this
feature. A test marked **two writers** runs two threads, and has to be seen failing on PostgreSQL without its lock.

### `CustomFieldServiceTests` (Group 1)

1. A new field reads back with its type, color and number of values, and with the defaults of its type.
2. Options that a type does not have are refused: a color, Presets or several values on text; Presets or several values
   on a boolean; an unknown color on any.
3. Field names that are blank, too long or hold a control character are refused, on an add and on a rename.
4. Field names that differ only in letter case or in how they are encoded are duplicates in one Library, and not across
   two.
5. Fields are listed in natural order of their names.
6. New Presets go to the end, and a new order is kept.
7. An order that leaves a Preset out, names one twice or names another field's is refused.
8. A Preset is held to its field's type, and one that is the same value as another is a duplicate (one case for each
   type).
9. A Preset cannot be added to a field that does not use them.
10. Of two adds of one Preset at the same time, one is made and the other is a duplicate (**two writers**).

### `FieldValueTests` (unit, Group 1)

11. Each type reads its valid values and refuses the rest. Among those refused: an exponent, 16 digits, `NaN`, the 30th of
    February, year 0, a line break in a keyword, and a `javascript:` or relative URL.
12. A value reads back in its plain form: 15.0 as 15, 4.50 as 4.5, 0.00001 with no exponent, a keyword without the spaces
    around it.
13. Lengths are counted in characters, not in bytes, at the limit and one past it.

### `CustomFieldValueServiceTests` (Group 2)

14. A value of each type is stored and read back the same on both engines.
15. A new value replaces the one in a field of one value, and joins those in a field of several.
16. A value that an asset has already, in another spelling too, is not added twice.
17. Two values at once are refused in a field of one value.
18. A value is removed and a field is cleared without touching the asset's other fields. False stays apart from no value.
19. A selection takes the assets that a Stack hides, those in Triage and External ones, leaves out the Trash, and answers
    how many changed.
20. One invalid value, or one unknown asset, leaves every asset of the selection as it was.
21. Date Updated moves for the assets that changed and for no other. A value that was there already moves nothing.
22. A value that is no Preset is refused without the flag, even to an Admin. With the flag it is forbidden without Manage
    metadata, and becomes a Preset at the end of the list with it.
23. A refused value leaves no new Preset behind.
24. Values are read by field name, then in the order of the Presets, or in natural order: 2 before 10, and days from the
    earliest.
25. A recycled asset keeps its values and has them after a restore. A purged one leaves no row.
26. Two values added to one asset at the same time are both kept (**two writers**).
27. Two values set at the same time in a field of one value leave one (**two writers**).
28. A value added while its Preset, or its field, is deleted is refused or goes with it, and leaves no row behind (**two
    writers**, one case for each).
29. A value is added to more assets than a statement has parameters (`SkipCi`).

### `CustomFieldChangeTests` (Group 3)

30. A renamed Preset reads back on every asset, writes no asset and moves no Date Updated. A name in use is refused.
31. A deleted Preset goes from its assets alone, and their other values stay.
32. A deleted field takes its Presets and values with it. Other fields stay, and its name is free again.
33. A delete with a number that is no longer right is refused with the new number, and deletes nothing.
34. A field whose last Preset is deleted takes no value until it gets a Preset or stops using them.
35. Values become Presets in natural order. Spellings of one value become one Preset, spelled as most assets have it, and
    no asset loses its value (cases for keyword, date and number).
36. With Presets turned off, every asset keeps its values, and the field takes any value again.
37. A field goes from several values to one only while no asset has two, and the refusal gives how many do.
38. No value is left without a Preset when one is added while Presets are turned on (**two writers**).
39. No asset has two values when one is added while the field goes from several to one (**two writers**).

### `SearchServiceTests` (Group 4)

40. The Search text finds keyword, text and URL values, Presets or not, by a word, a prefix and a phrase. It finds no
    date, number or boolean, and *https* finds nothing.
41. The next search follows a value that was added, removed or cleared, and a field or Preset that was deleted.
42. A renamed Preset is found by its new name and not by its old one, and no Search document is written.
43. Values are found as before once Presets are turned on, and once they are turned off again.
44. An asset is still found by its values after it is renamed.
45. A term in the file name and one in a value find the asset together. An excluded value leaves it out.
46. Another Library's values and Presets find nothing.
47. Both paths of the Search text read the Presets of an asset through their indexes alone (`SkipCi`).

### Tests that exist and grow

48. `RepositoryIsolationTests`: another Library's field, Preset and value are neither read nor changed. The database
    refuses each reference across Libraries, and a Preset of another field.
49. `RowColumnTests`: the three new tables, alike on both engines.
50. `JsonCopyTests` and `ServerRestoreTests`: a value of every type comes through a Backup, from either engine into either.
51. `PermissionsTests`: Manage metadata is on bit 10.
52. `ExternalDirectories.workOn`, `workOf` and `rowsMadeOf`: an asset is also given a value of its own and a Preset. The
    External folder suites then prove that a refresh, a return and a Restore keep both, and that a purge deletes both.

## Assumptions

Not asked, and easy to change:

- Giving an asset a value takes the Permission **Edit metadata**. The routes will ask for it, as no service does for the
  other edits.
- A field's type never changes.
- A field's name has at most 80 characters, as a Library's has.
- A boolean field can have a color.

## Risks

- **Turning Presets on or off, or deleting a field, writes the Search document of every asset with a value in it.** On
  SQLite that holds up every other writer until it is done.
- **Nothing uses this until the UI does.** The code that was removed stayed unused for years for the same reason.

## Left out

For the UI step:

- The routes, their gates, the page that manages the fields, and values in Asset detail and under the grid's cells.
- A value for all that a search finds, as `onMatching` gives other Batch ops.
- Filters by a field: equal, any or all of several, a range, no value. The advanced search calls its text box Keywords,
  which will read oddly beside keyword fields.
- `AssetWork`, by which the app says what is lost with an External folder's assets, does not count values yet.

For later:

- Merging two Presets. Until then, a Preset with a typo is replaced by hand.
- Colors for single Presets, a number of decimals to show, default values and required fields.
- Values read from a file's own metadata, written into it, or added to an Export.

## Glossary updates

`CONTEXT.md` has **Custom field**, **Preset** and **Manage metadata**, and Manage metadata in the list of **Permission**.
Tasks 9, 14 and 15 add to **Date Updated**, **Search source** and **Search document** as they are built.
