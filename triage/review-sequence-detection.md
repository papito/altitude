# Sequence detection for Curation

Review of commit `30cc7aad`. Scope: how the import decides that frames are one Sequence, when that runs, how a Sequence
lives and ends, its cost, and the quality of the result. The Curation modal is covered only where it relies on
Sequences. SQLite was run; PostgreSQL was read.

## 1. Executive summary

The machinery is in good health. Assignment runs inside the completion transaction, one asset of a Library at a time,
with a turn and one-pass row locks; the rule is a small pure object with SQL prefilters that are tested against it; every
statement is scoped to the Library and the owner; the routes are gated and in the route table. I tried to break the
locking read, the dated window, the queue and its count at scale on SQLite and could not: plans and timings are fine
(numbers in section 2). The items of the earlier review (`plans/done/curation-review-findings.md`) that I re-read are in
the code as recorded.

The weak part is not the code but what the rule decides. Likeness by the two Scene models tells the kind of picture,
not the scene, and merges are transitive. Where a time window, a camera and a size narrow the candidates, that is
tolerable. For images with no capture time nothing narrows them but the size, and the result is wrong often enough to
show in an ordinary import: 152 different stock photos imported undated at one size gave six Sequences, none true, and
twelve different pages of text became one Sequence of twelve (SQ-1, confirmed by test). The dated rule does the same to
different subjects of one kind shot seconds apart (SQ-2). The project's own notes say the thresholds still need
calibration on real bursts; they do not say that the undated path has none of the gates the calibration assumed.

Three smaller things: a Sequence of more than 100 frames cannot be walked to its end once 100 Picks stand in its window
(SQ-3, recorded but understated); an undated import at the candidate cap reads 10,000 embedding pairs inside the
serialized completion, 0.2 to 0.4 s on SQLite and by my reckoning over a second on PostgreSQL (SQ-4); and an EXIF date
with no time of day counts as a camera clock time, which the glossary says it must not (SQ-5, confirmed by test).

I found no data loss, no cross-Library or cross-owner leak, and no race in the code I could run. Nothing here deletes
anything: the worst outcome of a false Sequence is that Curation offers different pictures as takes of one scene.

## 2. Architecture overview

**What a Sequence is.** No table: it is `asset.sequence_id`, shared by its members, and exists while any row carries
it, in the Trash too. Only a still image in Triage carries one. There is no row to lock, so the Library's Sequence
writers take a turn (`AssetDao.lockSequences`: an advisory lock on PostgreSQL, the one write connection on SQLite).

**What feeds it.** `MeasureImageFlow` (many at once, no database) decodes the staged file once and produces Image
quality, the perceptual hash, the Histogram and one embedding per Scene model (DINOv2 on a center square, SigLIP 2 on
the squashed whole). A failed measurement imports the asset unmeasured; a failed model leaves that embedding NULL; a
closed embedder or an unreadable file drops the asset. `MarkAsCompleteFlow` (one at a time per Library, upload order)
runs `LibraryService.completeImport`, which stores the measurements and, for an asset that stays in Triage, calls
`SequenceService.assign` in the same transaction. A destination folder sorts the asset on arrival, so it never has a
Sequence; neither has an External asset, a Video or an animated image.

**The rule** (`SequenceRule`, pure; the two candidate statements in `AssetDao` copy its cheap conditions):

| | Dated | Undated |
|---|---|---|
| Frame | triaged still with a hash, capture time from `ExifOriginal`, `ExifDigitized`, `XmpCreateDate` or `FileName` | triaged still with a hash and no capture time |
| Gates | same owner, same stored width and height, same camera model string or both none, at most `sequence.max_gap_ms` apart | same owner, same stored width and height |
| Likeness | either model at its threshold; the hash only where no model embedded both | the same |
| Candidates | the window, by `asset_triage_date_taken`, no limit | the 10,000 newest imports of the size, by `asset_triage_undated` |

