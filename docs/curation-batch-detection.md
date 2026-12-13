# Curation

Curation is the Triage feature that compares the frames of a burst, or of any still images picked in Triage's grid, and
keeps the best of them. The user opens it on the queue of Sequences, on one Sequence, or on a selection; the server
sorts the frames into Bundles by what is wrong with them; the user picks the frames to keep, and the rest go to the
trash.

This document has three parts. The first two describe the feature as the `batch-curation` branch implements it: the
backend logic (measurement at import, Sequence assignment, the rule, the writes and the routes) and the UX (the ways
in, the modal, its keys, the walk of the queue, Undo and what the grid does afterwards). The third keeps the research
notes the feature grew out of, trimmed to what was considered and not built, and ends with what is not there yet. The
terms are the glossary's (`CONTEXT.md`): Sequence, Image quality, Face sharpness, Curation set, Pick, Pinned frame,
Bundle, Contender, Too close to call. The binding rules for changing any of it are in `altitude/AGENTS.md`
(**Sequences and Image quality**) and `altitude/views/AGENTS.md` (**Curation**); this is the narrative.

## How the pieces fit

```
import                                  triage                                   Curation modal
──────────────────────────────────────  ───────────────────────────────────────  ─────────────────────────────────
MeasureImageFlow                        asset.sequence_id                        CurationService.sequenceSet /
  Image quality (5 metrics + score)       shared by the frames of one scene        selectionSet
  perceptual hash                         (no table, no row of its own)            → frames + Faces + memberships
  Face sharpness per Face                                                          → CurationRule.assess
  Scene embeddings (DINOv2, SigLIP 2)
        │                               Group by Sequence (grid)                       Bundles, chips, notices,
        ▼                               "Curate all N sequences" (Triage)              Contenders
completeImport                          Curate (group header)                    resolve / reopen
  stores metrics, hash, embeddings      Curate Selected (Triage's batch ops)       keep Picks, recycle the rest,
  SequenceService.assign                                                           clear or keep the Sequence
```

Nothing the rule decides is stored. Every read of a set runs the rule again on the metrics stored at import and on the
current Settings, so a changed threshold applies from the next read without re-importing anything.

---

# Part 1: Backend logic

## 1. Measurement at import

Every still image is measured once, in the import pipeline's `MeasureImageFlow` ("Image measurement"), which runs after
face detection and before face recognition so that a Face's sharpness is written in the same insert as the Face. The
stage is pure over a decoded `Mat` (`core/util/ImageMeasurement.scala`) and touches no database; `completeImport`
stores the results in the completion transaction together with the completion flag, so an asset is never complete
without its metrics.

What is measured, on the image fitted to a 1280 px box and converted to gray:

| Stored on `asset` | Meaning |
|---|---|
| `sharpness` | Variance of the Laplacian over the whole frame. Always the whole frame, so two images compare on it whatever faces each has. |
| `luminance` | Mean gray over 255, 0 to 1. |
| `clipped_highlights` | Fraction of pixels at 250 or above. |
| `crushed_shadows` | Fraction of pixels at 5 or below. |
| `image_quality` | A 0 to 100 score from sharpness (over the union of the face boxes when they are large enough, else the whole frame) and the exposure penalties. **Curation never reads it**: its sharpness region varies per image, so two scores do not compare. |
| `perceptual_hash` | OpenCV's pHash (DCT of a 32 × 32 downscale), 64 bits, held by `PerceptualHash` and compared by Hamming distance. |
| `dinov2_embedding` | The DINOv2 ViT-B/14 Scene embedding: the pooled CLS token of the frame's center square, 768 floats, L2-normalized (`vector(768)` on PostgreSQL, a BLOB of float32 on SQLite). |
| `siglip2_embedding` | The SigLIP 2 ViT-B/16 Scene embedding: the image tower's pooled output over the whole frame, 768 floats, L2-normalized (`vector(768)`, or a BLOB). |

And on each `face`: `sharpness`, the same Laplacian variance inside the face's box, or NULL under 2500 px² at the
fitted scale. Face sharpness falls as a face fills more of the frame, so it only compares between Faces of one Person
at a similar size, never across Persons and never as an absolute threshold.

The two Scene embeddings are not measurements of the gray, fitted image: `OnnxSceneEmbedder` (`core/util`) takes the
same upright decode in color and fits it to each model's square (`SceneModel.fit`): DINOv2's short side to 224 and
the center square cropped, SigLIP 2's whole frame squashed to 256 × 256 (`INTER_AREA` when shrinking, `INTER_CUBIC`
when enlarging an image under that size: a transform of this project's own, not the checkpoints' reference one,
which the similarity thresholds are calibrated to), converts it to RGB and runs it through each Scene model's ONNX
Runtime session (one per model in the process, opened when `Altitude` builds its embedder, before the services, so a
missing model file fails the start, never an import). Two embeddings of one model compare by cosine similarity, 1 for
the same picture. They are selected by the two Sequence candidates' statements only (`AssetDao.candidateColumns`), and
transferred by no other read: every other read's column list comes from `AssetRow`, which leaves them out.

All of these are NULL together for a Video, an animated image, or a still image the measurement could not decode, and
an embedding alone for a still image its model could not embed. Measurement is the one stage that swallows its own
failure: a decode or measurement error is logged at WARN and the asset goes on unmeasured, and a model's failed pass
leaves its embedding NULL and the other model's stands. NULL is a state every later reader handles (an unmeasured
frame is a Contender with a note; two frames no model embedded both of are compared by their hashes).

The box size and the score's constants are code, calibrated on the test fixtures, not Settings: changing them means
measuring the library again.

## 2. Sequences

A **Sequence** is still images in triage, all of one owner's, that the import found shot as one scene: within a minute of each other by the
camera's clock or, failing that, by the time in the file name, on the same camera or both naming none, looking alike by
their Scene embeddings; or, for images with no capture time, looking alike among the recently imported images of their
size. It has no table. It is the `asset.sequence_id` (`CHAR(36)`, nullable, partial index `asset_sequence`) its members
share, so it exists exactly while some asset carries it and there is no row to lock, date or delete.

### The rule (`SequenceRule`, pure)

A frame is of one of two kinds, each a still image in triage with a hash. A **dated** frame (`isDated`) has a capture
time from the camera's own clock, with a time of day (`SequenceRule.CameraClockSources`: EXIF original, EXIF digitized,
XMP create date or the file name, where a phone's app wrote that clock to the second; the gap test needs whole seconds,
which a name gives, and the fraction of a second a camera writes only orders the frames inside one second, frames with
none ordering by import time and then ID). No camera model is needed: a frame saved out of a messaging app names none.
An **undated** frame (`isUndated`) has no capture time at all: its metadata was stripped and its name carries no time.
A time from a container or GPS makes an image neither: it is no camera clock and cannot space the frames of a burst,
and it is not a time that was stripped, so such an image is measured and hashed but never joins. Nor does an XMP date
with no time of day, which reads as midnight (`CaptureDateSource.XmpDateOnly`: images of one day would all be 0 s
apart), or `xmp:ModifyDate` (`XmpModifyDate`), the last save's time, which an export sets for a whole batch.
`CaptureDateResolver` gives these two their own sources, ranked below every rung with a time of day (the date alone
above the modification time), so they still date the asset when nothing timed does. An asset is **eligible**
(`isEligible`) when it is either kind.

Two dated frames **match** when they were captured at most `sequence.max_gap_ms` apart (a minute by default), on the
same camera (both name the same device model, or neither names one, so an original and its metadata-stripped copy are
never a burst), at the same width and height, and **look alike**. Two undated frames match when they are at the same
width and height and look alike, whatever camera either names: a frame stripped of its time is stripped of its camera
too. Either kind matches only a frame of the same owner, the account that imported it: a camera is known by its model's
name alone, so two people's bodies of one model at one scene would otherwise be one burst. A dated frame and an undated
one never match, either way round; the check is symmetric. Looking alike is one test for both kinds:

- by some Scene model whose embedding both carry, their cosine similarity is at least that model's threshold
  (`sequence.dinov2.min_similarity` or `sequence.siglip2.min_similarity`): one model's likeness is enough, so the
  Sequences are the union of what either model finds, and a burst one model misses is caught by the other;
- where no model embedded both, their hashes are at most `sequence.max_hash_distance` bits apart. A pair compared by
  any model is never rescued by its hashes.

