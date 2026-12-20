# Merging people keeps the name

## Goal

From the Trello card "When merging two people and the target is unnamed but source is - inherit the source"
(https://trello.com/c/s4BCUWqZ/944-when-merging-two-people-and-the-target-is-unnamed-but-source-is-inherit-the-source):

> Imagine there are two people - one is unknown with 50 images. The other one is named, with 4. When merging the Unknown
> person, it should not delete the user-tagged name, and instead the new merged person should preserve the name from the
> other person who has fewer images. If merging the Named person INTO the unknown, even if the named person has fewer
> assets assigned to it, it should still override the larger unknown match, preserving the name. If both people are
> named but the name is different, the app should present a modal asking user which name to assign. Before making
> changes, check that the use case needs to be addressed in the first place.

So, three cases:

1. An Unknown person merged with a named one that has fewer assets: the merged person keeps the name.
2. A named person merged into an Unknown person that has more assets: the merged person keeps the name.
3. Two named people: the user picks which of the two names the merged person keeps.

## What happens today

A Person with no name has a stored name too ("Unknown 42") and `is_named = false`.

Every merge goes through `PersonService.merge` (or `mergeLocked`, from the Detail panel). It decides by the stored rows:
the destination keeps its ID, Hidden state and name; **an unnamed destination takes the name of a named source that is
still live**. This has held since people management was added, and integration tests lock it in ("Known person keeps the
same when merged into Unknown", "A named person merged into keeps its own name, name key and flag", "A merge decides the
merged name from the stored people").

The paths that merge, and what each does with the three cases:

| Path | Direction | Case 1 and 2 | Case 3 |
|---|---|---|---|
| Drag a person onto another (People tab, Split view, the person results title), then the Merge people modal | The person with fewer faces into the other, whichever was dropped on which | Named (fewer) into Unknown (more): the Unknown person takes the name. Holds | The larger one's name wins, silently. **Gap** |
| Rename to a name another live Person holds, then "Merge into {other}…" (`keepDirection`) | The renamed person into the holder | The holder is named, so the name stays. Holds | The user typed the holder's name, so keeping it is what was asked. Holds |
| Detail panel, Change to a named Person for the whole Person (`mergeFacePerson`) | The nameless Face's Person into a named one | The destination is named, so the name stays. Holds | Never: only a nameless Person is merged from there |

So cases 1 and 2 already behave as the card asks, at the service and on every path. Only case 3 needs work, and only on
the drag path. One more thing is worth fixing on the way: in case 1 the modal reads "London (4 faces) → Unknown 7 (50
faces)", which looks as if the name were lost, though it is not.

The sample images are of different people, so a browser check builds the cases from the face fixtures and SQL (task 9).

## Decisions

Each is argued in the **Grilling session** below.

- The Merge people modal itself asks for the name in case 3: a "Keep the name" choice of the two names, the
  destination's (the person with more faces) checked first. No second dialog.
- It asks only on the drag path: after "Merge into {other}…" the user already named the name to keep.
- The merge keeps its direction (fewer faces into more) whichever name is kept; the destination takes the source's name
  when asked. The ID, Hidden state and cover rules do not change.
- The form sends the chosen person's ID (`keepNameOf`); the merge route maps it to "take the source's name" and refuses
  an ID of neither person.
- In case 1 the modal says which name the merged person takes ("Unknown 7 takes the name London.").

## Tasks

### Merge takes the source's name on request (server)

1. `PersonService.merge` and `mergeLocked` take `takeSourceName: Boolean = false`. The destination takes the source's
   name when the source is named and live, and either the destination has none or `takeSourceName` is set. The source is
   soft-deleted before the destination's row changes, as today, so `person_01` never sees the name on two live people.
   Update the method's Scaladoc. Why: case 3 needs the source's name on the destination without reversing the direction.
2. `Api.Field.Person.KEEP_NAME_OF` ("keepNameOf"): the ID of the person whose name the merged person keeps.
3. `PeopleActionController.mergePeople` reads an optional JSON body. `keepNameOf` equal to the source's ID sets
   `takeSourceName`; the destination's ID or no field keeps today's behavior; any other value is a 400
   (`ValidationException`) and nothing is merged. Log at DEBUG which name was kept. The modal's form gets `hx-json-enc`
   here, since the route now reads its body as JSON and refuses another content type.

### The Merge people modal asks for the name (frontend)

4. `showMergePeopleModal` passes the template `chooseName`: both people are named and the request is not
   `keepDirection`.
5. `merge_people_modal.scala.html`: with `chooseName`, a fieldset under the two people, legend "Keep the name", one radio
   per name (`keepNameOf`, the person's ID), source first as in the row above, the destination's checked. Where the
   destination has no name and the source has one, a line "{destination} takes the name {source}." Update the
   template's comment.
6. `css/htmx/merge_people_modal.css`: only what the fieldset needs to sit under the row, from existing tokens.
7. `docs/ui/user-facing-messages.md` **Merge people**: the choice and the line.
8. `docs/faces.md` **Merging two people**: the destination takes the source's name also when the caller asks for it.

### Check

9. Browser check on the worktree's instance (SQLite): import `altitude/test/resources/import/people/`, then shape the
   people with SQL into the three cases (an Unknown person with more faces and a named one with fewer; two named
   people). Drag each pair and check the modal, the result in the People tab and the results title, in both themes and
   by keyboard (Tab to the radios, arrows between them, Return merges). Screenshots in the scratchpad.

## Tests

Integration tests, red first.

- `PersonServiceTests`: "A merge of two named people keeps the destination's name, or the source's when asked". Setup:
  pairs of named people with test Faces. Assertions: without the flag the destination keeps its name; with it the
  destination has the source's name, name key and flag, and the source is merged away holding no name (another Person
  can take the destination's old name). Edge cases: the flag with an unnamed source keeps the destination's name; with a
  source no longer live it takes nothing.
- `PeopleActionControllerTests`: "The merge modal asks which name to keep only for two named people dragged together,
  and says the name a nameless destination takes". Two named people without `keepDirection`: both radios, carrying each
  person's ID, the destination's checked. With `keepDirection`: no radios. A named person with fewer faces and an
  unnamed one: no radios, and the line naming the name taken.
- `PeopleActionControllerTests`: "Merging two named people keeps the name the form chose, and refuses an ID of neither".
  `keepNameOf` = the source's ID: the destination is stored under the source's name. Edge cases: an ID of a third
  person is a 400 and both people stay as they were.

## Glossary

No new term. Docs say "a Person with no name" or "Unknown person", never "unnamed person" (the glossary's _Avoid_).

## Grilling session

1. **Does the card need any change at all?** Only case 3. Cases 1 and 2 hold today on every path (see **What happens
   today**), proven by existing integration tests. Other options: rewriting the merge naming (nothing to fix), or
   writing new tests for cases 1 and 2 (the existing ones already lock them in).
2. **Where is the user asked which name to keep?** In the Merge people modal that already confirms every drag, as a
   choice of the two names. Preferred because a drag already ends in that modal, and one dialog that confirms and
   chooses is one step fewer than a second modal. Other options: a second dialog after Merge; a name field to type
   (invites typos and a third name the card does not ask for).
3. **Which name is checked first?** The destination's, the person with more faces. Preferred because it is today's
   result, so a quick Merge changes nothing for users used to it, and the choice is in plain sight. Other options: no
   default, the Merge button refused until a pick (one more step on every merge of two named people); the source's.
4. **Does the choice show after "Merge into {other}…" in the rename dialog?** No. The user typed the holder's name, so
   asking again which name to keep would contradict what they just did. Other option: always ask when both are named.
5. **How does choosing the source's name work: swap the direction, or move the name?** Move the name; the direction
   stays fewer faces into more. Preferred because the direction also decides the ID kept (search parameters and links
   follow it), the Hidden state and the cover, which a name pick should not change; and the service already moves a
   name for an unnamed destination, so this widens one condition. Other option: the radio flips the merge's direction
   (no server change, but the arrow in the modal would flip with a radio, and the larger person's ID, cover and Hidden
   state would go).
6. **What does the form send?** The ID of the person whose name is kept (`keepNameOf`), mapped by the route to a
   boolean for the service. Preferred because the form's values are the people it shows, and the route can refuse an ID
   of neither person. Other options: the name as text (must then be matched against stored names, and a rename in
   between makes it ambiguous); a "source"/"dest" string.
7. **What if a name changed between opening the modal and Merge?** The service decides by the stored rows, as every
   merge does: "the source's name" is the source's name at the merge. A source no longer live gives no name. Other
   option: send the shown name and refuse a mismatch as stale (a new 409 path for a rare race, nothing lost either way).
8. **Should the modal say the name in case 1?** Yes, one line, "{destination} takes the name {source}.", since the
   arrow into "Unknown 7" reads as if the name were lost. Other option: leave the modal as it is (the behavior is right,
   the doubt that started the card stays).
9. **Does the name move take the name's lock?** No, as today for a nameless destination: the name is an existing live
   Person's, already valid, and both people are locked; the source is merged away before the destination takes it.
   Other option: take `lockName` first (no race it closes that the person locks do not).