An image dated by any other source (IFD0 DateTime, IPTC, PNG, QuickTime, container, GPS, an XMP date alone, the XMP
modify date) is neither kind and joins nothing. Capture times are wall clocks with offsets discarded, so time zones do
not enter; a clock set back splits a burst that straddles it, which I consider negligible. Midnight is handled (the
window's days are enumerated) and tested.

**Thresholds and where they come from.**

| Threshold | Default | Source |
|---|---|---|
| `sequence.max_gap_ms` | 60 s (1 to 600,000) | no measurement cited |
| `sequence.dinov2.min_similarity` | 0.80 | held fixed in the one experiment; no measurement of its own |
| `sequence.siglip2.min_similarity` | 0.90 | INRIA Holidays, all pairs: precision 0.61, recall 0.75 with DINOv2 (`docs/curation-batch-detection.md`) |
| `sequence.max_hash_distance` | 10 of 64 bits | no measurement cited |
| `Const.Sequence.UNDATED_CANDIDATES` | 10,000 | a cost bound |
| `Const.Curation.MAX_SEQUENCE_FRAMES` | 100 | a cost bound |

**Assignment.** Take the turn; read the candidates unlocked and keep the matches under one Settings snapshot; re-read
the matches locked in ID order, with every member of their Sequences when several merge; join the one Sequence, start a
new one, or merge into the one with most members (then earliest capture, then ID). No match leaves the asset alone.

**Transitive, and how far order matters.** Merging is transitive by design: A alike B and B alike C is one Sequence
whatever A and C are, and a chain can span any length of time. For dated frames the grouping does not depend on arrival
order: completions are serialized, every completed triaged frame in the window is a candidate, the Trash included, and
the match is symmetric, so each pair is judged once, when the later of the two completes, and the result is the
connected components of the match graph. It does depend on what happened between two arrivals: a frame sorted or purged
before its partner arrives is no candidate, and a Setting changed in between applies to later pairs only. For undated
frames it also depends on volume: past 10,000 of a size, older ones are never compared.

**Life.** Four writers change membership: an assignment, a sort out of Triage (clears it), a resolve (its Picks leave
when the set holds every live frame of the Sequence the account is shown), and a reopen (puts a Pick back, never
alone). A recycle, a restore and a move leave it, so a recycled frame keeps its Sequence and still attracts new frames.
The queue and its count are the Sequences with at least two live frames; a set is the first 100 live frames in capture
order. One-frame Sequences exist as states (all but one frame recycled or sorted): they are out of the queue, show in
the grid grouped by Sequence as a group of one, and take new frames. That is consistent with the design and tested.

**Cases traced, with no defect found.**

- Frames of one scene in different Imports, or out of order: every completed triaged frame of the owner is a candidate
  whatever Import it came with, and partial Sequences merge when a bridging frame arrives (tested).
- Two users at once: one substream per Library, so completions never overlap in a Library, and frames of two owners
  never pair. Two Libraries run side by side under separate turns.
- A file imported again after its asset was recycled: the copy joins the recycled frame's Sequence and brings a Pick
  that had left back into it, so the pair returns to the queue (tested). That follows from allowing the import.
- A stop or crash mid-import: the assignment is part of the completion's transaction, and an asset that never
  completed is discarded at the next start.
- A model file missing or failing to load fails the start. A model failing on one image leaves that embedding NULL,
  and the pair is judged by the other model, or by the hash where they share none.
- An account deleted during an import: the frame pairs as the Admin's it became (tested).
- A Sequence changing while Curation shows it: a resolve that names its Sequence recycles only frames still in it, and
  a frame that joined meanwhile keeps the Picks in the Sequence, so it returns to the queue (tested). A Sequence merged
  away answers no content and its rail row is marked done; Start again reads the queue anew.

**Where the complexity lies.** In the locking (`docs/concurrency.md` gives it a section of exceptions), and in keeping
`SequenceRule` and its two SQL copies in step. Both are well documented and tested. The risk I found is elsewhere, in
the decision itself.

**What I measured at scale on SQLite** (probe tests, reverted; M-series laptop):

| Read | Rows | Time |
|---|---|---|
| Undated candidates, none kept | 10,000 scanned | 170 to 200 ms |
| Undated assignment, all 10,000 match | 10,000 | 320 to 410 ms |
| Dated candidates in one window, all match | 5,000 | 93 to 119 ms |
| Dated assignment merging 1,251 Sequences of 5,000 frames | 5,000 | 191 ms |
| Queue count / queue, 2,501 Sequences of 10,000 frames | | 3 to 4 ms / 9 to 10 ms |
| Locking re-read of a merge (`lockSequenceFrames`) | plan | `MULTI-INDEX OR` over the key and `asset_sequence` |

## 3. Bugs and correctness concerns

### SQ-1. Undated images pair by likeness alone, across everything of their size, and chain

- **Severity:** High (wrong results in an ordinary import; nothing is lost). **Confidence:** the small batch is
  **Confirmed by test**; the growth with batch size is reasoned from the measured rate, not run.
- **Files:** `altitude/src/altitude/core/util/SequenceRule.scala:72-76` (`shotTogether`: undated frames always),
  `:85-95` (`lookAlike`); `altitude/src/altitude/core/dao/jdbc/AssetDao.scala:902-913`
  (`undatedSequenceCandidatesStatement`); `altitude/src/altitude/core/Const.scala:47`;
  `altitude/src/altitude/core/service/SequenceService.scala:95-111` (merge).
- **Problem:** a dated pair must be shot within a minute on one camera before likeness is asked. An undated pair needs
  the same owner and size only, so likeness decides alone, against up to 10,000 earlier images of that size however
  long ago they were imported, and every match merges transitively. The glossary says "among the recently imported
  images of their size"; the code bounds by count, not by recency. The two models rate pictures of one kind alike: two
  doctors in white coats, two Beetles, two close-ups of a man on a dark ground, any two pages of text.
- **Scenario and evidence:** a folder saved out of a messaging app (names such as `IMG-20240601-WA0001.jpg`, no EXIF,
  a few sizes) or a scanned document dropped into Triage.
  - Through the real pipeline, 152 different stock photos (the sample images), each cut to 1600 x 1200 and imported
    undated: 6 Sequences holding 13 photos, none of one scene, one a chain of three different Mustangs. 12 different
    pages of random text at 1200 x 1600: one Sequence of 12. The queue count read 7.
  - Pairwise on the originals: 4 of 11,476 different pairs are alike by either model (0.03%); within the 27 cars 2 of
    351 (0.6%). The project's own Holidays figures imply about 0.09% of different-scene pairs (996 of 1.1 million, from
    precision 0.61 and recall 0.75).
  - What that means for a batch: at 0.03 to 0.09% a pair, an image among 3,000 of its size has one to three false
    partners on average. Past one, transitive merging starts joining most of a batch into a single Sequence. I did not
    have 3,000 different images to run this.