The similarity replaces the hash test rather than joining it: the hash at any usable distance rejects a reframed or
zoomed shot of the scene, which the embedding holds under. Each model has its own threshold since their cosines live
on different scales (SigLIP 2's are compressed toward 1). The size test stays: a portrait and a landscape frame of
one scene can embed alike and are not one Sequence. On the synthesized burst the frames measure 0.98 and up by either
model, and a different picture about 0.25 by DINOv2 and 0.58 by SigLIP 2.

### Assignment (`SequenceService.assign`)

It runs inside the completion transaction, one asset of a repository at a time in upload order, so earlier uploads of
the burst are completed candidates already. It takes the Sequence writers' lock first (see **Locking** below), reads
the candidates of the asset's kind, applies the rule under the Settings as read once per asset, and then goes on the
same way for either kind. A dated frame's candidates come from one indexed statement (`sequenceCandidatesStatement`):
the repository's completed, triaged still images of the asset's owner captured within the gap by a camera's clock, at the
asset's width and height and on its camera (the same device model, or both naming none), in the trash or not but not purge-pending, read
through the triage capture-day index and streamed as the undated ones are, so a gap raised for an event shoot reads only
the frames that could pair; the gap itself is at most ten minutes. An undated frame's come from a second
(`undatedSequenceCandidatesStatement`, through `AssetDao.getUndatedSequenceMatches`): the repository's completed,
triaged still images of the asset's owner with a hash and no capture time, at the asset's width and height, in the trash or not but not
purge-pending, newest imports first up to a cap. The partial index `asset_triage_undated` (repository, owner, width, height,
import time and ID over the triaged rows with no capture time) answers it on both engines: the owner's undated triage rows
of the size are one run of it in the statement's order, which the engine walks backwards from the newest and stops at the
cap, the other predicates heap checks over those rows alone, so an import never reads the rest of triage, another
account's frames included. The owner is the one the asset's row holds when its completion begins: an account deleted
while its file was in the pipeline has handed the asset to the Admin who deleted it. The rows
stream through the DAO (`BaseDao.collectBySqlQuery`): each candidate is judged by the rule as it is fetched and dropped
unless it matches, so no more than the matches' embeddings are held, and the read takes no row locks, since the
writers' lock already makes the assignments take turns; the matches, a few rows, are then re-read locked
(`AssetDao.lockSequenceFrames`), and only those still in triage go on, with the Sequence each carries now. The cap is
`Const.Sequence.UNDATED_CANDIDATES` (10,000), one number whatever the cores, since an import's completion reads the
candidates on one thread inside its transaction (a constructor parameter of `SequenceService`, so a test can build
the service with a cap of its own): a candidate costs about 6 KB to read, its two Scene embeddings, so about 60 MB per
undated import, and the compare is two dot products a candidate; undated frames have no capture time to window them
by, so the cap is what bounds an import's cost whatever triage holds. When the read scanned as many rows as
the cap, older undated frames of the size went uncompared, which is logged at DEBUG. These two statements are the only
reads that carry the Scene embeddings. Then:

- no match: no Sequence, since a lone image is never one;
- matches with no Sequence: a new ID for the asset and every match;
- matches in one Sequence: the asset joins it;
- matches in several Sequences: a burst is transitive, so they merge into the one with the most members (ties to the
  earliest first capture, then the ID; undated Sequences have no first capture, and a merge is of one kind only, so
  among them the tie falls to the ID), the others' members repointed in one update.

A frame a concurrent sort is taking out of triage meanwhile stays out on either path: the assignment re-reads its candidates locked,
in one pass in ID order (`AssetDao.lockSequenceFrames`), and only those still in triage once locked go on, so a dated
or an undated candidate the sort takes out is dropped there and the asset is never stamped alone. `setSequence` writes only
rows still in triage besides.

### What changes membership

| Operation | Effect |
|---|---|
| Move into a folder (also out of the trash) | None: a triaged asset stays in triage and keeps its Sequence. |
| Sort out of triage (the live triaged assets alone) | `sequence_id` goes NULL with the triage flag. A sorted asset never carries a Sequence. A frame in the trash is not sorted, and keeps its Sequence until it is restored and sorted. |
| Recycle from triage | Nothing. The frame keeps its flag and its Sequence, so the next frame of its burst imported later still joins it, and a restore brings the pair back together. |
| Restore | Nothing. |
| Curation resolve (also Keep all) | Each Pick's Sequence is decided on its own: when the set holds **all** of that Sequence's frames still out of the trash, the Picks leave it (`clearSequence`); otherwise they stay, to be compared later with the frames the set did not hold. Recycled frames keep it. |
| Curation reopen (Undo) | The recycled frames come back, into their albums and Locations too, and the Picks go back into the Sequences resolve cleared, where a Pick is still a still image in triage with no Sequence and would not be alone in it. A Pick sorted since stays sorted, and one a later frame paired with stays in their Sequence. |
| Purge, discard, repository delete | Nothing beyond the row's delete. |

A cleared Pick stays a candidate of assignment, so a later frame of its burst forms a new Sequence with it.

### Locking

Assignment, resolve and reopen each take `AssetDao.lockSequences()` first: an advisory transaction lock keyed by the
repository on PostgreSQL (SQLite's single write connection already serializes writers), so the writers of a
repository's Sequences take turns. Row locks cannot do that: a write transaction is READ COMMITTED, so a frame still
completing is in no row a resolve's `FOR UPDATE` read finds until it commits, and each writer picks the rows it locks by
a read made before its locks (an assignment's matches, a resolve's Picks), which another writer's changes would make
stale.

The library operations (recycle, move, restore, purge) take no turn, so each Sequence writer then locks every row it
writes in one pass in ID order, as they do: an assignment re-reads its matches locked, with every member of their
Sequences when they merge (`lockSequenceFrames`); a resolve locks its set with its Picks' Sequences (`lockLiveFrames`)
and judges its Picks on those rows; a reopen takes the folder tree's turn and then locks its Picks with the frames it
restores. So the turn orders the Sequence writers among themselves, and the one ID-ordered pass orders each against the
library operations (**Lock order** in `altitude/AGENTS.md`).

## 3. Curation sets (`CurationService`)

Curation adds no table either. Every set is read in one read-only transaction and handed to the rule.

| Read | What it returns |
|---|---|
| `queue()` | The repository's Sequences with at least 2 frames completed, out of the trash and not purge-pending, oldest first capture first, then by ID, the undated Sequences, which have no first capture, last on both engines (`ORDER BY first_captured_at IS NULL, first_captured_at, sequence_id`: NULL sorts first on SQLite and last on PostgreSQL, so the explicit test settles it). Each comes as a `QueuedSequence` with its members, its first capture and its cover, the first of those frames in capture order, which the Sequence rail shows. A lone frame never enters it; recycling can take a Sequence out or reorder it; a restore can bring it back. |
| `countQueue()` | How many, read from the database. The toolbar reads this after every asset mutation, so it costs the rows with a Sequence (`asset_sequence`), not the library. |
| `sequenceSet(id)` | A Sequence's frames still out of the trash, whatever a search shows of them, as a **window**: the first 100 in capture order (a frame with no capture time last, the import time and then the ID breaking a tie, so an undated Sequence's frames come as they were uploaded; `CurationRule` sorts the same way). Sequences chain transitively, so a static time-lapse can be one Sequence of thousands of frames; when the window is full the set says how many are held back. `None` under 2 frames. |
| `selectionSet(ids)` | The still images among the IDs, in the repository, completed and not recycled. A selection may hold part of a Sequence, several Sequences, or frames of none. `None` under 2 frames. The cap of 100 IDs is the route's. |

Each frame of a set carries its asset, its Faces (hidden and bad-match people left out) and whether it is in any
album or Location, which recycling would take it out of. The rule gets the frames and the current Settings snapshot.

A window is a set that holds part of a Sequence, exactly as a selection can. Resolve decides by the whole membership,
so on a window the Picks stay in the Sequence, the Sequence stays in the queue, only the window's other frames are
recycled, and Keep all changes nothing. The next read's window starts with those Picks and goes on past the frames
recycled.

## 4. The rule (`CurationRule.assess`, pure)

The rule sorts a set into **Bundles**, each the frames whose most serious problem is the same, plus **Contenders**, the
frames in no Bundle. It suggests nothing beyond that: it never ranks frames, never reads the score, and marks only a
**sole Contender** (the one frame with no problem when others have one). A set with no Bundle is **Too close to call**.

A frame is tested for four problems, in this order of seriousness:

| Bundle | A frame is in it when |
|---|---|
| **Poor faces** | Its best Face of a Person has a quality at least `curation.face_quality_gap` below the same Person's best in the set's *other* frames. Or, among the frames of its Sequence in the set, a Person found in more than half of them has no Face in this one. |
| **Blurry** | A Person it shares with another frame, at a similar size (box areas within 2× at the measurement box, where Face sharpness is measured, so frames of two resolutions compare by framing), has Face sharpness under `curation.blur_ratio` of that Person's best at that size; of a Person twice in it, the Face that fares best is judged. A frame with no such Person, in a Sequence, is compared on whole-frame sharpness against the sharpest other frame of its Sequence with the same ratio. A frame with neither is never Blurry. |
| **Too dark** | `crushed_shadows` ≥ `curation.crushed_fraction`, or `luminance` < `curation.dark_luminance`. Or, in a Sequence, its luminance is on the dark side of the target (0.45) and at least `curation.luminance_gap` farther from it than the Sequence's frame nearest the target. |
| **Too bright** | `clipped_highlights` ≥ `curation.clipped_fraction`, or `luminance` > `curation.bright_luminance`. Or the same gap on the bright side. |

Principles behind the table:

- **Compare only what is comparable.** Sharpness and exposure across different scenes mostly reflect content, so the
  whole-frame and luminance comparisons run only among frames of one Sequence. The same-Person tests run anywhere in
  the set, since a Person is the same Person in any frame. Face sharpness and Face quality never compare across
  Persons.
- **Relative to the best, not absolute.** Lighting shifts every absolute number, so a frame is measured against the
  best frame of its Sequence or the best Face of its Person, by a ratio or a gap that is a Setting. The absolute
  exposure thresholds exist only for a frame that is bad whatever its neighbours look like.
- **The worst face dominates, and the cast must be whole.** A group shot with one poor face is a poor group shot, and
  a frame where someone the burst shows in most of its frames is missing lost them to a turn or a blink. Both are tests
  of the Poor faces Bundle, not terms of a score. A Person in exactly half the frames is missing from none: otherwise a
  two-frame Sequence whose frames hold a Person each (a background face, a face recognized as a new person) would put
  both frames in the Bundle, leaving no Contender.
- **A Person's best is taken from the other frames.** A Person twice in one frame (twins, or two people merged into one
  Person) is nothing a Pick can tell apart, so a frame is judged by its best Face of that Person, as the face strip
  shows it.
