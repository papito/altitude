# Date fields: one value, no Presets

## In plain words

A Library can define its own fields for its photos, such as "Mood" or "Shoot day". A field can have a ready-made list to pick
from (Presets), and can let one photo have several values. For a date, neither makes much sense, so a Date field will now hold
one date, typed or picked from a calendar.

| Type | Presets | Several values |
|---|---|---|
| Keyword, Number, URL | Yes | Yes |
| Text, Boolean | No | No |
| **Date** | Yes → **No** | Yes → **No** |

The app already has these two limits for Text and Boolean. We switch them on for Date too, and the form then hides both
switches by itself. The rest is adjusting tests, removing a leftover and correcting the docs.

Two things to know:

- You can still see and edit a date on a photo, but you cannot search by it.
- Date fields that already break the rule are not converted. If a database has one, its Custom fields page will fail.

## Goals

- A Custom field of type Date cannot have Presets.
- A Custom field of type Date cannot have several values.

## Decisions

- **Date fields cannot be used in a search.** Only Presets, and the Yes and No of a boolean field, can. This is accepted.
- **Only the Scala code enforces the rule.** There is no new schema version, no conversion of stored fields and no change to
  the `CHECK` of `custom_field`.
- **Risk:** `CustomField` checks the rule each time a field is read. A stored Date field that has Presets or several values
  makes every read that includes it fail, the Custom fields page too. The dev database of this worktree has no Custom
  fields. No other database was checked.

## Out of scope

- A date range filter for Date fields.
- `custom_field_preset.value_date` and the shared SQL that reads it. Removing the column needs a schema version.

## Tasks

### Group A: The rule

Test first: make the test changes of tasks 1 and 2, see them fail, then do task 3.

1. **Refuse the options on add.** In `CustomFieldServiceTests`, "A Custom field refuses options that its type does not have,
   and an unknown color": add a Date field with Presets, and one with several values. Update the test's comment.
   *Why:* covers the rule where a field is created.
2. **Refuse Presets on edit.** In `CustomFieldChangeTests`, "With Presets turned off, every asset keeps its values…": add Date
   to the types that refuse to turn Presets on. Update the comment.
   *Why:* covers the rule where a field is changed.
3. **Set the limits.** In `CustomFieldType.scala`, give `Date` `canHavePresets = false` and `canBeMultiple = false`.
   *Why:* the model, the form's switches and the "—" in the fields table all follow these two flags.
4. **Move the other tests off Date Presets and several dates.** Update each comment that names the types.
   - `CustomFieldServiceTests`, "A new Custom field reads back with its options…": use a number field for the full set of
     options.
   - `CustomFieldServiceTests`, "A Preset is held to its field's type…": remove the Date case.
   - `CustomFieldChangeTests`, "The values of a Custom field become its Presets…": remove the Date case.
   - `CustomFieldChangeTests`, "With Presets turned off…": remove the Date case from the fields that have Presets.
   - `CustomFieldValueServiceTests`, "A value of each type reads back as it was given…": keep the Date value, remove its
     Preset.
   - `ServerBackups.giveValues`: keep the Date value, remove its Preset.

   *Why:* these set up fields that can no longer exist. Dates as plain values stay covered.

### Group B: Cleanup and docs

5. **Remove `valueInputType`** from `custom-field-form.js`, and its `x-bind:type` from `custom_field_form.scala.html` and
   `custom_field_preset.scala.html`. The inputs keep `type="text"`.
   *Why:* it only gave Date Presets a date picker.
6. **Update the Add field text** in `docs/ui/user-facing-messages.md`: both switches are "not for Text, Date and Boolean", and
   the errors of a Preset lose their Date line.
   *Why:* the form no longer shows them.
7. **Correct the rule in `docs/organizing.md`** (**Custom fields**) that `CustomFieldType` and the `CHECK`s change together. Add
   that the `CHECK` still allows Presets and several values for Date, which `CustomFieldType` alone refuses.
   *Why:* the guide would otherwise be wrong, and a reader could trust the `CHECK`.

The glossary (`CONTEXT.md`, **Custom field**) already has the rule, changed while planning.

## Verification

- After group A: `make compile`, then the changed suites on SQLite and PostgreSQL, the Server backup tests among them.
- After group B: in the browser, add a field and pick each type. Date shows neither switch, and Keyword, Number and URL show
  both. Add a Preset to a Number field. Edit a Date field and save it.
- At the end: `make lint`, then `make test`.