- **Impact:** "Curate all N sequences" counts Sequences that are not scenes, and Curation presents different pictures
  as takes to cull, with its suggestions (blurry, poor faces, person missing) computed across unrelated frames. A user
  who trusts the grouping recycles pictures they meant to keep; the Trash holds them.
- **Fix:** give undated frames a gate of their own. In order of value:
  1. Bound by recency as the glossary says: candidates of the same Import, or imported within a short span
     (`created_at >= ?`; the index already ends in `created_at`).
  2. Ask more of likeness where it stands alone: both models, or higher thresholds. On my set `dinov2 >= 0.85 or
     siglip2 >= 0.92` left 0 false pairs of 11,476 and both-models left 1, at some cost in heavy reframing (table
     under SQ-2). Neither helps with text pages, which both models rate 0.95 to 0.99.
  3. Do not chain undated frames: join a Sequence only when alike to most of its members.
- **Effort:** M (rule, its SQL copy, tests, the glossary entry).
- **Reproduction** (in `SequenceServiceTests`, tagged `Focused`, `env -u JAVA_HOME make test-focused-sqlite`):

```scala
  test("PROBE: distinct photos and text pages imported undated at one size", Focused) {
    import java.nio.file.{Files, Paths}
    import org.opencv.core.{CvType, Mat, MatOfByte, Point, Rect, Scalar, Size}
    import org.opencv.imgcodecs.Imgcodecs
    import org.opencv.imgproc.Imgproc
    import scala.jdk.CollectionConverters.*

    def jpeg(image: Mat): Array[Byte] = {
      val buffer = new MatOfByte()
      try { Imgcodecs.imencode(".jpg", image, buffer); buffer.toArray }
      finally buffer.release()
    }
    // The center 4:3 of the photo at 1600 x 1200, as a messaging app's copy
    def atOneSize(file: java.nio.file.Path): Array[Byte] = {
      val image = altitude.core.util.ImageUtil.matFromBytes(Files.readAllBytes(file))
      val (w, h) = (image.cols(), image.rows())
      val (cw, ch) = if (w * 3 >= h * 4) (h * 4 / 3, h) else (w, w * 3 / 4)
      val crop = new Mat(image, new Rect((w - cw) / 2, (h - ch) / 2, cw, ch))
      val out = new Mat()
      try { Imgproc.resize(crop, out, new Size(1600, 1200), 0, 0, Imgproc.INTER_AREA); jpeg(out) }
      finally List(out, crop, image).foreach(_.release())
    }
    def page(seed: Int): Array[Byte] = {
      val random = new scala.util.Random(seed)
      val canvas = new Mat(1600, 1200, CvType.CV_8UC3, new Scalar(255, 255, 255))
      (0 until 36).foreach { line =>
        val words =
          (0 until 6 + random.nextInt(5)).map(_ => random.alphanumeric.filter(_.isLetter).take(2 + random.nextInt(8)).mkString)
        Imgproc.putText(canvas, words.mkString(" ").toLowerCase, new Point(70, 90 + line * 41),
          Imgproc.FONT_HERSHEY_SIMPLEX, 0.8, new Scalar(20, 20, 20), 2)
      }
      try jpeg(canvas)
      finally canvas.release()
    }

    val root = Paths.get(System.getProperty("user.home"), ".cache/altitude/doc-images/images")
    val files = {
      val walk = Files.walk(root)
      try walk.iterator().asScala.filter(_.toString.toLowerCase.endsWith(".jpg")).toList.sorted
      finally walk.close()
    }
    val photos = files.zipWithIndex.map((file, n) => importUndated(atOneSize(file), n + 1).persistedId -> file.getFileName.toString)
    val pages = (1 to 12).toList.map(seed => importUndated(page(seed), 1000 + seed).persistedId -> s"page-$seed")
    val names = (photos ++ pages).toMap
    val sequences =
      names.keys.toList.map(testApp.service.asset.getById).filter(_.sequenceId.isDefined).groupBy(_.sequenceId.get)
    println(s"${sequences.size} Sequences holding ${sequences.values.map(_.size).sum} of ${names.size} images")
    sequences.values.toList.sortBy(-_.size).foreach(frames => println(frames.map(f => names(f.persistedId)).sorted.mkString(", ")))
    println(s"queue count ${testApp.service.curation.countQueue()}")
  }
```

  Observed:

