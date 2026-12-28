# Image edits: the Edit, its two renderers and its edited images

The Edit panel, its session, the stage and the tools are **Edit panel** (`docs/ui/detail.md`).

## Do

- **Never write to an original, and never let an Edit change what is measured.** Image quality, the stored Histogram and
  hash, the Scene embeddings (so Sequences and the duplicate check) and the unedited Preview stay the original's.
- **Change the geometry or the math on both sides in one change** (**Parity**), or the picture changes as the server's
  render replaces the canvas. A vector that one side misses is a bug of that side: never widen its tolerance.
- **After a shader change, compare the canvas with the Display image in a browser**, as no test draws the shaders.
  Expected differences: resampling, a 16-bit original (the browser decodes 8), 8-bit passes where half floats are
  unavailable, the lossy WebP and, in the Crop tool, blurs mirrored at the output's edges, not the crop's.
- **Give every render a new revision. Store its images before the commit, and delete the replaced ones only after it**
  (**Versions of an image**, `docs/import.md`).
- **Build a Preview's URL with `Urls.Content.preview` or `content-urls.js`**, which add the revision. A new place that
  shows one carries `editRev` and the content key. Curation alone shows the original's Preview (`Urls.Content.item`), as
  it judges captures.
- **Call `EditRenderService.enqueue` after the commit of whatever changes an Edit or its original.** It is debounced per
  asset.
- **Read, decode and render an original outside any transaction**, then compare the asset's checksum under its lock: an
  External asset may have become another picture meanwhile.
- **Read `edit_rev` and the Edit in one snapshot** (`AssetEditService.editOf`), or a render that commits in between pairs
  the new rendered version with the old revision.
- **Edit a raw asset from its Camera picture** (`AssetService.readShown` or `bytesToEdit`), never from the raw file: a
  decoder may find only its thumbnail.
- **Take an Edit in through `EditRecipe.parse` alone**, and give `recipe.js`'s `normalize` the same steps, ranges and
  rounding, so that the server keeps what the client sent. `make check` compares only the sliders.
- **Size an effect from the output, never in fixed pixels.** The Crop tool draws the whole frame, which the server never
  does, so there the client sizes and places steps 8 to 10 by `geometry.effectRegion`.
- **Take the upright size from the server** (`EditState.upright`). The stored size is the file header's, which does not
  say how the original stands.

## The Edit

One JSON object with every control's value: what `asset_edit.recipe` stores, the client sends and both renderers read.
Keys, ranges and steps are in `EditRecipe.scala` and `recipe.js`.

The **identity** changes no pixel, and an asset is edited when its Edit is not the identity. The Crop tool's settings
(`aspect`, `portrait`, `keepInside`, `cropFitted`) do not count. The server does not check that a crop stays inside the
image's outline: what lies outside is drawn transparent.

**A new key** touches:

1. `EditRecipe`: the field, its slider or check in `parse`, and `toJson`.
2. `recipe.js`: `defaults`, its slider or line in `normalize`, and `SECTIONS`, by which a section's Reset finds it.
3. Identity: a slider must change nothing at 0. Another key joins `isIdentity` there, or, if it changes no pixel,
   `CROP_TOOL_SETTINGS` and the `copy` in `EditRecipe.isIdentity`.
4. Both renderers, and the vectors: the key in every recipe, and entries that use it.

`parse` fills in no default and the DAO reads a stored Edit through it, so an Edit stored without the key can no longer
be read.

## The stored Edit

One row of `asset_edit` per asset, none if never edited, and no history: Undo and Redo live in the browser, and Revert to
original saves the identity.

| Counter | Counts |
|---|---|
| `edit_version` | The saves, from 1. A save names the one it was built on (`base`); a stale one is a 409 |
| `rendered_version` | The `edit_version` whose images are stored. NULL until rendered, and reset by a replaced original, an Object store takeover and a Server restore |
| `asset.edit_rev` (`rev`) | The revision of the edited images, the cache key of their URLs. 0 means none: show the original |
| `last_rev` | The highest revision a render has taken (`takeRev`) |

Every route under `/api/edit/` needs Edit images. Seeing edited images and their original takes only access to the asset.

## Geometry

Everything starts from the **upright original** (turned by its EXIF orientation, or as stored where the metadata cannot
be read). Face boxes are in it too (`geometry.mapBox`). Coordinates, sampling and the edge rule are in the `_doc` of the
vectors (**Parity**).

1. **Turn** clockwise, **then mirror** (`turn`). The result is the **frame**.
2. **Warp** (`Warp`, `createWarp`): Straighten turns the frame about its center and keeps its size.
3. **Crop**, in fractions of the frame. The output is never scaled up (`outputSize`).

A pixel that the warp leaves uncovered is transparent but keeps its color, which the blurs of step 8 read.

## Per-pixel math

Both sides run these steps in this order on sRGB-encoded values in [0, 1], in `EditRenderer.scala` and `tone.js`.
`vectors.json` cites them by number.