- **One Bundle per frame, the rest as chips.** A frame sits under its most serious problem, with that problem's
  reasons; its other problems are chips on the frame.
- **A problem of every frame is a notice, not a Bundle.** An absolute Too dark or Too bright that holds for every frame
  cannot be fixed by picking, so it becomes a `CurationNotice` on the set ("Every frame is Too bright: at least 8% blown
  highlights, the limit 5%"), each test worded at its mildest value with its limit, so it bounds every frame it names.
  When no test holds for every frame, the notice names each test some frame fails, "by one of": every frame fails one of
  them at least ("Every frame is Too dark by one of: at least 10% crushed shadows, the limit 5%; luminance at most 12%,
  under 15%"). The relative tests still bundle. An unmeasured frame stops a notice.
- **Reasons are data.** Each `CurationReason` says what is wrong, how much, and compared to what (`FaceQuality`,
  `PersonMissing`, `FaceSharpness`, `FrameSharpness`, `Exposure`, `LuminanceGap`); the template words them, so the user
  sees why a frame is where it is and can overrule it.
- **An unmeasured frame is a Contender** with a note, never the sole Contender the rule suggests, and its Faces still
  count for the other frames.
- **Numbers read apart.** A reason's numbers are written with the fewest decimals at which a reading tells itself from
  what it is compared with, and a limit as it is set: "Luminance 14.6%, under 15%", "Sharpness 0.4 against 0.9".

The model (`models/CurationSet.scala`) also derives what the view lays out by: the rail's order (Contenders, then each
Bundle in the order above, frames in capture order), the opening frames (the rail's first two frames, the first pinned and
the second focused: two Contenders, a sole Contender beside the first frame of a Bundle, or the first two frames of the
Bundles), and the face strip's rows
(Persons in the most frames first, the better Face where a Person is twice in a frame).

## 5. Outcomes

Three writes, `resolve` and `reopen` each one transaction under the Sequence writers' lock:

**`resolve(keepIds, recycleIds, sequenceId)`** keeps the Picks, recycles the others through
`LibraryService.recycleAssets` (so the stats are counted as any recycle), and clears the Picks out of each Sequence the
set held in full. It judges the set on its rows as they stand once locked. A Sequence's set (`sequenceId`, the Sequence
it was read as) recycles only its frames still in that Sequence or a Pick's: a frame sorted out of triage meanwhile, in
another tab or by another account, or kept by another resolve, stays where it is. A selection names its assets, which
are recycled wherever they are. It refuses an empty `keepIds`, an overlap between the lists, more IDs than
`MAX_SET_FRAMES` in all, and a Pick that is no live asset of the repository once locked (which would recycle the set
with nothing kept). It answers with each Pick that left
its Sequence and that Sequence, with the frames it recycled, which may be fewer than it was asked to, and with its Undo.
Keep all is `resolve` with nothing to recycle: on a whole Sequence it dismisses a wrongly grouped burst; on part of one
it changes nothing.

**`recycle(assetIds)`** is a Bundle's or a stage frame's recycling: the grid's recycle, answered with the frames it
recycled and its Undo. The client then reads the set again so the Bundles are recomputed against the frames left. A
move of the queue's walk reaches no server.