```
7 Sequences holding 25 of 164 images
page-1, page-10, page-11, page-12, page-2, page-3, page-4, page-5, page-6, page-7, page-8, page-9
02-red-ford-mustang.jpg, 04-blue-classic-mustang.jpg, 06-red-mustang-at-dusk.jpg
23-red-beetle-on-cloudy-day.jpg, 27-orange-beetle-on-city-street.jpg
21-trio-discussing-a-laptop.jpg, 23-three-colleagues-sharing-ideas.jpg
94-doctor-with-folded-arms-in-medical-office.jpg, 96-doctor-in-white-coat-in-bright-clinic.jpg
08-square-close-up-of-a-man.jpg, 41-man-smiling-against-dark-background.jpg
21-volkswagen-beetle-in-houston.jpg, 25-green-beetle-at-car-show.jpg
queue count 7
```

  I looked at the doctor, Beetle and close-up pairs: different people, cars and places.

### SQ-2. Dated frames of different subjects of one kind, shot seconds apart, become one Sequence

- **Severity:** Medium. **Confidence:** the constructed case is **Confirmed by test**; how often a real shoot does
  this is not measured, for lack of labelled bursts.
- **Files:** `altitude/src/altitude/core/util/SequenceRule.scala:61-95`;
  `altitude/src/altitude/core/models/Settings.scala:425-454`; `docs/curation-batch-detection.md` (the calibration).
- **Problem:** inside the window the rule is the same likeness test, and a chain has no end. The calibration scored
  SigLIP 2 on holiday photos with DINOv2 held at 0.80; the gap, DINOv2's threshold and the hash distance have no
  measurement behind them, and the notes say both thresholds "still need calibration on real bursts". That is recorded.
  What the record does not show is what the rule does in a shoot where the subject changes and the kind of picture does
  not: a car show, a row of headshots, products on one table.
- **Scenario and evidence:** the same 152 photos at one size, on one camera model, a frame every 5 s in file order
  (which keeps like subjects near each other, as a shoot does): 5 Sequences holding 11 photos, none of one scene. Every
  20 s: 3 Sequences holding 6.
- **What I measured for the other direction** (false splits), on synthetic next frames of the 152 photos and 25 test
  fixtures, 177 in all. These model the camera moving, not the subject, which I could not synthesize honestly:

  | Change | Still alike (either model) | DINOv2 alone | SigLIP 2 alone | Hash at 10 bits |
  |---|---|---|---|---|
  | Shift 1% and 6 levels brighter | 177 | 177 | 177 | 134 |
  | Zoom in 10% / 20% / 40% | 177 / 177 / 166 | 177 / 175 / 134 | 177 / 177 / 161 | 67 / 11 / 6 |
  | Two crops panned 15% / 30% apart | 177 / 173 | 173 / 146 | 177 / 169 | 8 / 6 |
  | Tilt 3 / 8 degrees | 177 / 177 | 171 / 170 | 177 / 177 | 133 / 22 |
  | One stop over / under | 174 / 177 | 171 / 177 | 167 / 177 | 147 / 177 |
  | Blur, sigma 0.2% / 0.5% / 1% of the long side (152 photos) | 152 / 147 / 4 | 152 / 147 / 3 | 150 / 21 / 1 | 152 / 152 / 150 |
  | Motion blur over 1% / 3% of the width (152 photos) | 151 / 81 | 150 / 76 | 139 / 41 | 152 / 152 |

  So reframing, tilt and exposure are held well, by the embeddings and not by the hash. A badly blurred frame, the one
  Curation most wants to show as Blurry, falls out of its burst about half the time at heavy motion blur and almost
  always at heavy defocus, and is then a lone image in Triage.
- **Thresholds on the same data** (false pairs of 11,476 different photos; frames kept of 152 for zoom 20%, zoom 40%,
  pan 30%, one stop over):

  | Rule | False pairs | Kept |
  |---|---|---|
  | `dinov2 >= 0.80 or siglip2 >= 0.90` (default) | 4 | 152, 147, 150, 149 |
  | `dinov2 >= 0.85 or siglip2 >= 0.92` | 0 | 151, 136, 136, 146 |
  | both at the defaults | 1 | 151, 116, 122, 142 |

  A small set of three subjects; it shows the trade, not where to set it.
