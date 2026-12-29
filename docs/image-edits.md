# Image edits

What the code cannot show. Terms are in `CONTEXT.md`. The panel and its session: **Edit panel** (`docs/ui/detail.md`).
Storing a render's images: **Versions of an image** (`docs/import.md`).

## Do

- **Never let an Edit change what is measured.** Image quality, the stored Histogram and hash, the Scene embeddings and
  the unedited Preview stay the original's. Curation shows that Preview, as it judges captures.
- **Call `EditRenderService.enqueue` after the commit of whatever changes an Edit or its original.**
- **Read and render an original outside any transaction**, then compare the asset's checksum under its lock: an External
  asset may have become another picture.
- **Read `edit_rev` and the Edit in one snapshot**, or a render that commits in between pairs the new rendered version
  with the old revision.
- **Read what is edited through `AssetService.readShown` or `bytesToEdit`**: a decoder given a raw file may find only
  its thumbnail.
- **Take the upright size from the server** (`EditState.upright`). The stored size ignores the EXIF orientation.
- **Size an effect from the output, never in fixed pixels**: an Export renders at full size. The Crop tool draws the
  whole frame, so there the client sizes and places steps 8 to 10 by `geometry.effectRegion`.
- **Add no color management to one side alone.** OpenCV ignores ICC profiles, so the client decodes without conversion,
  and an exported Edit gets no profile, or it would not look as the app shows it.

## A new key

- `parse` fills in no default and also reads stored Edits: without a Migration step, those lacking the key become
  unreadable.
- A slider must change nothing at 0. A key that changes no pixel joins `CROP_TOOL_SETTINGS` and the `copy` in
  `EditRecipe.isIdentity`.
- Give `EditRecipe.parse` and `recipe.js`'s `normalize` the same steps, ranges and rounding. `make check` compares only
  the sliders.
- Add it to `SECTIONS`, or its section's Reset misses it, and to every recipe in the vectors.

## Parity

The math is written in `EditRenderer.scala`, in `geometry.js` and `tone.js`, and partly again in the shaders of
`renderer.js`. `altitude/test/resources/edit/vectors.json` holds the first two equal; its `_doc` has the coordinates and
the edge rule. It cites these steps by number: 1 to linear, 2 white balance, 3 exposure, 4 to sRGB, 5 tone, 6 curve, 7
saturation and vibrance, 8 clarity and sharpen, 9 vignette, 10 grain, 11 clamp and encode.

- **Change every copy in one change**, or the picture changes as the server's render replaces the canvas. Never widen a
  tolerance.
- No generator of the vectors is kept: print the affected entries from the Scala functions in a throwaway unit test.
  Work a new formula out by hand in `EditRendererTests` too, or the vectors repeat an error of the Scala side.
- No test covers the shaders, or how steps 8 to 11 change a color. After a change there, compare the canvas with the
  Display image in a browser. Expected differences: resampling, a 16-bit original (the browser decodes 8), 8-bit passes
  where half floats are unavailable, the lossy WebP and, in the Crop tool, blurs mirrored at the output's edges, not the
  crop's.
- A pixel that Straighten leaves uncovered is transparent but keeps its color, which the blurs of step 8 read.

## The crop's rules

Only the client keeps a crop inside the image. End a change that moves the outline in `refit`, and store a crop through
`storedCrop`: a whole-frame crop must become `null`, or the Edit is not the identity again, and rounding can take a crop
past the outline, which shows a transparent sliver.

## The render queue

- **Only what the original itself causes may end as `Unrenderable`**, which is never retried. A failed store or commit,
  or a stored original that cannot be read, must throw, to be retried.
- **A render never blocks on a drive or Library that is away**, as all Libraries share the few render threads. It ends
  as `Waiting`, and whatever brings the files back must queue it again.
- `render` must stay safe to run twice at once for one asset: `PreviewService` calls it outside the queue's guard.
- A test that calls `render` itself lengthens `EditRenderService.debounce` first, or the queue races it.

## An export's render

An `Unrenderable` Edit has the original exported in its place, and the archive says so. A stored original that cannot be
read says nothing about the Edit: leave the photo out, never export it without its Edit.

## Edited images and caching

**Never let a cache keep the bytes of one revision under another.** Build a Preview's URL with `Urls.Content.preview` or
`content-urls.js`; a new place that shows one must carry `editRev` and the content key.
