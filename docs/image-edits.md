# Image edits: the Edit, its two renderers and its edited images

How an asset's Edit is stored, how two renderers draw it alike, and how the server makes and serves the edited images.
The panel, its session, the stage and the tools are **Edit panel** (`docs/ui/detail.md`).

## Do

- **Never write to an original, and never let an Edit change what is measured.** The original's Preview, Image quality,
  the Histogram, the hash, the Scene embeddings, and so Sequences and the duplicate check, stay the original's.
- **Change the geometry or the math on both sides in one change**: `EditRenderer.scala` on the server; `geometry.js`,
  `tone.js` and the shaders of `renderer.js` on the client; this guide; and the vectors (**Parity**). Otherwise the
  picture changes as the server's render takes the canvas's place.
- **Treat a vector that one side misses as a bug of that side.** Never widen a tolerance for it.
- **After a change to a shader, compare the canvas with the Display image in a browser.** No test draws the shaders.
- **Store the edited images before the transaction that has the asset show them, and delete those it showed only after
  the commit** (**Versions of an image**, `docs/import.md`). The other order has a page ask for files that are not
  there.
- **Show the original in Curation**, which judges captures (`Urls.Content.item`). Everywhere else a Preview's URL comes
  from `Urls.Content.preview` or `content-urls.js`, which know the revision.
- **Never use a revision of edited images twice**, and never let a cache keep the bytes of one revision under another
  (**Edited images and caching**).
- **Read, decode and render an original outside any transaction.** On SQLite a write holds the one write connection.
  Then compare the asset's checksum under its lock: an External asset may have become another picture meanwhile.
- **Edit a raw asset from its Camera picture**, which both renderers and Auto-straighten treat as the original. Read it
  through `AssetService.readShown` or `bytesToEdit`, and never decode the raw file itself: a decoder may find only its
  thumbnail.
- **Take an Edit in through `EditRecipe.parse` alone**, and give `recipe.js`'s `normalize` the same steps, ranges and
  rounding, so what the client sends is what the server keeps. `make check` compares the sliders alone.
- **Size a new effect from the output**, never in fixed pixels, or it looks different at each size it is drawn at. On
  the client size it from `geometry.effectRegion` (**The two renderers**).
- **Take the upright size from the server** where an Edit's geometry needs it. The stored size is the file header's, and
  the client cannot tell from it how the original stands.
- **Read an asset's `edit_rev` and its Edit in one snapshot**, as `AssetEditService.editOf` does. A render that commits
  between two reads pairs the new rendered version with the old revision.

## The Edit

One JSON object with every control's value: what `asset_edit.recipe` stores, what the client sends and what both
renderers read. The keys, ranges and steps are in `EditRecipe.scala` and `recipe.js`. What the names do not say:

- `version` is the format's, not the count of saves (**The stored Edit**).
- `rotate` counts clockwise. `flipH` and `flipV` come after it, in the turned frame.
- `crop` is in fractions of the frame (**Geometry**), and `null` is the whole frame.
- `portrait` turns the lock's ratio, which `aspect` has written landscape. `null` follows the frame's orientation.
- `cropFitted` says that the crop was never set by hand, so it re-fits (**The crop's rules**).
- `gamma` is the slider's position, not γ.

**The identity** is an Edit that changes no pixel, and an asset is edited when its Edit is not the identity. The Crop
tool's settings (`aspect`, `portrait`, `keepInside`, `cropFitted`) do not count.

The server refuses a missing key and what is out of shape or range, where `normalize` repairs it. It does not check that
a crop stays inside the image's outline: both renderers draw what lies outside the image as transparent.

**A new key** touches all of these:

1. `EditRecipe`: the field, its slider or its check in `parse`, and `toJson`.
2. `recipe.js`: `defaults`, its slider or its line in `normalize`, and the section in `SECTIONS`, by which a section's
   Reset finds it. A slider changes nothing at 0, which `isIdentity` there takes for granted. A key that is no slider
   joins `isIdentity`, or `CROP_TOOL_SETTINGS` if it changes no pixel, which `EditRecipe.isIdentity` then resets too.
3. Both renderers, at the same place in the order of steps.
4. The vectors: the key in every recipe, and entries that use it.

`parse` fills in no default and the DAO reads a stored Edit through it, so an Edit stored without the key can no longer
be read.

## The stored Edit

The server keeps one Edit per asset, in `asset_edit`, and no history: Undo and Redo live in the browser, and Revert to
original saves the identity. An asset never edited has no row. Three counters must not be confused:

| Counter | Counts |
|---|---|
| `edit_version` (`editVersion`) | The saves, from 1. `rendered_version` is the one whose edited images are stored: NULL before the first render and again once the original is replaced |
| `asset.edit_rev` (`rev`) | The revision of the edited images, the cache key of their URLs. 0 means none: show the original |
| `last_rev` | The highest revision a render has taken (`takeRev`), so the next is above it. A render that came to nothing leaves a gap |

- A save names the edit version it was built on (`base`). One built on another is a 409 that carries the current state,
  which the client adopts. A save equal to the stored Edit writes nothing.
- Every route under `/api/edit/` needs Edit images. Seeing an edited asset, its edited images and its original takes
  nothing beyond access to the asset.
- An External asset whose file was rewritten keeps its Edit, as the geometry is in fractions
  (`AssetEditService.originalReplaced`; **A file that was rewritten**, `docs/external-folders.md`).

## Geometry

Coordinates are continuous pixels: (0, 0) is the top-left corner, y points down, and a pixel's center is at +0.5. Angles
are positive clockwise. Everything starts from the **upright original**: the original turned by its EXIF orientation, as
a browser shows it, or as it is stored where its metadata cannot be read. The boxes of Faces are in it too, and
`geometry.mapBox` takes one through the Edit.

1. **Turn and mirror** (`turn`), in this order. The result is the **frame**, W × H.
2. **Warp** (`Warp`, `createWarp`). Straighten turns the frame about its center and keeps its size.
3. **Crop.** The **edited size** is round(w · W) × round(h · H), each at least 1.

**The output** (`outputSize`) has the edited size, or a shorter long edge where one is asked for. It is never scaled up.
The Display image has a long edge of `Const.Edit.DISPLAY_LONG_EDGE` at most, and the edited Preview is made from the
same render. The Edit panel's canvas is drawn at the device pixels of its box.

**Sampling and the edge rule.** The output pixel in column i and row j shows the frame point
(crop.x · W + (i + 0.5) · crop.w · W / outW, crop.y · H + (j + 0.5) · crop.h · H / outH).

- Its color is the image sampled bilinearly at that point's source, the inverse warp's, with the edge pixels repeated
  beyond the last pixel centers (OpenCV's `BORDER_REPLICATE`, a texture's `CLAMP_TO_EDGE`). So no color mixes with a
  transparent border.
- It is **covered** when the source lies within the frame, edges included. A covered pixel keeps the image's alpha. Any
  other is fully transparent: a hard edge, with no partial coverage. It keeps its color, which the blurs of step 8 read.

## Per-pixel math

The steps run in this order on sRGB-encoded values in [0, 1]. Code and vectors cite them by number. The formulas of
steps 1 to 7 are in the functions named here, of `EditRenderer.scala` and `tone.js`, which the vectors hold equal.

1. **To linear** (`srgbToLinear`).
2. **White balance** (`whiteBalanceGains`). The gains are divided by their luminance, so a neutral gray keeps its own.
3. **Exposure:** × 2^`exposure`.
4. **To sRGB** (`linearToSrgb`), not clamped.
5. **Tone** (`tone`), in this order: black and white points, shadows, highlights, gamma, contrast, clamp.
6. **Curve** (`Curve`, `createCurve`): a monotone cubic Hermite, flat outside the first and last x, then clamped. The
   secants are dy / max(10⁻⁶, dx). The end tangents are the end secants. An inner one is the mean of its two secants, or
   0 where their product is not above 0. Then, segment by segment in order, both tangents become 0 on a flat segment, or
   are scaled by 3/√(α² + β²) where α² + β² > 9, with α and β the tangents over the secant (Fritsch–Carlson).
7. **Saturation and vibrance** (`saturate`), not clamped.

Steps 1 to 6 act on each channel alone, so both sides bake them into a table per channel (`tables`) of 32-bit floats,
read linearly between two entries (`lookup`).

**L** is the luminance of what step 7 gave. Steps 8 and 10 both read it as it was then, not as the steps between have
left the colors. How steps 8 to 11 change a color is written only in `EditRenderer.finished` and the `FINISH` shader,
and no vector holds it:

8. **Clarity and Sharpen** each add a delta of L to all three channels. The blurs are OpenCV's `GaussianBlur` of a float
   image with no size given, the borders mirrored (`BORDER_REFLECT_101`); `gaussianHalfKernel` is that kernel.
   - Clarity: (L − blur) · 1.4 · (`clarity`/100) · (1 − 0.7(2L − 1)²), σ = 0.015 · the output's short side.
   - Sharpen: (L − blur) · 2.2 · (`sharpen`/100), σ = max(0.4, 0.8 · the output's long edge / 3840).
9. **Vignette**, with v = `vignette`/100 and s = `vignetteWeight` at the integer column and row (i, j), with no +0.5.
   Below 0, each channel is multiplied by 1 + v·s. Above 0, it gains (1 − channel) · v · s.
10. **Grain** reads (i, j) too. All three channels gain
    `grainNoise` · 0.22 · (`grain`/100) · `grainScale` · (1 − 0.5 · |2L − 1|).
    - The hash (`hash`) is 32-bit integer arithmetic in which every product wraps: `Int` on the JVM, `Math.imul` in
      JavaScript, `uint` in GLSL.
    - `grainScale` keeps Grain as strong in a small drawing as in the Display image shown at that size. The pattern
      repeats for one output size, not across sizes.
11. **Clamp** each channel and encode it as round(v · 255).

**Colors are read as sRGB whatever the original's ICC profile says.** OpenCV ignores the profile, so the client decodes
and uploads with no color space conversion. A wide-gamut photo (Display P3, Adobe RGB) is therefore less saturated in
its Edit than the browser shows its original. A conversion added to one side breaks the parity, so it goes into both. An
exported Edit has no profile: with the original's it would not look as the app shows it.

## The two renderers

The server draws with OpenCV in floats (`EditRenderer.render`), the client with WebGL2 shaders in passes over textures
(`renderer.js`).

**The effects' region.** The Crop tool draws the whole frame, which the server never does. Steps 8 to 10 then take their
sizes and positions from the crop's place in the output (`geometry.effectRegion`), so the crop looks there as Done draws
it. Only the blurs still mirror at the output's edges and not at the crop's.

**The pictures agree within a tolerance, not to the byte.** These differences are expected:

- The server samples bilinearly a frame it may have shrunk first, by a reduced JPEG decode and `INTER_AREA`. The client
  samples a fitted and mipmapped texture trilinearly.
- A browser decodes 8 bits, where the server reads the 16 of an original that has them.
- The client keeps its colors between the passes in half floats. Where the context cannot draw into them it uses 8 bits,
  which clamps the result of step 7 and quantizes it and the blurs.
- The Display image is a lossy WebP.

## Parity

The geometry and the math are written twice, and the shaders repeat part of `geometry.js` and `tone.js` once more: the
warp and its coverage, `lookup`, `saturate`, `vignetteWeight`, `hash` and `grainNoise`.
`altitude/test/resources/edit/vectors.json` is the contract that both sides are held to: by `EditRendererTests` and
`EditRecipeTests` (`make test-unit`), and by `scripts/test-js/edit.test.mjs` (`make test-js`). Its `_doc` says what each
group holds and its `tolerance` how far a value may stray. Every recipe in it is a whole Edit, as stored.

When either renderer changes:

1. Change both implementations, the shader included, and this guide where it states the formula.
2. Write the affected entries again from the Scala functions, which are public for this. No generator is kept: a
   throwaway unit test that prints the group as JSON in the file's shape will do.
3. Work the new formula out by hand in `EditRendererTests` too. The vectors alone would only repeat an error of the
   Scala side.
4. Keep `_doc` true, and run both suites.

A new piece of the math is a public function on both sides, with entries of its own.

## The crop's rules

The client alone keeps them: `geometry.js` has the shapes, and `adjust.js`, whose header states the rules, has every
change of an Edit.

- **A new change of an Edit is a pure function in `adjust.js`** that ends in `refit` where it moves the outline. A
  fitted crop then becomes the largest of the lock's ratio, centered. One the user set only shrinks, around its own
  center, as much as it must.
- **A crop goes into the Edit through `storedCrop`.** It makes a crop of the whole frame `null`, or the Edit would not
  be the identity again, and moves in one that the rounding took past the outline, which would show a transparent
  sliver.
- **A turn and a flip are of the image as it is shown**, so they carry the crop and Straighten along. With one flip on,
  a turn steps `rotate` the other way, since the mirror comes after the turn.
- A line drawn with the Level tool sets the Straighten that makes it level or plumb, whichever is nearer
  (`levelStraighten`).

## Auto-straighten

`EditRenderer.autoStraightenAngle` is the server's alone, so it has no twin and no vectors. Its answer takes the place
of the Edit's Straighten and is not added to it. It stores nothing. It has slots of its own (`autoStraightenSlots`) so
that it never waits behind the renders, and with all taken it is a 503.

## The render queue

`EditRenderService` renders on the `edit-render` queue, whose small dispatcher is apart from the import's, since a
render decodes a whole original in floats. `PreviewService` has a queue of its own on that dispatcher, for the Previews
that are made after a Server restore. **Whatever changes an Edit or its original calls `enqueue` once it has
committed.** The call is debounced per asset.

A render reads the Edit, takes a revision and stores both images under it with no transaction open. Then, under the
locks of the asset and the Edit, it has the asset show them if the edit version and the asset's checksum are still the
ones it read. Otherwise it deletes them and queues the asset again. What came of a render is an `Outcome`, whose
comments say what each means. Beyond them:

- **An Edit that cannot be rendered** (`Unrenderable`) counts as rendered with `edit_rev` 0, so the asset shows its
  original and no startup tries again. Only what the original itself causes may end so: missing from the store,
  undecodable or no still image any more. A stored original that cannot be read, and a failure to store or to commit,
  are tried again instead, up to `MAX_RETRIES` and then at the next startup (`requeuePendingRenders`).
- **A render waits, and the asset shows what it did**, while an External asset's file is away or is not the one the
  asset was made from, and while the Library is not Reachable or not checked yet, since all Libraries share the few
  render threads. The refresh or a later scan (`enqueueWaiting`) queues the first again. Once a Library is Reachable,
  all of its Edits that are not rendered are queued (**Object stores**, `docs/runtime.md`).
- **The Edit of a raw asset waits only for its Camera picture**, not for the drive. After a Server restore that picture
  can be missing: `PreviewService` makes it again and then renders the Edit.
- **One render of an asset runs at a time in the queue**, as only the latest one's images are kept. `PreviewService`
  also renders the Edit of an asset whose Preview it makes, so that the asset waits for both. Where the two meet, the
  second to finish finds the Edit rendered and deletes its own images.

**A fatal error must still complete the queue's future.** `Future.apply` leaves it pending on an `OutOfMemoryError`,
which takes the slot for good, and Pekko's handler of a fatal error stops the JVM. So `RenderQueue`, which sets up both
queues, catches any `Throwable`. Work of another queue that can run out of memory needs the same.

A test that renders an Edit itself lengthens `EditRenderService.debounce` first, or the queue races it.

### An export's render

An Export renders the last saved Edit anew from the original with the same `EditRenderer.render`, at the full edited
size (`ExportService.editedFile`), as the Display image is a smaller WebP. So an effect has to look right at full size
too.

- It runs on the export's own thread and stores nothing. Its slots (`renderSlots`) are its own, as many as the queue has
  and shared by all exports, so both together can hold twice `renderParallelism` originals in memory.
- If every pixel is opaque, a JPEG stays a JPEG and a raw file becomes one. Anything else is a PNG.
- It has the original's EXIF, corrected for the new picture (`ExifCopy`), or none where that cannot be copied. What only
  the Library holds, such as a shifted date, is written into no file.
- An Edit that cannot be rendered has the original exported in its place, and the archive says so. A stored original
  that cannot be read says nothing about the Edit: the photo is left out, and is never listed as exported without its
  Edit.

## Edited images and caching

An asset has at most one edited Preview and one Display image, and each render replaces both. The revision is in their
names in the store (`AssetImage.Edited`) and in their URLs, so a URL never has another revision's bytes.

The content route (`ContentViewController`, `AssetEditService.editedImage`) answers `preview` and `display` by `v`:

| `v` | Answer |
|---|---|
| None | The original's Preview (**Serving**, `docs/import.md`); a 400 for `display` |
| The asset's `edit_rev` | The stored image, cached for good |
| Below it | A `no-store` 302 to the current `v`, with a signed URL's `exp` and `sig`, which sign the path alone |
| Above it, or 0 | A `no-store` 404, since a later render may have the asset show images there |

- Every read of an asset carries `edit_rev` (`Asset.editRev`), and so does a map cell (`MapCell.editRev`). A new place
  that shows a Preview carries it, with the External asset's `contentKey`.
- A Guest is refused the edited images of an asset that Browse does not show, as they are refused its original.