- **Impact:** as SQ-1, limited to shoots of that shape. A long session also becomes one Sequence of hundreds, of which
  Curation shows the first 100 (SQ-3).
- **Fix:** do the calibration the notes ask for, on labelled bursts, and keep the harness in the repository (the notes
  say "The scripts are not kept"). Until then I would not change a default on this evidence. Signals the notes already
  list (burst tags, focal length, file name numbering) would separate a burst from a walk past like subjects better
  than a threshold can.
- **Effort:** M for a harness and a labelled set; L with new signals.
- **Reproduction** (same suite and command; `atOneSize` and `files` as in SQ-1):

```scala
  test("PROBE: distinct photos shot five seconds apart on one camera", Focused) {
    val start = java.time.LocalDateTime.of(2024, 6, 1, 9, 0, 0)
    val format = java.time.format.DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss")
    val names = files.zipWithIndex.map { (file, n) =>
      val taken = start.plusSeconds(n * 5L).format(format)
      importFrame(atOneSize(file), taken = Some(taken), model = Some("Camera 5")).persistedId -> file.getFileName.toString
    }.toMap
    val sequences =
      names.keys.toList.map(testApp.service.asset.getById).filter(_.sequenceId.isDefined).groupBy(_.sequenceId.get)
    println(s"${sequences.size} Sequences holding ${sequences.values.map(_.size).sum} of ${names.size}")
    sequences.values.foreach(frames => println(frames.map(f => names(f.persistedId)).sorted.mkString(", ")))
  }
```

  Observed:

```
5 Sequences holding 11 of 152
02-red-ford-mustang.jpg, 04-blue-classic-mustang.jpg, 06-red-mustang-at-dusk.jpg
21-volkswagen-beetle-in-houston.jpg, 25-green-beetle-at-car-show.jpg
21-trio-discussing-a-laptop.jpg, 23-three-colleagues-sharing-ideas.jpg
94-doctor-with-folded-arms-in-medical-office.jpg, 96-doctor-in-white-coat-in-bright-clinic.jpg
23-red-beetle-on-cloudy-day.jpg, 27-orange-beetle-on-city-street.jpg
```

  The embeddings behind the tables came from a probe in `SceneEmbedderTests` (`make test-focused-unit`) that embedded
  each image and 17 variants with `OnnxSceneEmbedder` after `ImageUtil.matFromBytes`, as an import does, and wrote
  them to a file I analyzed outside the repository.

### SQ-3. A Sequence of more than 100 frames cannot be finished once its window holds 100 Picks

- **Severity:** Medium (only for Sequences past the window). **Confidence:** **Confirmed by reading**, and by the
  existing test `CurationServiceTests` "Resolving part of a large Sequence recycles only its unpicked frames and keeps
  the Sequence" (`altitude/test/src/altitude/core/integration/CurationServiceTests.scala:409-451`), which asserts the
  behavior.
- **Recorded:** `docs/sequences.md` (**Curation**) says that on a window Keep all changes nothing and the Sequence stays
  in the queue, and the set says "This Sequence stays queued". The record understates what follows.
- **Files:** `altitude/src/altitude/core/service/CurationService.scala:81-89` (the window),
  `:134-142` (Picks leave only when the set holds every live frame);
  `altitude/src/altitude/core/dao/jdbc/AssetDao.scala:1048-1056` (first 100 in capture order).
- **Problem:** a Pick of a partial set stays in the Sequence, and the window is always the first 100 live frames in
  capture order. So every Pick comes back in the next window, ahead of the frames not yet seen. Each round shows fewer
  new frames, and once 100 Picks stand in the window no later frame is ever shown: a resolve of that window is Keep
  all, which changes nothing.
- **Scenario:** a time-lapse of 400 frames at 2 s, all alike, one Sequence. The user wants every second frame. Round
  one keeps 50 and recycles 50; round two shows those 50 again with 50 new; after a few rounds the window is 100 Picks
  and 200 frames were never compared. Or the user wants the whole time-lapse: Keep all does nothing, and "Curate all 1
  sequences" stays lit for as long as the frames are in Triage.
- **Impact:** the queue never empties and part of the Sequence is unreachable in Curation. The way out is to sort the
  kept frames out of Triage, which clears their Sequence; nothing in the modal says so.
- **Fix:** let a window move. Either read the window after the frames this account already kept (a kept mark, or the
  last capture time resolved), or let the Picks of a windowed set leave the Sequence as the Picks of a whole one do,
  since they were compared with their neighbors. The second is smaller and keeps "decides by the whole membership" for
  selections.
- **Effort:** M.

### SQ-4. An undated import at the cap reads 10,000 pairs of embeddings inside the completion

