# Merge suggestions: pairs of people who may be one person

## Goals

- A person's results page (the one headed by their cover and name) says who else may be that person, judged by their
  faces. Suggestions appear there and nowhere else.
- Each suggestion is answered on the spot: merge them, or say they are not the same person.
- An answer of "not the same person" is remembered, so the pair is not suggested again.

Nothing is ever merged without the user.

## Where this comes from

Immich was the starting point, and it has no such list. Its "Are these the same person?" dialog compares names: it opens
when a person is given a name someone else already has, or when an existing person is picked while typing a name. Faces
play no part in it. Altitude already covers that case, more strictly: a rename to a taken name is refused and offers
"Merge into X…". This feature is therefore new, not a port.

## Why duplicates happen

Recognition gives a new Face to a Person only when one of their enrolled Faces is within
`face.recognition.cosine_distance_threshold` (0.55). When none is, the Face starts a new Person. Later Faces often fill
the gap between the two, but nothing looks back at people who already exist, so they stay apart until the user merges
them by hand.

## Decisions

D2, D5, D8 and D10 were put as questions, and D14 to D18 were chosen in the [playground](merge-suggestions-playground.html);
those are settled. The rest are proposals that follow from how the code works today.

| # | Question | Decision |
|---|---|---|
| D1 | What is compared? | Each person's average face: the normalized mean of their enrolled Faces' vectors. Match-only Faces are left out, as they are in recognition. |
| D2 | How alike is alike enough? | Settled: a new Live Setting, `face.suggestion.cosine_distance_threshold`, default 0.60. It is looser than recognition's 0.55 because a person answers each suggestion. |
| D3 | When is it worked out? | When a person's page is opened, in a request of its own, so the photos never wait for it. Nothing but the "no" answers is stored and the import does not change. |
| D4 | Who is left out? | Hidden and discarded people, and anyone with no photo outside the trash. Nothing is suggested on a hidden or discarded person's own page. |
| D5 | Two named people? | Settled: never suggested. Two names are the user's own statement that these are two people. |
| D6 | Two people in one photo? | Never suggested when they share a still image. Siblings look alike and are photographed together, so this removes the likeliest wrong suggestions. Videos do not count, since one person can be split in two there. |
| D7 | In which views? | Browse and Triage, in the grid layout. Not the Trash, not a filtered search, which has no person heading, and not the map, where nothing scrolls and the panel could never move out of the way. |
| D8 | Where does it show? | Settled: on the person's results page only, as a panel between the person's name and the results toolbar. Nothing shows when there is no suggestion. |
| D9 | How is a pair merged? | "Merge…" opens the existing Merge people modal through `confirmPersonMerge`, under its existing direction rule. |
| D10 | How is a "no" remembered? | Settled: in a new table. Under the schema rule this means recreating the database, which is accepted (see **Cost**). |
| D11 | What happens to a "no" after a merge? | The surviving person keeps their own answers. The merged-away person's are not carried over, so such a pair may be asked about once more. Carrying them over would make a merge lock third people (see **Rejected**). |
| D12 | Permission | Organize, for seeing a suggestion and for both answers, as for merging. |
| D13 | The term | "Merge suggestion", in `CONTEXT.md`. "Duplicate" is avoided, since Split view has a Duplicate pane. |
| D14 | What does the panel show? | Both people's faces side by side, up to 3 each, with the name and number of photos under each side, the question above and the two answers below. |
| D15 | Several suggestions? | One at a time, closest first, with previous, next and "1 of 3" beside the question. A single suggestion has neither. |
| D16 | Does it stay on top? | No, it scrolls away with the photos. |
| D17 | What does it say? | "Is this also Anna?" when the viewed person has a name, "Is this Anna?" when only the suggested person has one, "Is this also Unknown 4?" when neither has. The answers are "Merge…", a full-size primary button, and "Not the same person". How alike the two are is not shown. |
| D18 | After "Not the same person"? | The next suggestion comes up, and a snackbar offers Undo, which forgets the answer and brings the suggestion back. |

## Cost

- **The database is recreated.** The schema rule allows no migration, so the new table goes into both `all.sql` files and
  an existing database has to be cleared and its files imported again. Names, merges and Face corrections made so far are
  lost with it. Leaving out "Not the same person" would avoid this, but every wrong suggestion would then come back on
  each visit.
- **Work per request.** Averaging every person's Faces each time a person is opened would mean reading every enrolled
  vector in the Library. So the page asks the existing face search for the Faces nearest the viewed person's average, and
  averages only the people those belong to. On PostgreSQL that uses the vector index. On SQLite it is one scan of the
  Faces, what recognizing one Face costs during an import.

## What a trial showed

Recognition was replayed over the development database's 226 enrolled Faces of 9 people, in 300 random import orders:

| Average-face threshold | People before | People after accepting the right suggestions |
|---|---|---|
| 0.55 | 14.9 | 9.8 |
| 0.60 | 14.8 | 9.3 |

