# Image edits: the Edit, its two renderers and its edited images

**Image edits.** How an asset's Edit is stored, how two renderers draw it alike, and how the server makes and serves the
edited images. Read it before you change the Edit's format, its geometry or its per-pixel math on either side, the
render queue, or the URL of an edited image. The words used here (Edit, Crop tool, Display image, Show original) are in
[CONTEXT.md](../CONTEXT.md). The panel, its session, the stage and the tools are **Edit panel** (`docs/ui/detail.md`).

## Do

- **Never write to an original, and never let an Edit change what is measured.** The original's Preview, Image quality,
  the Histogram, the hash, the Scene embeddings, and so Sequences and the duplicate check, stay the original's.
- **Change the geometry or the math on both sides in one change**: `EditRenderer.scala` on the server; `geometry.js`,
  `tone.js` and the shaders of `renderer.js` on the client; this doc; and the vectors (**Parity**). Otherwise the
  picture changes as the server's render takes the canvas's place.
- **Treat a vector that one side misses as a bug of that side.** Never widen a tolerance for it.
- **After a change to a shader, compare the canvas with the Display image in a browser.** No test draws the shaders: the
  vectors check the functions of `geometry.js` and `tone.js` that the shaders repeat or are fed by.
- **Store the edited images before the transaction that has the asset show them, and delete those it showed only after
  the commit** (**Versions of an image**, `docs/import.md`). The other order has a page ask for files that are not
  there.
- **Show the original in Curation**, which judges captures (`Urls.Content.item`). Everywhere else a Preview's URL comes
  from `Urls.Content.preview` or `content-urls.js`, which know the revision.
- **Never use a revision of edited images twice**, and never let a cache keep the bytes of one revision under another
  (**Edited images and caching**).
- **Read, decode and render an original outside any transaction.** On SQLite a write holds the one write connection.
  Then compare the asset's checksum under its lock: an External asset may have become another picture meanwhile.
- **Take an Edit in through `EditRecipe.parse` alone**, and give `recipe.js`'s `normalize` the same steps and ranges, so
  what the client sends is what the server keeps. No test compares the two lists of sliders.
- **Size a new effect from the output**, never in fixed pixels, or it looks different at each size it is drawn at. On
  the client size it from `geometry.effectRegion` (**The two renderers**).
- **Take the upright size from the server** where an Edit's geometry needs it. The stored size is the file header's, and
  the client cannot tell from it how the original stands.
- **Read an asset's `edit_rev` and its Edit in one snapshot**, as `AssetEditService.editOf` does. A render that commits
  between two reads pairs the new rendered version with the old revision.

## The Edit

One JSON object with every control's value: what `asset_edit.recipe` stores, what the client sends and what both
renderers read. The keys, ranges and steps are in `EditRecipe.scala` and `recipe.js`. What the names do not say:

| Key | Meaning |
|---|---|
| `version` | The format's, 1. Not the count of saves (**The stored Edit**) |
| `rotate`, `flipH`, `flipV` | Clockwise quarter turns, then the mirrors, in the turned frame |
| `straighten` | Degrees, positive clockwise |
| `crop` | `{x, y, w, h}`, fractions of the frame (**Geometry**); `null` is the whole frame |
| `aspect`, `portrait` | The Crop tool's lock, its ratio written landscape, and the lock's orientation; a `null` `portrait` follows the frame's |
| `keepInside`, `cropFitted` | The crop may not reach past the image's outline; it was never set by hand, so it re-fits (**The crop's rules**) |
| `gamma` | The slider's position, not γ |
| `vignette` | Below 0 it darkens the corners |

**The identity** is an Edit that changes no pixel. The Crop tool's four settings (`aspect`, `portrait`, `keepInside`,
`cropFitted`) do not count. An asset is edited when its Edit is not the identity (`isIdentity`, on both sides).

**Refused or repaired.** The server refuses a missing key and what is out of shape or range, with a reason. The client's
`normalize` fills in defaults and brings the rest into range, so what it gives always parses. Both round alike: a half
goes up, a crop is rounded by its four edges and not by its width and height, and curve points are spaced as they come,
before they are rounded.

The server does not check that a crop stays inside the image's outline. Both renderers draw what lies outside the image
as transparent.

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

The server keeps one Edit per asset, in `asset_edit`, and no history. Undo and Redo live in the browser, and Revert to
original saves the identity. An asset never edited has no row, and reads as edit version 0 with the identity. Three
counters must not be confused:

| Counter | Counts |
|---|---|
| `edit_version` (`editVersion`) | The saves, from 1. `rendered_version` is the one whose edited images are stored: NULL before the first render and again once the original is replaced |
| `asset.edit_rev` (`rev`) | The revision of the edited images, the cache key of their URLs. 0 means none: show the original |
| `last_rev` | The highest revision a render has taken (`takeRev`), so the next is above it. A render that came to nothing leaves a gap |

- A save names the edit version it was built on (`base`). One built on another is a 409 that carries the current state,
  which the client adopts. A save equal to the stored Edit writes nothing.
- Only a still image outside the trash (`AssetEditService.whyNotEditable`) whose original is there can be edited. A save
  checks the first two again under its locks.
- A save locks its saver's account, the asset and the Edit, in that order (**Lock order**, `docs/concurrency.md`). A
  first save has no Edit to lock, so the asset's lock is what makes a racing first save wait and then conflict.
- Every route under `/api/edit/` needs Edit images. Seeing an edited asset, its edited images and its original takes
  nothing beyond access to the asset.
- An External asset whose file was rewritten keeps its Edit, as the geometry is in fractions. The refresh works out its
  edited size anew and leaves it to be rendered (`AssetEditService.originalReplaced`; **A file that was rewritten**,
  `docs/external-folders.md`).

## Geometry

Coordinates are continuous pixels: (0, 0) is the top-left corner, y points down, and a pixel's center is at +0.5. Angles
are positive clockwise. Everything starts from the **upright original**, W₀ × H₀: the original turned by its EXIF
orientation, as a browser shows it. The boxes of Faces are in it too (`geometry.mapBox` takes one through the Edit). The
server swaps the stored size for the orientations 5 to 8, and takes metadata it cannot read as upright.

1. **Turn and mirror** (`turn`). A point (x, y) turns to (H₀ − y, x) at 90, (W₀ − x, H₀ − y) at 180 and (y, W₀ − x) at
   270. That is the **frame**, W × H. Then `flipH` mirrors x to W − x, and `flipV` y to H − y.
2. **Warp** (`Warp`, `createWarp`). Straighten turns the frame by θ about its center and keeps its size. Around the
   center c, with s = max(W, H)/2 and u = (p − c)/s, the point goes to R(θ)·u·s + c, where
   R(θ) = [[cos θ, −sin θ], [sin θ, cos θ]]. Sampling reads the inverse, with R(−θ).
3. **Crop.** The **edited size** is round(w · W) × round(h · H), each at least 1.

**The image's outline** (`outline`) is the frame's four corners through the warp, clockwise from the top left, as
fractions of W and H.

**The output** has the edited size or, where `longEdge` is shorter than its long edge, that long edge and
round(short · longEdge / long), at least 1 (`outputSize`). It is never scaled up. The Display image is drawn at 3840 px
at most (`Const.Edit.DISPLAY_LONG_EDGE`), and the edited Preview is made from the same render. The Edit panel's canvas
is drawn at the device pixels of its box.

**Sampling and the edge rule.** The output pixel in column i and row j shows the frame point
(crop.x · W + (i + 0.5) · crop.w · W / outW, crop.y · H + (j + 0.5) · crop.h · H / outH).

- Its color is the image sampled bilinearly at that point's source, the inverse warp's, with the edge pixels repeated
  beyond the last pixel centers (OpenCV's `BORDER_REPLICATE`, a texture's `CLAMP_TO_EDGE`). So no color mixes with a
  transparent border.
- It is **covered** when the source lies within the frame, edges included, as every pixel's does with no warp. A covered
  pixel keeps the image's alpha. Any other is fully transparent: a hard edge, with no partial coverage. It keeps its
  color, which the blurs of step 8 read.

## Per-pixel math

The steps run in this order on sRGB-encoded values v in [0, 1]. Code and vectors cite them by number. Here clamp(v) is v
held in [0, 1], and smoothstep(t) is x²(3 − 2x) of x = clamp(t).

Steps 1 to 6 act on each channel alone, so both sides bake them into a table per channel (`tables`): 4096 entries of
32-bit floats, entry i the steps run on i/4095. A value is read at f = clamp(v) · 4095, linearly between entries ⌊f⌋ and
⌊f⌋ + 1 (`lookup`).