- **Severity:** Medium on PostgreSQL, Low on SQLite. **Confidence:** SQLite **Confirmed by test** (timings above);
  PostgreSQL **Plausible, not verified** (reasoned, with one microbenchmark).
- **Recorded in part:** item 17 of `plans/done/curation-review-findings.md` says the cost is bounded. It is; this is
  what the bound costs.
- **Files:** `altitude/src/altitude/core/service/SequenceService.scala:51-58`;
  `altitude/src/altitude/core/dao/jdbc/AssetDao.scala:890-913`;
  `altitude/src/altitude/core/dao/postgres/PostgresOverrides.scala:59-63` (a vector read as text and split);
  `altitude/src/altitude/core/Const.scala:47`.
- **Problem:** each undated import reads the two embeddings of up to 10,000 candidates and compares them in the JVM,
  while it holds the SQLite write connection or the Library's Sequence turn, in the one stage of the pipeline that
  runs one asset at a time. On SQLite that is 17 microseconds a candidate. On PostgreSQL an embedding arrives as text,
  about 9.4 KB each: 189 MB over the connection per import at the cap, and parsing 20,000 such vectors took 0.8 s in a
  loop of my own, before the transfer.
- **Scenario:** 10,000 files of one size from a messaging app or a scanner, imported into Triage. On SQLite the reads
  add about 15 minutes in all (the sum of a growing scan), then 0.2 to 0.4 s for each further file, and every other
  writer waits that long each time. On PostgreSQL each import past the cap would spend over a second in the completion,
  so the completion, not the decoding, sets the import's pace.
- **Impact:** slower bulk imports of undated files; on SQLite short stalls of every write.
- **Fix:** compare in the database and return the IDs with two similarities, which the rule then judges
  (`1 - (dinov2_embedding <=> ?)` on PostgreSQL; sqlite-vector is already loaded for Describe search, though I did not
  check that it offers a scalar distance). A recency bound (SQ-1, fix 1) also cuts the scan to the batch at hand.
- **Effort:** M.
- **Reproduction** (in `SequenceServiceTests`, which mixes in `SearchPlans`; `Focused`, `make test-focused-sqlite`):

```scala
  test("PROBE: cost of an undated assignment at the cap", Focused) {
    val settings = testApp.settings.library
    val template = importUndated(frame(0), 1)
    val newFrame = importUndated(frame(1), 2)
    def timed[T](label: String)(f: => T): T = {
      val started = System.nanoTime
      val result = f
      println(f"$label: ${(System.nanoTime - started) / 1e6}%.0f ms")
      result
    }
    atScale {
      seedCopies(template.persistedId, copies = 10000, folders = 1)
      update(
        "UPDATE asset SET perceptual_hash = (SELECT perceptual_hash FROM asset WHERE id = ?), " +
          "dinov2_embedding = (SELECT dinov2_embedding FROM asset WHERE id = ?), " +
          "siglip2_embedding = (SELECT siglip2_embedding FROM asset WHERE id = ?) WHERE perceptual_hash IS NULL",
        template.persistedId, template.persistedId, template.persistedId)
    } {
      timed("none kept")(testApp.DAO.asset.getUndatedSequenceMatches(newFrame, 10000)(_ => false))
      timed("rule applied")(
        testApp.DAO.asset.getUndatedSequenceMatches(newFrame, 10000)(SequenceRule.matches(newFrame, _, settings)))
      timed("whole assignment")(
        testApp.service.sequence.assign(stored(newFrame).copy(sceneEmbeddings = newFrame.sceneEmbeddings)))
    }
  }
```

  Observed (the run repeated each read three times, and the assignment twice): none kept 170 to 199 ms, rule applied
  172 to 184 ms (10,000 of 10,000 kept), whole assignment 320 and 407 ms.

### SQ-5. An EXIF date with no time of day counts as a camera clock time

- **Severity:** Low. **Confidence:** **Confirmed by test.**
- **Recorded in part:** item 15 of the earlier review fixed this for XMP dates and for file names. EXIF was left.
- **Files:** `altitude/src/altitude/core/util/CaptureDateResolver.scala:47-57` (`parsed`, `tag` and `exif` use
  `WallClockParser.parse`, which reads a date alone as midnight), `:232-233` (the date-only formats), against
  `:90-96` (`xmpCreation`, which asks `parseTimed`); `altitude/src/altitude/core/util/SequenceRule.scala:23-28`.
- **Problem:** `Date/Time Original` or `Date/Time Digitized` holding `2024:06:01` resolves to midnight with the source
  `ExifOriginal` or `ExifDigitized`, both camera clock sources. The glossary says a date without a time does not
  count: every such image of one day is 0 s from the others.
- **Scenario:** scans or old photos whose date was written by a tool that leaves the time out. Three frames, two with
  the date alone and one at `00:00:00`, went into one Sequence.