**The Undo** of either is what the outcome did, sealed on the server (`UndoSigner`, an HMAC under a key derived from
the instance's signing key, bound to the Library and the account, for a day): the frames it recycled, each Pick that
left its Sequence with that Sequence, and the album and Location memberships the recycle took the frames out of. The
client holds it opaque, so it cannot name a frame that was in the trash before, a Sequence the outcome did not clear or
a membership it did not remove. It carries the moment of its recycle (`asset.recycled_at`, which one recycle stamps on
everything it takes and a restore clears), and the reopen restores only frames still carrying it, so an Undo replayed
after its frames were recycled again, by anyone, leaves that later recycle alone. **`reopen(undo)`** restores the frames through `restoreRecycledAssets` (a frame whose
content was imported again stays in the trash as a duplicate; a frame gone since is a `NotFoundException` that changes
nothing), puts those that left the trash back in the albums and Locations still there, and stamps the Picks back into
their Sequences as the table above says.

Two side effects of recycling reach the user: a recycled frame leaves its albums and Locations, which only Undo puts it
back in (the set's footer says so with a count; a restore elsewhere does not), and its Faces leave its Person's face
count, so an unnamed Person known mostly from a burst can fall under the Matched line.

## 6. Settings

All Live, in the Triage section of the Settings screen, since they are calibrated on real files and the defaults are
starting points:

| Key | Default | What it tunes |
|---|---|---|
| `sequence.max_gap_ms` | 60000 | Sequence assignment: the most two frames may be apart, at most 600000 (ten minutes) |
| `sequence.dinov2.min_similarity` | 0.80 | Sequence assignment: the least DINOv2 cosine similarity to look alike, -1 to 1 |
| `sequence.siglip2.min_similarity` | 0.90 | Sequence assignment: the least SigLIP 2 cosine similarity to look alike, -1 to 1 |
| `sequence.max_hash_distance` | 10 | Sequence assignment: the most bits two hashes may differ by, 0 to 64; decides only two frames no Scene model embedded both of, dated or undated |
| `curation.blur_ratio` | 0.5 | Blurry: fraction of the best sharpness |
| `curation.face_quality_gap` | 2.0 | Poor faces: distance below the Person's best quality |
| `curation.clipped_fraction` | 0.05 | Too bright: clipped highlights |
| `curation.crushed_fraction` | 0.05 | Too dark: crushed shadows |
| `curation.dark_luminance` | 0.15 | Too dark: mean brightness under this |
| `curation.bright_luminance` | 0.75 | Too bright: mean brightness over this |
| `curation.luminance_gap` | 0.1 | Too dark / Too bright within a Sequence: distance from the target beyond the nearest frame's |

Code constants (`Const.Curation`): `MIN_FRAMES` 2 (under it there is no set and a Sequence is not in the queue),
`MAX_SELECTION` 100 (the most IDs a selection posts), `MAX_SEQUENCE_FRAMES` 100 (a Sequence's window), `MAX_SET_FRAMES`
100, the larger of the two (the most IDs a resolve or a Curation recycling names), `UNDO_LIFETIME` a day (an Undo held
longer is refused) and `WRITE_LIMIT` 45 s (how long a write may take, its waits for the database included, before it
gives up, saving nothing).

## 7. Routes

Every route requires a login; a repository the user does not own is a 404.

| Route | Answers |
|---|---|
| `GET /htmx/curation/r/:repoId` | The modal's shell (`htmx/curation`) |
| `GET /htmx/curation/r/:repoId/queue` | The queue's rows (`htmx/curation_queue`) in the queue's order, each with its Sequence's ID (`data-rail-sequence-id`), its cover's Preview, its frame count and its first capture's day ("12 Mar 2026", or "No date") |
| `GET /htmx/curation/r/:repoId/sequence/:sequenceId` | The set's fragment (`htmx/curation_set`), or 204 under two frames so a queue's Sequence gone meanwhile is passed over silently. A non-UUID is a plain-text 400. |
| `POST /htmx/curation/r/:repoId/selection` | The set's fragment for `assetIds` (comma-separated, in a JSON body), or the fragment saying too few frames are left. Over 100 IDs or no valid selection is a plain-text 400. |
| `GET /api/curation/r/:repoId/count` | `{count}` |
| `POST /api/curation/r/:repoId/resolve` | Takes `{keepIds, recycleIds, sequenceId}` (`sequenceId` null for a selection), answers `{sequenceOf, recycled, undo}`: each Pick that left its Sequence, the frames it recycled, and its Undo |
| `POST /api/curation/r/:repoId/recycle` | Takes `{assetIds}`, answers as resolve does, `sequenceOf` empty |
| `POST /api/curation/r/:repoId/reopen` | Takes `{undo}`, as an outcome answered it, answers `{restored, duplicates}` as the restore endpoint does |

On the writes, a refusal or a malformed body (not a JSON object, a list missing or holding anything but UUIDs, an Undo
that is no outcome's of this Library and account, more IDs than `MAX_SET_FRAMES`) is a JSON 400. An unknown asset is a
JSON 404 on a resolve and a reopen; a recycle leaves unknown and foreign IDs out, recycling the rest, and answers 200.
Every ID is validated as a UUID because each reaches a statement.

## 8. Group by Sequence

The grid's Group choice menu gains **Sequence**, in the Triage view only, since only a frame in triage carries one.
Groups are the Sequences by the first capture of every frame carrying them, the trash's included, with a trailing "No
sequence" group, and the order is fixed (no direction). A recycle or a restore moves no group, so paging on repeats no
frame and skips no Sequence. A sort of a Sequence's earliest frames out of triage, an Undo putting an earlier Pick back,
a merge at import and a purge do move one, and a group shown before the cursor can then come again on the next page;
the grid drops a cell it already shows as a page lands, so no frame shows twice. Outside Triage the server treats
`groupBy=sequence` as no grouping rather than a 400, and the search store keeps the choice, so returning to Triage
groups by Sequence again. The cursor continues a Sequence group by its ID alone, since its first capture can move.

## 9. Tests

- `ImageMeasurementTests`, `SceneEmbedderTests`, `SequenceRuleTests`, `CurationRuleTests` (unit): orderings rather
  than exact values for the metrics and the embeddings; every rule clause in and out, on both sides of its threshold,
  the likeness by either Scene model's threshold and by the hash where no model embedded both frames; the two kinds of
  frame (a container time neither), two undated frames matching by likeness at one size and a dated and an undated
  frame never; the frames' order in a set, frames with no capture time in import order and then by ID.
- `SequenceServiceTests`, `CurationServiceTests` (both engines, on a burst synthesized from one fixture by shifting and
  brightening each frame): assignment, by either model's embedding and by the hash, by the camera's clock and by the
  times in Apple's export names with no metadata at all, and by likeness alone for frames with no metadata under names
  that carry no time (the undated statement's plan naming `asset_triage_undated` and sorting nothing, the DAO read
  keeping the matches alone and counting the rows it scanned, a service built with a cap of one comparing the newest
  frame only, a concurrent sort of a candidate leaving both frames without a Sequence; the dated read scanning only the
  frames at the size and on the camera), merges, membership through every operation, the queue (an undated Sequence after the
  dated ones), the window, each outcome and its Undo (memberships put back, a Pick paired since left where it is, an Undo
  no outcome answered refused), and a frame completing during a resolve (`contend`, red on
  PostgreSQL without the advisory lock); `BaseDaoTests` the streaming read; `AssetImportServiceTests` the embeddings
  stored with the completion and read back exactly on both engines, and no general read carrying them.
- `CurationControllerTests`, `CurationActionControllerTests`, `SearchResultsControllerTests`: the routes, the
  fragment's words, the Curate buttons in their templates, and Group by Sequence.
- The modal itself has no automated test; see **Curation** in `docs/test-coverage.md` for the gaps.

---

# Part 2: UX

## 1. Where Curation shows up

Curation lives in Triage. It has no page or URL of its own and adds no nav entry: it is a modal that fills the window
over the nav, the explorer and the grid, so the nav keeps marking the view it opened from and a reload shows the grid.

Four ways in, all opening the same modal:

| Way in | Where | Opens on |
|---|---|---|
| **Curate all 3 sequences** | A centered row of its own under Triage's results toolbar, only while the results are all of Triage: a search, a filter, a subset or a map area takes it away. Hidden until the count is read, and gone at zero. | The whole queue. |
| **Curate** on a group header | Each Sequence's header when the grid is grouped by Sequence and the Sequence has two frames or more. | That one Sequence: all its frames still out of the trash, even under a search showing only some. |
| **Curate Selected** in the batch ops | Triage's Batch ops bar (toolbar and footer copies) while two or more assets are picked, never after Select all, since Curation takes its assets by their IDs. Browse's bar has none, even while triaged items are shown. | The picked assets. Over 100 assets the snackbar says so and nothing opens; the server refuses it too, but only the client says why. |
| The **Curation** row of the Detail panel | Asset detail of a frame whose Sequence has a set to open. A plain click opens Curation over Asset detail, which comes back when it closes; any other click opens its link in a new tab. | That frame's Sequence. |

The group header's Curate button goes away on the client when the group's count falls under two or when Curation
clears that Sequence.

## 2. The modal

```
┌──────────────────────────────────────────────────────────────────────────────────────────────────────┐
│ Curation                        3 sequences left              [Sequences Q] [Undo Z] [Exit Esc]      │
├──────────────────┬──────────────────────────────────────────────────────────────────┬────────────────┤
│ Showing the first│  ┌───────────────────────────┐ ┌───────────────────────────┐    │ Sequences      │
│ 100 of 2,000 …   │  │ Keep  Blurry              │ │ Too dark                  │    │        4 of 12 │
│ Too close to call│  │                           │ │                           │    │                │
│ Every frame is … │  │      pinned frame         │ │      focused frame        │    │   [cover] ✓    │
│                  │  │                           │ │                           │    │   8 frames     │
│ Contenders (2)   │  └───────────────────────────┘ └───────────────────────────┘    │   12 Mar 2026  │
│                  │    ▁▂▃▅▇▅▃▂▁  R G B + luminance  ▁▁▂▅▇▇▅▂▁  R G B + luminance  │                │
│  ▣ IMG_0041.jpg  │   IMG_0041.jpg  📌 Pinned  [Keep left 1] [Recycle ⇧1]   IMG_0042.jpg [Pin Space] [Keep right 2] [Recycle ⇧2]
│    The only … ✓  │                                                                  │  ▣[cover]      │
│  ▢ IMG_0042.jpg  ├──────────────────────────────────────────────────────────────────┤   5 frames     │
│                  │  face strip: one row per Person, one column per frame            │   12 Mar 2026  │
│ Poor faces (1)   │        ▣      ▢      ▢      ▢                                    │                │
│  [ⓘ] [Recycle]   │  P1   [👤]   [👤]    –     [👤]                                   │   [cover]      │
│  Face quality …  │  P2   [👤]   [👤]   [👤]   [👤]                                   │   3 frames     │
│                  ├──────────────────────────────────────────────────────────────────┤   No date      │
│ Blurry (1)       │  2 frames to recycle are in an album or Location: …              │                │
│  [ⓘ] [Recycle]   │  ← → ↑ ↓ move, R recycle, H Histogram, L Loupe   [Keep IMG_0041.jpg, recycle 3 ⏎]  [Keep all A] [Previous P] [Next N]
└──────────────────┴──────────────────────────────────────────────────────────────────┴────────────────┘
```

**The shell** is the header (title, how many Sequences are left, the **Sequences Q** switch of the Sequence rail on the queue,
Undo while there is one, Exit), the main column holding the host each set's fragment goes into and four states with no set
(too few frames left, the report of a resolve, "This set could not be read" with Try again, and the queue's end: "All done", or
the count left with Start again), and on the queue alone the **Sequence rail** to its right. A new shell is loaded on every
open, so each session starts with every row open and no undo entry.

**The Sequence rail** is the right column, on the queue alone, listing every Sequence of the queue oldest first capture first,
scrolling by itself. Its header reads "Sequences" and the position, "4 of 12". A row holds the Sequence's cover Preview (its
first frame in capture order), its frame count ("8 frames") and its first capture's date ("12 Mar 2026", or "No date" for an
undated Sequence), and follows its set: after a recycling or an Undo it reads the frames and cover the set now has. A row
is a button, reached by Tab and pressed by Enter or Space. The current row wears the accent edge the Bundle rail's focused
frame does and stays scrolled into view; a Sequence already dealt with stays in place, dimmed with a check. The rail is shown or hidden by Q or the header's switch, a
choice the browser remembers for the next open; the walk works the same with it hidden.

**The Bundle rail** is the left column, scrolling by itself. From the top: the notices ("Showing the first 100 of 2,000
frames. The Sequence stays in the queue with the rest", "Too close to call", or in the warning color "Every frame is Too
bright: at least 8% blown highlights, the limit 5%"), then **Contenders**, then each Bundle in the rule's order. Each frame is a Preview that focuses it on
click, with its file name, its reasons ("Face sharpness 42 against 118, that person's sharpest") and its chips for its
other problems. A Pinned frame wears a pin mark and a Pick a check mark. A Bundle's header gives its name, its count, an
info (ⓘ) switch, a **Recycle** button and the first reason ("and 2 more"); it shows the
check while it holds a Pick, which its Recycle leaves in place. Every Bundle lists its frames. A Bundle's details, its
header's reason and its frames' reasons, are hidden until its info switch is pressed, so the rail reads as names and
chips; the switch is per Bundle kind, holds across sets, and the browser remembers it for the next open. The sole Contender is marked "The only frame
with no problem"; an unmeasured frame says "Not measured".

**The stage** is two panes from the originals: the pinned frame on the left and the focused frame on the right, or one
pane when nothing is pinned or the pinned frame is focused. A set opens on the rail's first two frames, the first pinned
and the second focused: its first two Contenders when it has them, else a sole Contender beside the first bundled frame, or
the first two bundled frames. Each pane carries a tag in its corner ("Keep" in the success color on a Pick, and the frame's
problems as chips), the file name, "Pinned" or a **Pin Space** button, and a **Keep** button that reads "Keep left 1",
"Keep right 2" or "Keep 1" with one frame on the stage, and a **Recycle** button ("Recycle Shift+1", "Recycle Shift+2")
that sends the frame to the trash at once, for a frame that is plainly no keeper. A pane hides its image and shows a spinner from the moment its
frame changes until the new image loads, so a frame is never shown under another's name. The focused frame's neighbours
in the rail are preloaded; a held arrow key does not queue originals ahead of the frame on show.

Hover over a pane and the **Loupe** shows the spot under the pointer at the original's pixels, so sharpness, noise and
eyes are judged on the file and not on a pane that shrinks it; it shows on the pane under the pointer alone. Its level
is one value for every frame, from 50% to 400% in steps of 50% (50% by default), counted in pixels of the display, so
100% shows each original pixel on one pixel of the screen whatever the display's scaling: the wheel over a pane steps
it, a rung for each notch or about 100 pixels of a trackpad's swipe, and so do + and - from the keyboard; the browser
remembers it for the next open, and a label in the lens's corner reads it. L shows the lens over the center of the
focused frame without the pointer, and L again hides it. Above 1:1 the pixels are crisp blocks, so blur and noise
are the file's and not the browser's smoothing. It works while the stage is zoomed to a Person, and shows nothing over
the bars beside the image or while a frame loads, so it never shows one frame's pixels under another's name.

Under each pane a **Histogram** strip shows the frame's red, green and blue channels as three filled shapes on one axis,
blended as light, so two that overlap read yellow, cyan or magenta and the three a neutral, with its luminance as a line
over them: a channel blown or crushed alone, or a color cast, shows where a gray curve hides it. The import measures the
four over the pixels the exposure measurements read and stores them with the frame, so the strip shows with the frame,
before its image has loaded. In its top corners it has the stored fractions of the frame's pixels crushed (left) and
blown (right), in blue and red while the Clipping blink is on, the numbers Too dark and Too bright are
judged on, so exposure is judged on the frame and the two strips compare side by side: the two share one scale, the
taller one's, so a bin drawn higher holds more of its frame's pixels. A click on it turns
on the **Clipping blink**: the frame's blown highlights flash red and its crushed shadows blue over the image, at the
levels the measurement counts them, so what Too bright and Too dark say is seen where it is; a second click turns it
off. It is one switch for the stage, on for both panes and through the arrows and the next sets, until clicked off or
Curation closes. It follows the zoom to a Person, and holds steady for a user who prefers reduced motion. The blink is
read in the browser from the loaded original, only while it is on. The strip of a frame the import did not measure is
empty.

Pinning keeps nothing. It holds a frame on the left to compare the others against. Pinning the focused frame replaces
the pinned one and moves focus to the next frame, so two stay on the stage. There is no unpinning; focusing the pinned
frame shows it alone and moving away brings the pair back.

**The face strip**, under the stage, is the main decision aid, since eyes and expression are judged by eye: one row
per Person (most frames first) and one column per frame in the rail's order, from the stored face crops, with a dash
where a frame has no Face of that Person. A column's head is the frame's Preview and focuses it. Clicking a crop zooms
both panes to that Person's box, or back out; a frame with no Face of the Person shows whole.

**The footer** holds the keys' hint on the left, at twice the size of the footer's other small text, Keep all and, on the
queue, **Previous P** and **Next N** on the right (each disabled with nothing left on its side; a selection or a Sequence opened
alone has neither), and in the center what Resolve will
do: "Keep IMG_0042.jpg, recycle 3" with one Pick, "Keep 2, recycle 3" with several. With no Pick and one frame on the
stage, that frame is kept; with no Pick and two on the stage, nothing is, and the center reads "Press 1 or 2 to keep a
frame" with no button, so a frame on the stage is never recycled on a guess. A row above says how many frames to be
recycled are in an album or a Location, since recycling takes them out and only Undo puts them back.

## 3. Keys

Bound on the document while Curation is open, ignored in a text field or with Ctrl, Cmd or Alt held. A letter works on any
layout: on one of another script, by its place on a QWERTY board (but Q on Greek and Hebrew, whose Q key types
punctuation). With Shift held only Shift+1, Shift+2 and + act; where + is Shift+1 (Swiss boards), it is the Loupe's, and
only the buttons recycle the left frame. In the Sequence rail, which Tab reaches as one stop, ↑, ↓, Home and End move
between its rows. Only the
arrows and the Loupe's + and - repeat when held, so a held key cannot resolve set after set or run through the queue. Enter or Space on a focused button
presses that button; a pointer click hands focus back to the shell so Enter resolves next.

| Key | Action |
|---|---|
| ← ↑ | Focus the previous frame in the rail's order |
| → ↓ | Focus the next frame |
| 1 | Toggle the left frame as a Pick (or the only frame on the stage) |
| 2 | Toggle the right frame as a Pick; nothing with one frame on the stage |
| Shift+1 | Recycle the left frame at once (or the only frame on the stage) |
| Shift+2 | Recycle the right frame at once; nothing with one frame on the stage |
| Space | Pin the focused frame and move on; nothing on the pinned frame |
| Enter | Resolve with the Picks; with none, the one frame on the stage; otherwise nothing |
| A | Keep all |
| R | Recycle the focused frame's Bundle, leaving any Pick in it; a Contender has none |
| H | Show or hide the Histogram strips |
| Q | Show or hide the Sequence rail (the queue alone) |
| N | Move to the next Sequence of the rail not yet dealt with; nothing with none (the queue alone) |
| P | Move to the previous such Sequence; nothing with none (the queue alone) |
| Z | Undo the last action |
| L | Show the Loupe over the center of the focused frame, or hide it |
| + or =, - | Step the Loupe's level up or down while it shows |
| Esc | Close Curation |

Actions run one at a time: an action's key or an arrow pressed while a set is being resolved or read does nothing, while
1, 2, Space, H, Q and the Loupe's keys still act on the set on show. A double click's later clicks are dropped after a first
click on a write (Recycle, Resolve, Keep all, Undo), since the write has put another control under the pointer; any other
control takes every click, so quick clicks on Next move a row each. A write that has been out a second shows a spinner
beside the title. The server gives a write up 45 s after it starts, its waits for the database included, saving nothing, and the snackbar
says the library is busy; every request gives up after a minute, and a write with no answer leaves no set on show, as a
failed read does, since it may have been saved. N, P and a click on the rail are moves, not actions: see **The walk of the queue**.

The wheel over a stage pane steps the Loupe's level, the one pointer gesture with an effect of its own; the arrows are
the rail's.

## 4. The walk of the queue

Opened from the toolbar, Curation reads the queue's rows once into the Sequence rail and requests one set's fragment at a
time. A row is open or done (code words, never shown): done once its set is resolved or kept (a Keep all that changed
nothing included), or once its Sequence answers with no content when reached, because too few frames are left, and open
otherwise. A done row stays in place, dimmed with a check, and the walk passes over it; a click on it does nothing. A
Sequence over the 100-frame window keeps its other frames and stays in the queue, but is done for this walk; Start again
offers it again. Undo of an outcome puts its row back to open and the walk back on it.

The moves:

| Move | Goes to |
|---|---|
| N | The nearest open row below. With none, nothing: the button is disabled |
| P | The nearest open row above. With none, nothing: the button is disabled |
| Click on an open row | That row. The current row does nothing while its set is on show, and reads it again while none is |
| After a Resolve, a Keep all, or a recycling that leaves too few frames | The nearest open row below, else the first open row from the top, else the end state |

A row that answers with no content when reached becomes done and the move goes on in its direction. A move with nothing
further stays on the set on show and on its row; with no set on show (a move from the unread state, or its Try again
meeting only rows that turned done) it reads on from the row it started at, as after an outcome, so the walk never stays
unread on a done row. The end state appears only when every row is done: "All done", or the
count with **Start again**, which reads the rows afresh, for Sequences imported meanwhile or one still holding frames past
the window. The next open row's set is read ahead in the direction of the last move, with its opening frames
preloaded, and shown when the walk reaches it while under a minute old and unchanged by a write of this session, so it
paints at once and each set is rendered once.

Leaving a set by a move remembers its Picks, pinned and focused frames and zoom, restored when the walk returns to it, for
as long as Curation stays open; a Resolve, a Keep all or a Sequence ending forgets it.

The latest move wins: N, P and a row click move the highlight at once, and a read that has been overtaken is ignored, so
the last move is the set that opens. Resolve, Keep all, Recycle, Undo, Try again and Start again stay one at a time: none
starts while a move is reading, and no move starts during one of them. N and P do not repeat while held. A failed read of a
move shows the unread state as any failed read does, and the rail, N and P still work there, so a Sequence that will not
read cannot block the rest.

A Sequence opened from its header or a selection has no Sequence rail, no N and no P. A Keep all that changes nothing
closes Curation, and so does Exit. A Resolve, or a Keep all that changes something, stays open on a report ("Kept 1 frame,
recycled 3 frames") with Undo and Exit. A Bundle's recycling that leaves too few frames shows the too-few state.

## 5. Outcomes and Undo

Every action is saved as it happens, so closing loses only the undo entry.

| Action | What happens |
|---|---|
| Resolve | Posts the Picks and the rest to `resolve`. The Picks are kept, the rest recycled, and the Sequence cleared when the set held all of it. |
| Keep all | `resolve` with nothing to recycle. On a whole Sequence this dismisses a wrongly grouped burst; on part of one it changes nothing. |
| Recycle a Bundle | Curation's `recycle`, which recycles as the grid's Recycle does, on the Bundle's frames (a Pick in it stays). The set is read again, keeping the pinned frame, the focused frame, the Picks and the zoom, and the Bundles are recomputed against the frames left. |
| Recycle a frame | Curation's `recycle` on a frame of the stage, a Pick or not. The set is read again as after a Bundle's recycling, and the next frame takes the recycled one's place: the frame left on the stage is the pinned frame and the next frame in the rail's order comes in on the right, so two stay on the stage. |
| Undo | One entry, the last mutation, undone through `reopen` with the Undo its answer held: the frames come back into their albums and Locations, and a Resolve's or Keep all's Picks into their Sequences; a recycled frame comes back on the stage beside the one it was recycled from, a Pick again if it was one. The set is read again by its own ID wherever the walk has gone: its row is open again and the walk goes back to it, or if Start again replaced the rows and it is in none, the rows are read afresh, which list the undone Sequence again. The result is reported as a restore is (a frame imported again since stays in the trash). |

A failed write goes to the snackbar and leaves the set on show, since nothing was saved. A failed read, whether it
opens Curation or follows an outcome, shows "This set could not be read" with Try again and never leaves a set on show
past its outcome, so a set whose outcome was saved cannot be acted on twice.

## 6. After closing

Exit and Esc close Curation; a backdrop click does not. The selection is reset on every close, resolved or not: the
set is done with, and a selection left standing would make the next one additive. The grid beneath keeps its scroll
position. If the session changed nothing net of its undos, nothing else moves. Otherwise the frames still recycled
leave the grid as the grid's own Recycle takes them (with the group counts and the total), and the Curate buttons come
off the Sequences cleared; kept frames stay under their old header until the next search, and a later page that
holds one again, under "No sequence", shows no second cell of it. When a recycled
frame had no cell (a walk of the queue recycles frames on pages never loaded), the grid searches again instead, since
the total and the group counts drop only for cells, and so it does for an account with Curate own alone, whose Curate
buttons count its own frames. On the map layout, which has
no cells, the search runs again. So it does when Curation closed with a write still out, or after a write gave up: what it
saved is unknown. The close never waits for such a write, and its late answer is dropped, but once it settles the grid searches again,
since the first search may have come before it was saved.

After each Resolve, Keep all, Bundle recycling and Undo, the counts refresh: the nav, folder, album and Location counts
and the number of Sequences to curate, which the toolbar's button reads. A move of the walk changes nothing and refreshes nothing.

## 7. Settings screen

The Triage section of the Settings screen holds the four Sequence Settings and the seven Curation thresholds, each
with a description of what it changes. The Face quality gap, the clipped and crushed fractions and the brightness gap
take no 0, which would put every frame in their Bundle, and the dark limit stays under the bright limit. All are Live. A Curation threshold is used by the next set read, with no restart
and no re-import. A Sequence Setting applies to the next assignment: both models' embeddings are stored at import, so a
changed threshold needs no re-import either, but Sequences already assigned stay as they are.

---

# Part 3: Research notes

These notes were written on 2026-10-31, before any of the above existed, as the options for a Curate view where the
user picks the best shot out of a batch of related images. What they led to is in Parts 1 and 2: the metadata and
perceptual-hash layers of batch detection became the Sequence rule and the global image embedding its likeness test,
the Laplacian and exposure metrics became Image quality, and the ideas that the worst face dominates and that the whole cast must be present became the Poor faces
Bundle, as tests rather than terms of a score. This part keeps only what was considered and not built, so it reads as
the options still open. A batch in the notes is a Curation set.

## What the stack offers

Most of the options below need no new native dependency:

- **OpenCV 4.9** via bytedeco, with the contrib modules: `img_hash`, `quality`, `features2d` (SIFT is in the main
  module since 4.4), `xfeatures2d`, `photo`, `ximgproc`, `dnn`, `dnn_superres`. The build file lists the presets
  (`build.mill`, `bytedecoPresetLibs`).
- **ffmpeg 6.1** and **openblas** via bytedeco.
- **ONNX Runtime** (`com.microsoft.onnxruntime`, CPU), which runs the two Scene models.
- **Faces**: YuNet detection with five landmarks and a score, ArcFace 512-float embeddings, and the embedding norm as
  `Face.quality` (see [faces.md](faces.md)). The Video path clusters detections across Sampled frames with the pure
  `cluster` and `mergeClusters` functions of `FaceRecognitionService`.
- **Vectors**: a pgvector column on PostgreSQL and the `sqlite-vector` extension on SQLite, wrapped by `withFaceVector`
  for the faces and by `withVectorSearch` for the Describe search.
- **Metadata**: metadata-extractor 2.19 feeds `ExtractedMetadata` and the `PublicMetadata` fields (device model,
  f-number, focal length, ISO, exposure time, date/time original), plus `originalCreatedAt` with its
  `CaptureDateSource`, `width`, `height`, GPS, and a SHA-256 `checksum` of the file.
- **The measurement stage**: `MeasureImageFlow` already holds the decoded BGR `Mat` of each image, so a new per-image
  metric is computed there without decoding again.

## 1. Grouping beyond the Sequence rule

The research saw grouping as layers, cheapest first, escalating only for borderline pairs: union-find over the pairs
that pass, restricted to a sliding window over the assets sorted by capture time, so the cost stays linear. The
Sequence rule is the first two layers (metadata, then the hash) with the transitive merge standing in for union-find.
The signals it does not use:

### Metadata not read

- **Orientation and focal length**, and sequential file names, would confirm a candidate the time gap proposes.
- **Maker sequence tags**: Apple writes a burst UUID in its MakerNote, Sony writes sequence numbers; metadata-extractor
  exposes these directories. They would group a burst without any image comparison.

### Hash variants (`opencv_img_hash`, ships)

- `BlockMeanHash` is the alternative to pHash; `RadialVarianceHash` tolerates rotation and `ColorMomentHash` colour
  edits. All compare by Hamming distance.
- A hash nails re-exports, resized copies and static-scene bursts, and is weak for reframing and zoom, which is what a
  burst with a moving photographer does. That weakness is where the next two layers come in.

### Global image embedding

What is built (Part 1 §1 and §2): every still image is embedded at import by two Scene models through ONNX Runtime,
**DINOv2 ViT-B/14** (768 floats, self-supervised and layout sensitive, the one for "same scene, different framing")
and the **SigLIP 2 ViT-B/16** image tower at 256 pixels (768 floats, semantic, trained against text), both stored on
the asset in a vector column per model (`vector` on PostgreSQL, a float32 BLOB on SQLite), and the Sequence rule
compares by cosine similarity under both, each model with its own threshold, two frames alike by either being one
Sequence. Each model sees the image its own way: DINOv2 the center square, the short side fitted to 224 pixels, and
SigLIP 2 the whole frame squashed to 256 × 256, as its checkpoint's processor does, so the edges of a wide frame stay
in view. ArcFace and YuNet stay on OpenCV DNN.

The SigLIP 2 embeddings are also searched by text: the Describe search embeds a description with the model's text
tower, exported beside the image tower with its token-embedding table and its tokenizer (`DescribeEmbedder`,
`Siglip2Tokenizer`), and the database ranks the assets by the cosine distance of their embedding from it, through an
HNSW index over the vectors at half precision on PostgreSQL and sqlite-vector's exact scan on SQLite
(`altitude/AGENTS.md`, **Describe search**). Its cutoff is measured below (**A description's match probability**).

Still open:

- **DINOv3** in DINOv2's place, or **MobileCLIP 2** in SigLIP 2's, as better or smaller models of the same two kinds;
  a column replaced, and a re-import of the library.
- **Similar-image search** over the stored embeddings ("more like this"). The SigLIP 2 column is indexed and ranked
  for the Describe search, whose statement would take an image's embedding as it takes a description's; the search
  entry is missing, and DINOv2's column has no index. The rule itself compares a frame with the handful of candidates
  of its window and needs none.
- An **aesthetic score** as a linear head on the SigLIP 2 embedding (see **Learned no-reference quality** below).

### Geometric verification for doubtful pairs (`features2d`, ships)

- SIFT or AKAZE keypoints, a brute-force or FLANN matcher, then RANSAC via `findHomography`. The inlier ratio proves
  two frames see the same physical scene from a nearby viewpoint. This is what Lightroom-style auto-stacking and
  panorama tools do.
- Tens of milliseconds a pair at 1280 px, so it runs only where the layers above disagree.

### People as a signal

The Jaccard overlap of Person sets between two images is a strong tie-breaker, and the pipeline already has it.

### Working thresholds (to calibrate on real files)

The first four rows are the Sequence Settings of Part 1 §6, with their defaults; the last is an untested starting point.

| Signal | Setting | Default |
|---|---|---|
| Capture gap | `sequence.max_gap_ms` | 60 s |
| pHash Hamming | `sequence.max_hash_distance` | 10 bits, only where an embedding is missing |
| DINOv2 cosine | `sequence.dinov2.min_similarity` | 0.80 |
| SigLIP 2 cosine | `sequence.siglip2.min_similarity` | 0.90 |
| Homography inliers | not built | 30% and up for a burst, 15% for a session |

The SigLIP 2 default is measured on **INRIA Holidays** (Jégou, Douze and Schmid, ECCV 2008): 1,491 personal holiday
photos in 500 groups, a group being the photos of one scene or object. Each image is embedded as an import embeds it
(`ImageUtil.matFromBytes`, `OnnxSceneEmbedder`), and every pair of the images is scored: 1,110,795 pairs, of which the
2,072 pairs of one group are the positives. A rule's precision, recall and F1 are of the pairs it calls alike against
those. The baseline is the rule with the model SigLIP 2 took the place of, the CLIP ViT-B/16 image tower at its
threshold of 0.90:

| Rule | Precision | Recall | F1 |
|---|---|---|---|
| `dinov2 ≥ 0.80` alone | 0.819 | 0.536 | 0.648 |
| `dinov2 ≥ 0.80 OR clip ≥ 0.90` (the baseline) | 0.538 | 0.744 | 0.625 |
| `dinov2 ≥ 0.80 OR siglip2 ≥ 0.88` | 0.499 | 0.821 | 0.620 |
| `dinov2 ≥ 0.80 OR siglip2 ≥ 0.89` | 0.549 | 0.780 | 0.644 |
| `dinov2 ≥ 0.80 OR siglip2 ≥ 0.90` (the default) | 0.610 | 0.752 | 0.674 |
| `dinov2 ≥ 0.80 OR siglip2 ≥ 0.91` | 0.667 | 0.717 | 0.691 |
| `dinov2 ≥ 0.80 OR siglip2 ≥ 0.92` | 0.713 | 0.676 | 0.694 |
| `dinov2 ≥ 0.80 OR siglip2 ≥ 0.93` | 0.755 | 0.638 | 0.692 |
| `dinov2 ≥ 0.80 OR siglip2 ≥ 0.94` | 0.792 | 0.599 | 0.682 |

0.90 is above the baseline on precision, recall and F1, and keeps the baseline's recall. 0.92 has the highest F1 among
the thresholds no less precise than the baseline, and trades recall for precision against it (0.676 against 0.744);
0.89 is the lowest that is no worse than the baseline on all three. What the figures do not say: a Holidays group is
one scene from any viewpoint, which is looser than a Sequence, so the recall is not a burst's; and the rule only ever
compares frames shot within the gap on one camera, where the pairs here are of the whole set, so the precision is a
floor (over the 11,408 pairs of groups at most two apart in the set's numbering, the baseline measures
0.80 / 0.74 / 0.77 and the default 0.83 / 0.75 / 0.79, with 0.89 the best F1 among those no less precise than the
baseline at 0.81 / 0.78 / 0.79). DINOv2's threshold was not swept. Both remain to calibrate on real files.

One order did not survive the change of model, and is accepted. On the unit fixtures (`SceneEmbedderTests`:
`people/bullock.jpg`, its middle third, and `people/affleck.jpg`, another portrait) DINOv2 finds the other photo less
like the original than the tight crop of the original is, the least like it of all. SigLIP 2 does not: it scores the
other portrait 0.69 and the crop 0.68, since it reads what a picture shows and two portraits show much the same. Both
are well under the threshold of 0.90, so neither pairs by it, but no test holds a different photo below a reframed
shot of the same one for SigLIP 2: that assertion is DINOv2's alone, and the rest of the fixture's order (the
burst-like copy above the flipped copy, the crop and the other photo; the other photo below the flipped copy) holds
for both models.

### A description's match probability

A description's embedding (`DescribeEmbedder`) and an image's SigLIP 2 Scene embedding give the probability, by the
model, that the two match: `sigmoid(cosine · t + b)` with the checkpoint's learned `t = 112.90` and `b = -16.77`
(`SceneModel.SIGLIP2_LOGIT_SCALE`, `SIGLIP2_LOGIT_BIAS`). A probability of 0.5 is a cosine of 0.149, and a hundredth
of cosine is a factor of about 3 in the odds. The Describe search ends its results at a minimum of this probability,
the Setting `search.describe.min_probability`, which it converts to a cosine (`SceneModel.siglip2Cosine`); this is the
measurement its default comes from. The rule: the probability that 90% of true image and description pairs reach,
rounded down to one significant figure.

Measured on **COCO 2017 val** (Lin et al., ECCV 2014): 5,000 everyday photos with 25,014 captions, five an image.
Each image is embedded as an import embeds it (`ImageUtil.matFromBytes`, `OnnxSceneEmbedder`) and each text as a
description is (`OnnxDescribeEmbedder`). A caption is a sentence ("A woman is sitting on a bench in a park."), where a
description is short ("woman in a park"), so each caption is cut to its noun phrase with spaCy's `en_core_web_sm`
parse: its head noun (the root when the caption is itself a noun phrase, else the subject of its verb) with its
determiners, numbers, adjectives, compounds, coordinated nouns and the prepositional phrases attached to it, and
without verbal clauses ("a man in a red shirt riding a wave" gives "a man in a red shirt"). That leaves 21,838
different pairs of an image and a phrase, 13,507 different phrases with a median of 4 words; the cut is automatic, and
a few phrases are a parser's mistake. A true pair is an image and a phrase of one of its captions; a mismatched pair is
a phrase and any image it was not cut from, 67.5 million of them.

90% of the true pairs reach a probability of 0.0000928 (a cosine of 0.066), so the rule gives **0.00009**:

| Probability | Cosine | True pairs kept | Mismatched pairs admitted | Photos found of 5,000, median (90th percentile) |
|---|---|---|---|---|
| 0.5 | 0.149 | 17.5% | 0.02% | 0 (3) |
| 0.1 | 0.129 | 35.9% | 0.10% | 2 (16) |
| 0.01 | 0.108 | 58.0% | 0.38% | 10 (53) |
| 0.001 | 0.087 | 75.5% | 1.01% | 36 (117) |
| 0.0003 | 0.077 | 83.4% | 1.67% | 62 (173) |
| 0.0001 | 0.067 | 89.6% | 2.67% | 92 (270) |
| 0.00009 (the rule's) | 0.066 | 90.2% | 2.80% | 95 (281) |
| 0.00001 | 0.047 | 97.7% | 7.12% | 195 (802) |
| 0.000001 | 0.026 | 99.6% | 17.09% | 436 (2,257) |

The same rule over other texts for the same images, since what a user writes lies between them:

| Texts | Different pairs | True pairs: median probability | 90% reach | Rounded down | Mismatched admitted there |
|---|---|---|---|---|---|
| The captions as written (median 10 words) | 25,007 | 0.53 | 0.0146 | 0.01 | 0.42% |
| Their noun phrases (median 4 words) | 21,838 | 0.024 | 0.0000928 | 0.00009 | 2.80% |
| The head noun's bare chunk, without the prepositional phrases (median 2 words: "a man") | 19,649 | 0.0042 | 0.0000327 | 0.00003 | 7.74% |

What the figures say. The probability is no likelihood a user can read at face value: the model's sigmoid was trained
against whole captions, and the shorter the text the lower a true pair scores, so a threshold that keeps nine in ten
true pairs of short phrases is four decimal places down. At 0.00009 a phrase finds a median of 95 of the 5,000 photos,
about one in fifty, so with a result limit of 1,000 it is the limit, not the probability, that ends most searches of
a library past some fifty thousand photos; the ranking is by cosine either way, and the best matches come first. The share
of mismatched pairs admitted is a ceiling on the false matches, not their count: a photo that no caption described as
"a man" can still show one. And COCO's photos are of everyday scenes with a few objects each, so a library of other
subjects can sit elsewhere on the scale.

As a check of the whole path, the nearest image of the 5,000 to a caption as written is its own for 53.1% of the
captions, and on the first 1,000 images the application's embeddings and the reference's (the checkpoint's processor
and PyTorch model) retrieve alike, 72.9% against 72.8%: the text embeddings are the same, and the image embeddings
are at a median cosine of 0.993 to the reference's, the difference being the resize. Lowercasing the text, which the
application does, is worth three points there: the reference with the captions as written retrieves 69.6%. The
scripts are not kept.

### A description's weaker matches

The match probability above ends a Describe search where nine in ten true matches are kept, which is far down the
ranking: a description of a COCO category finds a median of 172 of the 5,000 photos, of which about half show it. So
the results say where their tail begins: a result is a weaker match when its cosine to the description is under a
fraction of the best match's, the Setting `search.describe.weaker_match_ratio`, and the weaker matches follow the
others under a header. The line is a fraction of the best match and not a second probability because the cosines of
a description are on a scale of their own: the shorter the text, the lower a true pair scores (above), so a cosine
that ends the good matches of a sentence is over every match of two words. This is the measurement the default comes
from. The rule: the lowest fraction, to 0.05, at which nine in ten of the photos above the line show
what the description names. Nothing is hidden under the line, so a right photo under it costs a scroll, and a wrong
one above it is the line failing at what it is for.

Measured on **COCO 2017 val** again, its 5,000 photos embedded as an import embeds them (the preparation of
`OnnxSceneEmbedder` over the application's image tower, checked on two photos to give the embedding the application
stored, at a cosine of 1.0000). The descriptions are the names of COCO's 80 object categories ("dog", "traffic
light"), lowercased and embedded by the checkpoint's text tower, which `OnnxDescribeEmbedder` reproduces. A
description's results are the photos within the default match threshold (a cosine of 0.066), the nearest 1,000 at
most, and a photo is right when COCO annotates the category in it, at any size. Each figure is the mean over the 80
categories:

| Ratio | Photos above the line, median | Right, of those above | Right results kept above | Wrong results let above | Kept less let (Youden's J) |
|---|---|---|---|---|---|
| none (the whole results) | 172 | 52.9% | 100% | 100% | 0 |
| 0.50 | 142 | 60.5% | 94.1% | 71.0% | 0.231 |
| 0.60 | 94 | 76.8% | 79.1% | 28.4% | 0.507 |
| 0.65 | 79 | 83.9% | 69.8% | 15.2% | 0.546 |
| 0.70 | 62 | 88.2% | 60.1% | 8.3% | 0.518 |
| 0.75 (the rule's) | 46 | 91.5% | 50.1% | 4.4% | 0.458 |
| 0.80 | 34 | 94.4% | 40.0% | 2.1% | 0.379 |
| 0.90 | 10 | 97.7% | 17.4% | 0.3% | 0.171 |

With an article before the name ("a dog", "an apple") the figures move little: 92.4% right above the line at 0.75 and
89.8% at 0.70, and the best separation at 0.65 again.

What the figures say. At **0.75** nine in ten photos above the line are right and one wrong result in twenty-three is
let above it, at the price of half the right results standing under the header, where they are still shown, best
first. The line that separates right from wrong best, by the right results kept above less the wrong ones let above,
is lower, at 0.65: 84% right above it, 70% of the right results kept. An Admin who would rather have fewer right
photos under the header than fewer wrong ones above it lowers the Setting to that. A category's name is the plainest
description there is; for a caption as written, which says more than a short description does, the caption's own
photo is above the line at 0.75 for 91.3% of 5,000 captions, one an image, with a median of 8 photos above the line.
COCO annotates each category wherever it shows, however small, so a wrong photo here is one without the thing, and
the figures say nothing of a description that tells two alike subjects apart ("woman holding a baby" against a man
holding one), which the same cosine ranks close together. The scripts are not kept.

### Other open-source references

digiKam's similarity search (Haar wavelet signatures), czkawka (pHash family), imagededup (Python, CNN plus hashes).
Useful for threshold ideas, not as dependencies.

## 2. Measurements not taken

Any of these would be computed in `MeasureImageFlow` and stored on the asset or the Face, as the existing metrics are.

### Technical, no model needed

- **Sharpness**: Tenengrad (Sobel gradient energy) is more robust to noise than the variance of the Laplacian. A
  saliency map from `ximgproc` would give a subject region for an image with no faces, where today only the whole frame
  is measured. Resolution normalization: the fitted 1280 px box is the current answer.
- **Motion blur vs defocus**: gradient anisotropy separates them; exposure time times focal length from EXIF predicts
  shake.
- **Exposure**: histogram entropy, dynamic range and EXIF exposure bias, beyond the mean, clipped and crushed fractions.
- **Noise**: Immerkær's estimate from the Laplacian is cheap; ISO from EXIF corroborates it.
- **Colour and contrast**: RMS contrast, Hasler and Süsstrunk colourfulness, white balance cast from the mean a and b
  channels in Lab.
- **Composition**: horizon tilt from Hough lines, subject placement against thirds, headroom, and faces cut by the
  frame edge, which the YuNet boxes tell directly.
- **Z-scores within a batch** were the research's way to compare frames; the rule compares by a ratio or a gap to the
  best frame instead, which reads the same for a set of two.

### Learned no-reference quality

- **BRISQUE** ships in `opencv_quality`; it needs the two small model files from opencv_contrib
  (`brisque_model_live.yml`, `brisque_range_live.yml`).
- **NIMA** (aesthetic and technical heads, MobileNet backbone, small ONNX exports) gives a 1 to 10 aesthetic score.
- **LAION aesthetic predictor** is a linear head on a CLIP embedding, which no image carries: the stored semantic
  embedding is SigLIP 2's, so the head would be one trained on that, or the image embedded by CLIP as well.
- **MUSIQ**, **TOPIQ**, **CLIP-IQA**, **ARNIQA** are the research-grade scorers (the `pyiqa` zoo). Heavier, and only
  worth it if the simple metrics prove insufficient.

### Face-specific

- **Head pose** by `solvePnP` on the five YuNet landmarks against a 3D template: yaw, pitch, roll.
- **Eyes open and smile** need a second model; five landmarks cannot see an eyelid. The best single addition is the
  **MediaPipe Face Landmarker** (478 landmarks plus blendshapes: blink left and right, smile, and pose in one pass;
  TFLite, with ONNX conversions available). Lighter alternatives: the OpenCV Zoo facial expression model (smile only),
  or a 106-landmark model (InsightFace 2d106, PIPNet) with the eye aspect ratio for blink. The eye-state plan below
  takes this up.
- **YuNet's detection score** and the face's **cosine distance to the Person's centroid** over the set (lowest on the
  most canonical, frontal, sharp look) are two per-face readings the rule does not use.
- **OFIQ** (Open Source Face Image Quality, German BSI, 2024) implements ISO/IEC 29794-5 with a unified score and
  component measures: eyes open, mouth closed, pose, illumination, sharpness, occlusion. It is a C++ library on ONNX
  Runtime, so the checklist is worth borrowing; the dependency is not. Related research-grade face quality scorers:
  SER-FIQ, CR-FIQA, SDD-FIQA.

## 3. Ranking frames

The research's end point was a ranked set: a per-frame score aggregated over its faces so that the worst face
dominates (a minimum or a soft minimum, a generalized mean with a negative exponent, never the mean), a hard penalty
for a frame missing someone of the cast, and the frames ordered by the combined score with the rationale as per-face
chips. The rule keeps the chips and the two face tests and drops the score. The research's other reuse idea, clustering
the set's detections with the Video path's `cluster` and `mergeClusters` so that batch-level voting can resolve a face a
single-frame match would drop, is not taken either: the rule reads the Persons the recognition already assigned at
import.

## What is not there yet

- **Eyes closed** (`plans/todo/eye-state.md`): a per-Face eye-state measurement at import and an Eyes closed Bundle,
  the most serious problem a frame could have. Today eyes are judged in the face strip by eye. The landmarker it
  needs would bring smile and pose with it.
- **Beyond the Sequence rule's and the Describe search's use of the Scene embeddings**: similar-image search (a search
  entry, and an index on DINOv2's column) and the aesthetic score as a head on the SigLIP 2 embedding. The embeddings
  are stored for every still image; the rule reads both, and the Describe search ranks by SigLIP 2's.
- **Learned quality models** and the other measurements of §2.
- Nothing ranks the frames and nothing suggests a Pick beyond the sole Contender; the score is never read.
- Videos and animated images are never measured and never in a Sequence or a set.
- The modal's behaviour is checked in the browser, not by an automated test.