1. **To linear:** v/12.92 at v ≤ 0.04045, else ((v + 0.055)/1.055)^2.4.
2. **White balance** (`whiteBalanceGains`): with t = `temperature`/100 and τ = `tint`/100, the gains are
   ((1 + 0.28t)(1 + 0.08τ), 1 − 0.2τ, (1 − 0.28t)(1 + 0.08τ)), each divided by 0.2126·g_r + 0.7152·g_g + 0.0722·g_b, so
   a neutral gray keeps its luminance.
3. **Exposure:** × 2^`exposure`.
4. **To sRGB:** 12.92·l at l ≤ 0.0031308, else 1.055·l^(1/2.4) − 0.055, not clamped.
5. **Tone** (`tone`), in this order:
   - Black and white points: v ← (v − bp)/(wp − bp), with bp = −0.1 · `blacks`/100 and wp = 1 − 0.15 · `whites`/100.
   - Shadows: v += 0.95 · (`shadows`/100) · x(1 − x)², x = clamp(v).
   - Highlights below 0: v moves toward the shoulder v − u + u/(1 + 1.6u), u = max(0, v − 0.45), by −`highlights`/100.
     Above 0: v += 0.3 · (`highlights`/100) · smoothstep((v − 0.35)/0.65).
   - Gamma: v ← v^(1/γ) for v > 0, with γ = 2^(`gamma`/100).
   - Contrast: with c = `contrast`/100 and x = clamp(v), v ← x + 0.85 · |c| · (S − x), where S is ½ − ½cos(πx) for c > 0
     and acos(1 − 2x)/π for c < 0.
   - Clamp.
6. **Curve** (`Curve`, `createCurve`): a monotone cubic Hermite through the points, flat outside the first and last x,
   then clamped. The secants are dy / max(10⁻⁶, dx). The end tangents are the end secants. An inner one is the mean of
   its two secants, or 0 where their product is not above 0. Then, segment by segment in order, both tangents become 0
   on a flat segment; or, with α and β the tangents over the secant, both are scaled by 3/√(α² + β²) where α² + β² > 9
   (Fritsch–Carlson).
7. **Saturation and vibrance** (`saturate`): Y = 0.2126r + 0.7152g + 0.0722b, C = max − min, vib = `vibrance`/100 and
   k = (1 + `saturation`/100) · (1 + vib · m), where m is 1 − min(1, 1.6C) for vib > 0, else 1. Each channel becomes
   Y + (channel − Y) · k, not clamped.

**L** is the luminance (the weights of step 7) of what step 7 gave. Steps 8 and 10 both read it as it was then, not as
the steps between have left the colors.