- **Impact:** small: such values are rare, and likeness still has to hold. It is the dated rule working as the undated
  one for those images. A time typed by hand for a whole batch has the same effect and cannot be told apart.
- **Fix:** have the EXIF rungs ask `parseTimed` and give a date alone a source of its own outside
  `CameraClockSources`, as `XmpDateOnly` is, or no capture time for the rule's purposes.
- **Effort:** S.
- **Reproduction** (same suite and command):

```scala
  test("PROBE: an EXIF date with no time", Focused) {
    val a = importFrame(frame(0), taken = Some("2024:06:01"))
    val b = importFrame(frame(1), taken = Some("2024:06:01"))
    val c = importFrame(frame(2), taken = Some("2024:06:01 00:00:00"))
    List(a, b, c).map(stored).foreach(x => println(s"${x.originalCreatedAt} ${x.originalCreatedAtSource} seq=${x.sequenceId}"))
  }
```

  Observed, three times: `Some(2024-06-01T00:00) Some(ExifOriginal) seq=Some(5c2f6fe6-1a7d-4bc7-8204-154cf798fb39)`.

### SQ-6. Nothing records which model made a stored embedding

- **Severity:** Low today (one model set exists). **Confidence:** **Confirmed by reading.**
- **Files:** `altitude/resources/migrations/sqlite/all.sql:292-297`, `altitude/resources/migrations/postgres/all.sql:304-309`;
  `altitude/src/altitude/core/models/SceneEmbedding.scala:108-117`; `docs/runtime.md` (**Model files**).
- **Problem:** a new set of model files is a new release tag with new pins, and stored embeddings stay as they are.
  After such a change a frame embedded by the new model is compared with Triage frames embedded by the old, as if they
  were of one space; SigLIP 2's are also what a Describe search ranks, Library-wide. Nothing marks a row's model, so
  nothing can skip, flag or redo it. If a new model had another dimension, `similarity` would throw inside the
  completion and fail every import that meets an old candidate.
- **Scenario:** the first model update.
- **Impact:** silent false splits in Triage across the update, and a Describe search over mixed embeddings.
- **Fix:** store the model tag with the embeddings (one small column, or one per model), compare only equal tags, and
  let the hash decide otherwise, as it does where an embedding is missing. It is also what a later re-embedding job
  would select by.
- **Effort:** S now, more once rows of two tags exist.

### SQ-7. A Sequence's Curate button follows the search's matches, not the Sequence

- **Severity:** Low. **Confidence:** **Confirmed by reading**; not checked in a browser.
- **Files:** `altitude/views/htmx/results_grid_grouped.scala.html:55`.
- **Problem:** the button needs `group.total >= 2`, and `group.total` counts the frames the search matches. Its own
  comment and `docs/ui/curation.md` say it stands for the frames Curation would show, which are the whole Sequence's.
  Under a narrowed Triage search a five-frame Sequence with one match has no button, and with two matches a button that
  opens all five.
- **Fix:** gate on the Sequence's live count (`countOwnedSequenceFrames` already reads it for Curate own).
- **Effort:** S.

### Already recorded elsewhere

- The thresholds are uncalibrated on real bursts: `docs/curation-batch-detection.md`. SQ-1 and SQ-2 add measurements.
- Keep all on a window changes nothing: `docs/sequences.md`. SQ-3 is its consequence.
- Past the undated cap older frames are not compared: `SequenceService.scala:53-57`, logged at DEBUG.
- Nothing measures or embeds an asset again; a failed measurement leaves the image out of Sequences for good:
  `docs/sequences.md`, `docs/import.md` (**Failures**).
- A model file in place is checked by its size alone: `docs/runtime.md` (**Model files**).
- No near-duplicate detection across the Library: `docs/READINESS.md`.
- A single-channel image is dropped at face detection, before it is measured, so it never reaches a Sequence: FD-1 of
  the face detection review.
- Library scoping and the gates of the Curation routes: the security review ran them; I read the eight routes, their
  rows in `RouteTableTests` and every Sequence statement's `repository_id`, and found nothing to add.

**The earlier review** (`plans/done/curation-review-findings.md`). I re-read items 1, 6, 7, 8, 15, 17, 22, 23 and 32
against the code: each is as recorded. Two say less than is true: item 15 (SQ-5) and item 17 (SQ-4).

## 4. Improvement opportunities

- **A way to assign again.** `SequenceService.assign` has one caller, the completion. So a changed threshold reaches
  new imports only, the calibration the notes call for cannot be tried on frames already in Triage, and a fix to SQ-1
  or SQ-5 leaves existing false Sequences in place. An Admin action that clears and reassigns the Sequences of a
  Library's Triage, in capture order under the turn, would cover all three. The face detection review asks for the
  same of Faces ("A way to detect again"). Effort: M.
