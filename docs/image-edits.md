# Image edits

What the code cannot show. Terms are in `CONTEXT.md`. The panel and its session: **Edit panel** (`docs/ui/detail.md`).
What becomes of a render: **Versions of a stored asset** (`docs/import.md`).

## Do

- **Read what is edited through `AssetService.readShown`**: a decoder given a raw file may find only its thumbnail.
- **Take the upright size from the server** (`Asset.uprightSize`). The stored size ignores the EXIF orientation.
- **Size an effect from the output, never in fixed pixels**: Done renders at full size. The Crop tool draws the whole
  frame, so there the client sizes and places steps 8 to 10 by `geometry.effectRegion`.
- **Add no color management to one side alone.** OpenCV ignores ICC profiles, so the client decodes without conversion,
  and a rendered version gets no profile, or it would not look as the canvas did.
- **Read and render an original only in a slot** (`EditFileService`): a few huge photos decoded at once would use up the
  memory.

## A new key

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

- **Change every copy in one change**, or the picture changes as the new version replaces the canvas. Never widen a
  tolerance.
- No generator of the vectors is kept: print the affected entries from the Scala functions in a throwaway unit test.
  Work a new formula out by hand in `EditRendererTests` too, or the vectors repeat an error of the Scala side.
- No test covers the shaders, or how steps 8 to 11 change a color. After a change there, compare the canvas with the
  version that Done makes, in a browser. Expected differences: resampling, a 16-bit original (the browser decodes 8),
  8-bit passes where half floats are unavailable, the lossy JPEG and, in the Crop tool, blurs mirrored at the output's
  edges, not the crop's.
- A pixel that Straighten leaves uncovered is transparent but keeps its color, which the blurs of step 8 read.

## The crop's rules

Only the client keeps a crop inside the image. End a change that moves the outline in `refit`, and store a crop through
`storedCrop`: a whole-frame crop must become `null`, or the Edit is not the identity again, and rounding can take a crop
past the outline, which shows a transparent sliver.