- Comparing every pair of Faces instead of the averages found about as many duplicates at 0.55 (59% of pairs against
  54%), for far more work.
- Weighting the average by Face quality changed nothing measurable.
- At 0.60, about one wrong pair came up per replay, before the shared-photo rule (D6) was applied.

The trial compared every person with every other. It did not cover the shortcut of starting from the nearest Faces (see
**Cost**), which can miss someone when a very similar person with many photos fills the search.

Read these as a sign that the approach works, not as calibration. The set is small, and the "right answers" are the
current people, whom the same recognition made.

On that database as it stands, 0.55 suggests nobody and 0.60 suggests one pair: Unknown 4 and Unknown 10, at 0.572.

## Changes

A and B can be reviewed on their own. C needs both.

### A. Finding the pairs

1. **`FaceDao.getAverageFaces(personIds)`** answers each person's mean enrolled vector, in the context repository.
   - PostgreSQL: pgvector's `avg(features)`, grouped by `person_id`.
   - SQLite: `BaseDao.foreachBySqlQuery` streams the rows, summed per person as they arrive, so a Library's vectors are
     never all in memory.
   - Both are normalized in Scala. No vector index is involved, so a plain read transaction is enough.
2. **`FaceDao.getPeopleInStillsWith(personId, others)`** answers which of these people share a still image with the person
   (`frame_time_ms IS NULL` on both Faces). It is asked only about people who passed the distance test.
3. **`PersonService.mergeSuggestions(personId)`**, in one read transaction set up for vector search:
   - the person's average face;
   - the nearest 200 Faces of other people, through `searchNearestFacesOfOthers`, with no distance limit of its own, since
     a person's average can be nearer than any one of their Faces;
   - the average faces of the people those Faces belong to, kept when within the threshold;
   - less the people D4, D5 and D6 leave out and those already answered "not the same person";
   - closest first, at most 5.
4. **The choice of who to keep** is a pure function beside `vote` and `assign` in the `FaceRecognitionService` companion,
   so its rules are tested without a database.
5. **The Setting** joins the registry in the face recognition group, with the same bounds as recognition's threshold.

### B. Remembering "not the same person"

1. **Table `person_distinct`** in both `all.sql` files: `repository_id`, `person_id`, `other_person_id`.
   - The smaller ID is always `person_id`, held by a `CHECK`, so a pair has one row whichever way round it is given.
   - Both IDs reference `person (repository_id, id)` with `ON DELETE CASCADE`.
   - A unique index on `(person_id, other_person_id)`, and one leading with `other_person_id` for the cascade.
   - A row class, `PersonDistinctRow`, and `schemaVersion` left as it is.
2. **`PersonService.markAsDistinct(personId, otherId)`** locks both people through `lockLive` first, then inserts. The lock
   keeps the order every other transaction uses, since the insert's foreign keys lock the same rows. A person no longer
   live, or of another repository, is not found. Answering twice changes nothing. One person given as both is refused.
3. **`PersonService.unmarkAsDistinct(personId, otherId)`**, for Undo, deletes the pair's row in the context repository. It
   locks no one, since a delete here touches no person's row. A pair with no row changes nothing, so a second Undo, or one
   pressed after either person has gone, is harmless.
4. The answers of merged-away people stay in the table and are never read, since only live people are compared.

### C. The panel on the person's results page

The look is the [playground](merge-suggestions-playground.html)'s "Compare faces" preset with three faces and "Message with
Undo".

1. **Routes** in `PeopleActionController`, all requiring Organize, every ID a UUID:
   - `GET /htmx/people/r/:repoId/p/:personId/merge-suggestions` answers the panel, or nothing.
   - `PUT /htmx/people/r/:repoId/p/:personId/distinct/:otherId` remembers "not the same person".
   - `DELETE` on the same path forgets it, for Undo.

   The last two answer no content and the client loads the panel again, so the `GET` is its one renderer.
2. **Template** `htmx/merge_suggestions` renders every suggestion, at most 5, and a small Alpine component shows one at a
   time, so previous and next ask the server nothing.
   - The faces are the person's cover, then their best others by detection score (`getPersonFaces`), in square boxes of the
     face box size. A person with fewer than three shows what they have, and one with no cover shows the placeholder.
   - The two sides wrap under each other in a narrow pane.
   - The name in the question is the whole name as stored, since Altitude does not know which part of it is a first name.
   - The suggested person's name links to their results in a new tab, with `triaged=true` as the Detail panel's links have,
     so their photos can be checked first.
3. **Its place.** A host between the results title and `#searchControl`, with no height while empty. It is not sticky, so
   the title and the toolbar keep the offsets that `js/search-results/sticky-offsets.js` measures, and the panel passes
   under the title.
   - The host is `hx-preserve` and its ID carries the person's, as the Triage summary is kept, so a change of sort or
     grouping neither loads it again nor goes back to the first suggestion.
   - The panel arrives after the photos. When the pane has been scrolled by then, the photos on screen stay where they are:
     the grid has scroll anchoring off, so the change goes through `keepingGridViewport`.