- **Keep the calibration.** A small labelled set of real bursts and the script that scores a rule on it, in the
  repository. Every number in section 3 had to be produced from scratch, and the notes' own scripts "are not kept".
  Effort: M.
- **Say the invariant in the schema.** Only a triaged asset carries a Sequence, by a rule in `docs/sequences.md` that
  each writer has to remember; the schema checks it for External assets only. `CHECK (sequence_id IS NULL OR is_triaged
  = TRUE)` in both `all.sql` files costs nothing. Effort: S.
- **Make the glossary and the code agree on "recently imported"** (SQ-1), whichever way.
- **Log the cap at INFO, once an Import.** Today a batch that passes 10,000 says so at DEBUG, per asset.

**Worth preserving**

- `SequenceRule` as the one authority, pure, with the SQL copies named in its comments and tested by the rows they
  scan.
- Assignment in the completion transaction, serialized per Library in upload order: it is why the dated grouping does
  not depend on arrival order.
- The turn plus one-pass locking, and deciding on rows as locked. I could not construct a lost or lone assignment.
- Camera clock sources only. Excluding container, GPS and modification times is right, and SQ-5 is the one hole.
- One owner per Sequence, enforced in the rule and in both statements.
- Bulky columns last and out of general reads; streamed candidate reads.
- A resolve that names its Sequence and leaves what others took out meanwhile; the Undo sealed and stamped.
- Models opened at the start, so no Library is imported on the hash alone; the closed-embedder exception.
- The partial indexes: the queue, its count and the locking reads stayed in single-digit milliseconds at 10,000
  frames.

## 5. Testing gaps

- **No test imports two different pictures that look alike.** Every Sequence test uses one synthesized burst and one
  unlike picture, so the suites cannot see SQ-1 or SQ-2. A handful of fixture pairs (two documents, two cars) with the
  Scene models on would pin whatever behavior is chosen.
- **No capture date test for an EXIF date alone** (SQ-5); `CaptureDateResolverTests` has it for XMP.
- **No test of a walk through a Sequence longer than the window** over several resolves (SQ-3). The existing test
  stops after one.
- **No cost test at the undated cap.** The Slow tests check the plans, not the time or the rows carried.
- **A chain longer than the gap** (frames at 0, 50 and 100 s as one Sequence) is the design and has no test that says
  so.
- **Most suites run with the Scene models off**, so their Sequences form by the hash, a path production almost never
  takes (an embedding is missing only where a model fails on a decodable image). That is a sound trade for speed; it
  means only `SequenceServiceTests` and `SceneEmbedderTests` exercise what users get.
- **A frame with one embedding** (one model failed) is covered in the unit rule tests only.

## 6. Recommended priorities

1. **SQ-1.** Bound the undated path by recency, and decide whether likeness alone may chain. It is the one place where
   an ordinary import gives plainly wrong Sequences.
2. **SQ-5.** An hour's change that closes the last date-without-time hole.
3. **A labelled burst set and its harness**, then SQ-2 with data. Do not move a default before that.
4. **SQ-3.** Let a window advance, so long Sequences can be finished or dismissed.
5. **A way to assign again**, so 1 to 3 can reach what is already in Triage.
6. **SQ-4**, on PostgreSQL first, measured there before anything is changed.
7. **SQ-6** before the first model update; SQ-7 whenever the template is next open.

## 7. Remaining uncertainties

- **PostgreSQL was not run.** The advisory turn, `FOR UPDATE` in one pass, `READ COMMITTED` and the retry were read,
  not exercised; their two-thread tests exist and I could not run them. SQ-4's PostgreSQL figure is a reckoning.
- **No real bursts.** I have no labelled set of frames shot as one scene, so recall on what matters most, a subject
  that moves between frames, is not measured. The synthetic next frames model camera motion, exposure and blur only.
  The false merge rates are from 152 stock photos of three subjects and synthetic text pages; a personal library will
  differ, and I expect a real shoot of like subjects to pair more often than stock photos do, not less.
- **The large undated batch** (SQ-1) is extrapolated from the pair rate. I did not import thousands of different
  images.
- **The Holidays figures** are the notes'; I did not rerun them.
- **The Curation modal** was read at its boundary, not run. Nothing was checked in a browser, and I did not start the
  application: every check was a test or a read.
- **Not investigated:** `CurationRule`'s tests of a set, the modal's own behavior, Group by Sequence's paging (the
  search review's), animated images other than GIF being taken for stills.

**Cleanup.** Every probe test was reverted: `git status --short` in the worktree prints nothing. No commits. The
worktree's Mill daemon was shut down (`./mill shutdown`). I started no application instance. The branch is checked out
again as the last step. Probe output and analysis scripts are in
`/private/tmp/claude-501/s/657177454947/scratchpad/agents/sequence-detection/`.