8. **Clarity and Sharpen** each add a delta of L to all three channels. The blurs are OpenCV's `GaussianBlur` of a float
   image with no size given, the borders mirrored (`BORDER_REFLECT_101`); `gaussianHalfKernel` is that kernel.
   - Clarity: (L − blur) · 1.4 · (`clarity`/100) · (1 − 0.7(2L − 1)²), σ = 0.015 · the output's short side.
   - Sharpen: (L − blur) · 2.2 · (`sharpen`/100), σ = max(0.4, 0.8 · the output's long edge / 3840).
9. **Vignette** (`vignetteWeight`) reads the integer column and row (i, j), with no +0.5: dx = (i − outW/2)/(outW/2), dy
   likewise, d = √((dx² + dy²)/2), s = smoothstep((d − 0.39375)/0.65625) and v = `vignette`/100. Below 0, each channel
   is multiplied by 1 + v·s. Above 0, it gains (1 − channel) · v · s.
10. **Grain** reads (i, j) too. With c = 1.75 · the output's long edge / 3840, its cell is max(1, c) px. The noise is
    the hash of the cell's four corners, bilinearly between them, minus ½ (`grainNoise`). All three channels gain
    noise · 0.22 · (`grain`/100) · min(1, c) · (1 − 0.5 · |2L − 1|).
    - The hash (`hash`) is 32-bit integer arithmetic in which every product wraps: `Int` on the JVM, `Math.imul` in
      JavaScript, `uint` in GLSL.
    - The factor min(1, c) (`grainScale`) keeps Grain as strong in a small drawing as in the Display image shown at that
      size. The pattern repeats for one output size, not across sizes.
11. **Clamp** each channel and encode it as round(v · 255).

**Colors are read as sRGB whatever the original's ICC profile says.** OpenCV ignores the profile, so the client decodes
and uploads with no color space conversion. A wide-gamut photo (Display P3, Adobe RGB) is therefore less saturated in
its Edit than the browser shows its original. A conversion added to one side breaks the parity, so it goes into both.
An exported Edit is therefore sRGB and has no profile: with the original's it would not look as the app shows it.

## The two renderers

The server draws with OpenCV in floats (`EditRenderer.render`), the client with WebGL2 shaders in passes over textures
(`renderer.js`). The comments of each state its own order of work. What neither says of the other:

**The effects' region.** The Crop tool draws the whole frame, which the server never does. Steps 8 to 10 then take their
sizes and positions from the crop's place in the output (`geometry.effectRegion`), so the crop looks there as Done draws
it. Only the blurs still mirror at the output's edges and not at the crop's.

**What agrees, and how far.** The pictures agree within a tolerance, not to the byte. These differences are expected:

- The server samples bilinearly a frame it may have shrunk first, by a reduced JPEG decode and `INTER_AREA`. The client
  samples a fitted and mipmapped texture trilinearly.
- A browser decodes 8 bits, where the server reads the 16 of an original that has them.
- The client keeps its colors between the passes in half floats. Where the context cannot draw into them it uses 8 bits,
  which clamps the result of step 7 and quantizes it and the blurs.
- The Display image is a lossy WebP.

## Parity

The geometry and the math are written twice, and the shaders repeat part of the client's once more.
`altitude/test/resources/edit/vectors.json` is the contract that both sides are held to: by `EditRendererTests` and
`EditRecipeTests` (`make test-unit`), and by `scripts/test-js/edit.test.mjs` (`make test-js`). Its `_doc` says what each
group holds and its `tolerance` how far a value may stray. Every recipe in it is a whole Edit, as stored.

When either renderer changes:

1. Change both implementations, the shader included, and the formula here.
2. Write the affected entries again from the Scala functions, which are public for this. No generator is kept: a
   throwaway unit test that prints the group as JSON in the file's shape will do.
3. Work the new formula out by hand in `EditRendererTests` too. The vectors alone would only repeat an error of the
   Scala side.
4. Keep `_doc` true, and run both suites.

A new piece of the math is a public function on both sides, with entries of its own.

## The crop's rules

The client alone keeps them: `geometry.js` has the shapes, and `adjust.js`, whose header states the rules, has every
change of an Edit. The server stores whatever crop the rounding leaves.

- A crop stays within the frame and, while `keepInside` is on, with its four corners inside the image's outline
  (`validRect`).
- As the geometry changes, a fitted crop (`cropFitted`) becomes the largest of the lock's ratio, centered. One the user
  set only shrinks, around its own center, as much as it must. So a new change of an Edit is a pure function in
  `adjust.js` that ends in `refit` where it moves the outline.
- A crop goes into the Edit through `storedCrop`. It makes one of the whole frame `null`, or the Edit would not be the
  identity again, and moves in one that the rounding took past the outline, which would show a transparent sliver.
- A turn and a flip are of the image as it is shown, so they carry the crop and Straighten along. With one flip on, a
  turn steps `rotate` the other way, since the mirror comes after the turn.
- A line drawn with the Level tool sets the Straighten that makes it level or plumb, whichever is nearer
  (`levelStraighten`).

## Auto-straighten

`EditRenderer.autoStraightenAngle` finds the Straighten that levels the image's lines, as the Edit turns and mirrors it.
It is the server's alone, so it has no twin and no vectors. Its answer takes the place of the Edit's Straighten and is
not added to it. It is nothing, rather than a guess, where no lines agree, as in a portrait. It stores nothing, and
never waits behind the renders: it has slots of its own (`autoStraightenSlots`), and with all taken it is a 503.

## The render queue

`EditRenderService` renders on the `edit-render` queue, with a small dispatcher apart from the import's, since a render
decodes a whole original in floats. The Previews that are made after a Server restore (`PreviewService`) have a queue of
their own on that dispatcher. Whatever changes an Edit or its original calls `enqueue` once it has committed. The call
is debounced per asset, so a run of saves renders once, at the last edit version.

A render reads the Edit, takes a revision and stores both images under it with no transaction open. Then, under the
locks of the asset and the Edit, it has the asset show them if the edit version and the asset's checksum are still the
ones it read. Otherwise it deletes them and queues the asset again. The comments of `render`, `storeImages`, `record`
and `Outcome` have the rest. What it means elsewhere:

- `edit_rev` is 0, and the asset shows its original, for the identity and for an Edit that cannot be rendered: its
  original is missing from the store, undecodable or no still image any more. The edit version counts as rendered, so no
  startup tries it again. The next save or refresh does. The WARN line says why, with the failure's stack trace where there
  is one, and the Edit panel that waited for the render says the photo shows its original (`docs/ui/detail.md`).
- An External asset whose file is away, or is not the one the asset was made from, waits and shows what it did. The
  refresh queues it again, or the scan that finds the file as it was (`enqueueWaiting`).
- **A render in a Library that is not Reachable waits**, whatever the reason, and asks nothing of the Object store. So
  does one of a Library that is not checked yet, as at a start: renders share their few threads over all Libraries. The
  asset shows what it did. No list of these is kept: once the Library is Reachable, all of its Edits that are not
  rendered are queued, as at a start (**Object stores**, `docs/runtime.md`). A render that is cut off by an outage
  fails, and its retry finds the Library Unreachable and waits. The images it had stored are never shown. Where they
  cannot be deleted they stay until the asset is purged.
- A render that cannot read the stored original, or that fails to store or to commit, is tried again after a delay that
  doubles, and after `MAX_RETRIES` at the next startup, or once its Library is Reachable again after an outage. It never
  counts as an Edit that cannot be rendered. Startup queues every Edit whose edit version is not rendered
  (`requeuePendingRenders`), so a stop drops what is queued and waits only for the renders under way.
- The queue runs one render of an asset at a time, as only the latest one's images are kept. After a Server restore
  `PreviewService` also renders the Edit of an asset whose Preview it makes, so that the asset waits for both. Where the
  two meet, the second to finish finds the Edit rendered and deletes its own images.

**A fatal error must still complete the queue's future.** `Future.apply` leaves it pending on an `OutOfMemoryError`,
which takes the slot for good, and Pekko's handler of a fatal error stops the JVM. So `RenderQueue`, which sets up
both queues, catches any `Throwable`. Work of another queue that can run out of memory needs the same.

A test that renders an Edit itself lengthens `EditRenderService.debounce` first, or the queue races it.

### An export's render

An Export renders the last saved Edit anew from the original, at the full edited size (`ExportService.editedFile`), as
the Display image is a smaller WebP. It is the same `EditRenderer.render`, so every rule of the geometry and the math
holds for it, and an effect has to look right at full size too.

- It runs on the export's own thread, not on the queue, and stores nothing. Its slots are its own (`renderSlots`), as
  many as the queue has and shared by all exports, so both together can hold twice `renderParallelism` originals in
  memory. An export with no free slot waits.
- A JPEG stays a JPEG while every pixel is opaque. Anything else is a PNG, as is a JPEG whose Edit leaves transparent
  areas.
- It has the original's EXIF, corrected for the new picture (`ExifCopy`), or none where that cannot be copied. What only
  the Library holds, such as a shifted date, is written into no file.
- An Edit that cannot be rendered has the original exported in its place, and the archive says so. A stored original that
  cannot be read says nothing about the Edit: the photo is left out, and is never listed as exported without its Edit.

## Edited images and caching

An asset shows at most one edited Preview, in the grid and on the map, and one Display image, in Asset detail. Each
render replaces both. The revision is in their names in the store (`AssetImage.Edited`) and in their URLs, so a URL
never has another revision's bytes.

The content route (`ContentViewController`, `AssetEditService.editedImage`) answers `preview` and `display` by `v`:

| `v` | Answer |
|---|---|
| None | The original's Preview (**Serving**, `docs/import.md`); a 400 for `display` |
| The asset's `edit_rev` | The stored image, cached for good |
| Below it | A `no-store` 302 to the current `v`, with a signed URL's `exp` and `sig`, which sign the path alone |
| Above it, or 0 | A `no-store` 404, since a later render may have the asset show images there |

- A request that read the asset's `edit_rev` just before a render replaced the images finds no file. It looks at the
  asset once more, and is answered the redirect to the revision there is by then.
- Every read of an asset carries `edit_rev` (`Asset.editRev`), and so does a map cell (`MapCell.editRev`), so a page of
  results needs no further query for it. A new place that shows a Preview carries it, with the External asset's
  `contentKey`.
- A Guest is refused the edited images of an asset that Browse does not show, as they are refused its original.