4. **"Merge…"** dispatches `confirmPersonMerge`. After the merge, `personMerged` already runs the search again for results
   that show either person, or moves them to the survivor.
5. **"Not the same person"** shows the next closest in the same place. Focus goes to the same button of the next suggestion,
   or to the results pane when none is left. The snackbar reads "Unknown 10 won't be suggested here again", with Undo. Undo
   brings the panel back on that suggestion. Pressed once another page is shown, it forgets the answer and changes nothing
   on screen.
6. **The snackbar gains an action.** Today it holds plain text and a dismiss button, and a success goes after 3 seconds,
   which is too short to notice a mistake.
   - `showSuccessSnackBar` takes an optional action, a label and a callback. The existing calls stay as they are.
   - A message with an action stays 10 seconds. The pointer or focus in the stack already holds its timer.
   - Pressing the action dismisses the message and runs the callback once. A message with an action is never counted into an
     equal one (`×2`): it replaces it, so its Undo is the latest answer's.
   - Focus moves as it does for the dismiss button. The announcement names the action, since screen readers hear messages
     from the live regions and not from the stack.
7. **A change to the person** loads the panel again: a `peopleChanged` that names a person (a merge, a rename, Hide, Show,
   Discard, a Face correction). One that names only assets does not, since every asset move announces one.
8. The style guide gets a specimen of the panel and of a snackbar with an action.

### D. Guides

- `CONTEXT.md`: **Merge suggestion**, its "Avoid" list naming Duplicate and Candidate.
- `docs/faces.md`: the rule, the table, the Setting and why the average face is used.
- `altitude/views/AGENTS.md`: the panel, under **Results title** and **Event Flow**; the action, under **Snackbar**; and the
  panel's Merge… among the main actions that **Control states** lists for `.action-button.primary`.
- `docs/test-coverage.md`: what is covered, and the gaps.

## Tests

Written first, on both engines unless noted.

- **Rule** (unit): just inside and just outside the threshold; closest first; two named people left out; a person already
  answered "no" left out and the next closest taking their place; the limit of 5.
- **Average faces**: both engines agree on the same vectors; match-only Faces and another repository's are left out.
- **Suggestions**: hidden, discarded and merged-away people left out; a shared still image rules a person out and a
  shared Video does not; nothing on a hidden person's own page; a suggestion is gone after its merge.
- **Not the same person**: remembered in either order; answering twice; a merged-away person, another repository's person
  and one person twice are refused; the row goes when a person is deleted; the survivor of a merge keeps their answers.
- **Undo**: the pair is suggested again; undone in either order; a pair with no answer and another repository's pair change
  nothing.
- **Lock order** (PostgreSQL): `markAsDistinct` against a merge of the same two people.
- **Controller**: the three routes without Organize; a bad ID; an empty answer when there is nothing to suggest; the question
  in its three forms; at most three faces a side, and the placeholder for a person with no cover.
- **Snackbar** (Node, `scripts/test-js`): an action runs once and dismisses; an equal message with an action replaces the
  first; a message without one behaves as before.
- **Existing suites to extend**: `RowColumnTests`, `RouteTableTests` and `RepositoryIsolationTests`.

Before merging, time `mergeSuggestions` on a synthetic Library of 50,000 Faces on both engines, and compare its answers with
those of averaging everyone. Raise the 200 Faces if it misses people, and look again at the approach if it takes more than
about a second.

## Rejected

- **A list of every pair in the People tab**, the first proposal. Suggestions belong on the person's own page.
- **Averaging every person on each visit.** Exact, but it reads every enrolled vector in the Library.
- **Finding pairs during import.** It would cost another vector search per Face and a stored table of pairs that every
  merge, correction, move and purge must keep right. Its inserts would also lock people outside the order the import
  takes them in.
- **Comparing every Face with every other.** About the same result in the trial, for far more work.
- **Comparing cover faces**, as Immich's manual merge list does. It rests on one photo each: in the development database,
  Unknown 4 and Unknown 10 are 0.572 apart by average and 0.664 by cover.
- **Carrying a "no" over on a merge.** The insert would lock the third person's row while the merge holds its two, out of ID
  order, so two merges could block each other. Locking every such person up front would fix that. It can be added if the
  repeated question proves annoying.

## Out of scope

- Merging without asking, at any distance.
- Splitting one person into two.
- Suggesting a name match, which the rename form already handles.
- Suggestions anywhere but a person's results page.
- A list of past "not the same person" answers. Once the snackbar has gone, an answer can no longer be taken back, though
  the two can still be merged by hand.
- Undoing a merge.
- A different face model. Newer ones may separate people better, but every stored vector would have to be computed again.