1. To linear.
2. White balance.
3. Exposure.
4. To sRGB, not clamped.
5. Tone (`tone`).
6. Curve (`Curve`, `createCurve`): a monotone cubic Hermite (Fritsch–Carlson), flat outside the first and last x, then
   clamped. Secants are dy / max(10⁻⁶, dx) and end tangents are the end secants. An inner tangent is the mean of its two
   secants, or 0 where their product is not above 0. Then, segment by segment in order, both tangents become 0 on a flat
   segment, or are scaled by 3/√(α² + β²) where α² + β² > 9 (α, β: the tangents over the secant).
7. Saturation and vibrance (`saturate`), not clamped.
8. Clarity and Sharpen.
9. Vignette.
10. Grain. Its hash wraps 32-bit products (`Int`, `Math.imul`, `uint`).
11. Clamp and encode.

- Steps 1 to 6 act on each channel alone, so both sides bake them into tables (`tables`, `lookup`).
- Steps 8 and 10 read the luminance of step 7's output, not of the colors as later steps leave them.
- How steps 8 to 11 change a color is written only in `EditRenderer.finished` and the shaders. No vector holds it.

**No color management.** OpenCV ignores the original's ICC profile, so the client decodes and uploads with no color space
conversion too, and a wide-gamut photo pales in its Edit. A conversion goes into both sides or neither. An exported Edit
gets no profile, or it would not look as the app shows it.

## Parity

The geometry and the math are written twice, and the shaders repeat part once more: the warp and its coverage, `lookup`,
`saturate`, `vignetteWeight`, `hash` and `grainNoise`. `altitude/test/resources/edit/vectors.json` holds both sides
equal: through `EditRendererTests` and `EditRecipeTests` (`make test-unit`), and `scripts/test-js/edit.test.mjs`
(`make test-js`).

When either renderer changes:

1. Change both, the shader included, at the same place in the order of steps, and this guide where it states the rule.
2. Write the affected entries again from the Scala functions, which are public for this. No generator is kept: print the
   group as JSON from a throwaway unit test.
3. Work the new formula out by hand in `EditRendererTests` too, or the vectors would repeat an error of the Scala side.
4. Keep `_doc` true, and run both suites.

A new piece of the math is a public function on both sides, with entries of its own.

## The crop's rules

Only the client keeps them: the shapes in `geometry.js`, every change of an Edit in `adjust.js`.

- A change that moves the outline ends in `refit`. A crop never set by hand (`cropFitted`) becomes the largest of the
  lock's ratio, centered. One the user set only shrinks about its center, as much as it must.
- A crop goes into the Edit through `storedCrop`. It makes a whole-frame crop `null`, or the Edit is not the identity
  again, and moves in one that rounding took past the outline, which would show a transparent sliver.
- A turn or flip is of the image as shown, so it carries the crop and Straighten along. With one flip on, a turn steps
  `rotate` the other way, as the mirror comes after the turn.

## Auto-level

`EditRenderer.autoStraightenAngle` is the server's alone, with no twin and no vectors. Its angle replaces the Edit's
Straighten and is not added to it. It has its own slots (`autoStraightenSlots`), and with all taken it is a 503.

## The render queue

The `edit-render` queue and the `preview` queue (Previews made after a Server restore) share a small dispatcher, apart
from the import's.

- **Only what the original itself causes may end as `Unrenderable`** (recorded rendered with `edit_rev` 0, never retried):
  missing from the store, undecodable, or no still image any more. A stored original that cannot be read, or a failed
  store or commit, is retried (`MAX_RETRIES`, then at the next start).
- **A render waits, never blocks**, while an External asset's file is away or changed, or the Library is not Reachable or
  not checked yet: all Libraries share the few render threads. A scan (`enqueueWaiting`), the asset's refresh or the
  Library becoming Reachable queues it again.
- A raw asset's render needs only its Camera picture, not the drive. Where a Server restore left that missing,
  `PreviewService` makes it and then renders.
- `PreviewService` calls `render` outside the queue's one-render-per-asset guard, so `render` must stay safe to run twice
  at once for one asset.
- **Queued work that can run out of memory catches any `Throwable` and completes its future**, as `RenderQueue` does.
  `Future.apply` stays pending on an `OutOfMemoryError`, holding the slot for good, and Pekko stops the JVM on it.
- A test that calls `render` itself lengthens `EditRenderService.debounce` first, or the queue races it.

## An export's render

An Export renders the saved Edit anew from the original at full size (`ExportService.editedFile`), so an effect must look
right there too.

- Its slots (`renderSlots`) are its own, as many as the queue's, so both together can hold twice `renderParallelism`
  originals in memory.
- It copies the original's EXIF (`ExifCopy`). What only the Library holds, such as a shifted date, is written into no
  file.
- An `Unrenderable` Edit has the original exported in its place, and the archive says so. A stored original that cannot
  be read says nothing about the Edit: the photo is left out, never exported without its Edit.

## Edited images and caching

An asset has at most one edited Preview and one Display image. The revision is in their names in the store
(`AssetImage.Edited`) and in their URLs. **Never let a cache keep the bytes of one revision under another.** The content
route answers `preview` and `display` by `v`:

- The asset's `edit_rev`: the image, cached for good.
- Below it: a `no-store` 302 to the current `v`, keeping a signed URL's `exp` and `sig`, which sign the path alone.
- Above it, or 0: a 404 that is not cached, as a later render may put images there.
- None: the original's Preview, and a 400 for `display`.

A Guest is refused the edited images of an asset that Browse does not show, as its original is.
