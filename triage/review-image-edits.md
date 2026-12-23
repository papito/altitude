# In-place image editing

Reviewed at commit `30cc7aad`. File references are paths from the repo root with line numbers as of that commit.

## Executive summary

The feature is in good health. I found no data-loss or security defect and nothing that breaks a normal journey. The
server side (the Edit's validation, the save's optimistic concurrency, the render queue, the revisioned URLs, restart
recovery) is careful and well tested, and it behaved as documented in every check I ran: 56 existing tests pass, an
end-to-end HTTP run against a scratch instance matched `docs/image-edits.md` point for point, and a stop and a `kill -9`
during the render window were both recovered at the next start.

The two renderers agree. No test draws the shaders, so I drew them: in headless Chromium (SwiftShader, and Apple's GPU
through ANGLE Metal) the WebGL canvas matches the server's OpenCV render to within 1 level per channel on average
(worst pixel 8) over nine recipes covering every step, including an EXIF-turned original, when both sample 1:1.

What I would fix, all Medium or lower:

- **A failed save throws away everything held** (IE-1): every pending change and Undo, on any failed `PUT`. A server
  restart signs every session out, so a Done after a deploy loses the editing session. Documented behavior, but the
  cost to the user is high and the fix is small.
- **The canvas is aliased for any photo larger than its box** (IE-2). `createImageBitmap(..., resizeQuality: "high")`
  does not prefilter a downscale in Chromium, so the live preview is visibly crisper and noisier than the Display image
  that replaces it. One word (`"medium"`) brings the canvas to within 0.6 to 0.9 levels of the server.
- **A render failure of any kind is recorded as permanent** (IE-3): the previous edited images are deleted, the asset
  shows its original, and neither a restart nor saving the same Edit again retries it.
- **Clarity makes every redraw cost grow with the cube of the canvas size** (IE-4): 92 ms a frame at 3840 × 2560 on an
  Apple M5 Pro against 5 ms without it.

The largest structural risk is the untested frontend: about 3,700 lines of coordinator, stage, renderer and Crop tool
code have no automated test. They read as careful, and the few journeys I drove in a browser worked.

## Architecture overview

**The Edit.** One JSON object per asset with every control's value (`models/EditRecipe.scala`, `js/edit/recipe.js`).
`EditRecipe.parse` is the only way in on the server: it refuses unknown and missing keys, rounds to each control's
step, and checks ranges. The client's `normalize` repairs instead of refusing and rounds the same way. Geometry is in
fractions of the upright original, so an Edit survives a rewritten External file.

**Storage and versions.** `asset_edit` holds the one current Edit, with three counters: `edit_version` (saves),
`rendered_version` (the save whose images are stored) and `last_rev` (highest revision ever used). `asset.edit_rev` is
the revision in the URLs of the edited images; 0 means "show the original". There is no history on the server; Undo and
Redo live in the browser session.

**Save** (`AssetEditService.save`). Reads the upright size outside any transaction, then locks account, asset, Edit in
that order, compares `base` with the stored version (409 with the current state otherwise), writes, and queues a render
after the commit. A save equal to the stored Edit writes nothing.

**Render** (`EditRenderService`). `enqueue` debounces per asset (1.5 s), so a run of saves renders once. A render reads
the Edit, decodes and renders outside any transaction (`EditRenderer`, OpenCV in floats), stages both images as temp
files, then under the asset and Edit locks publishes them by rename and commits `edit_rev = last_rev + 1`, but only if
the edit version and the asset's checksum are still those it read. Otherwise it discards and re-queues. Failures to
store or commit retry with a doubling delay (5 times); unrendered Edits are queued again at startup. An External
original that is away leaves the render waiting for a scan.

**Serving** (`ContentViewController`). `preview?v=` and `display?v=` answer the current revision `immutable`, an older
one with a `no-store` 302 to the current, a future one with 404. The unversioned Preview stays the original's.

**Nothing else is derived from the edited pixels, by design.** Faces, Image quality, the Histogram, hashes, Scene and
Describe embeddings, Sequences and the duplicate check stay the original's (`docs/image-edits.md` **Do**). Face boxes
are mapped through the Edit's geometry on the client (`geometry.mapBox`). So editing triggers nothing in face detection
or search, and there is no trigger to be unreliable. The only cross-feature write is `asset.edit_rev`, which stamps
`updated_at` (the Date Updated sort).

**The client.** `edit-session.js` (DOM-free) holds the Edit shown, the Edit saved, Undo/Redo and a serial write queue.
`edit-panel.js` coordinates sessions, the leave guard, the render follow-up (`render-status.js` polls `/status` every
second, for 60 s) and the Alpine component. `edit-stage.js` picks what fills the stage: the original `<img>`, the
Display image, or the WebGL canvas (`renderer.js`) drawn from the full original, which every viewer gets while a render
is pending. `adjust.js` and `geometry.js` hold the crop's rules; the server stores whatever crop it is sent.

**Where the complexity lies.**

- The math exists three times (Scala, `tone.js`/`geometry.js`, GLSL). The first two are held together by
  `vectors.json`; the shaders by convention only.
- Three sources of Edit state reach the page in any order (Asset detail's read, the session's answers, the render
  poll); `isNewerEditState` arbitrates.
- The file store and the database are kept consistent by ordering (publish before commit, delete after commit), not by
  a transaction.

## Bugs and correctness concerns

### IE-1. A failed save discards every held change and the Undo history

- **Severity:** Medium. **Confidence:** High. **Confirmed by running the app** (headless Chromium) and by a Node
  script.
- **Where:** `altitude/static/js/edit/edit-session.js:214-243` (`recover`), `:159-170`;
  `altitude/static/js/edit/edit-panel.js:545-554`; `altitude/static/js/http/client.js:12-23`;
  `docs/ui/detail.md:205-206` documents it.
- **Problem:** When a save fails for any reason other than a 409, `recover` empties the queue, clears Undo and Redo,
  reads the Edit again and shows the server's, dropping the Edit the user built. If the read fails too, it shows the
  last state the server answered. The user sees "Could not save the Edit" and the photo as it was before the session.
  Nothing lets them retry.
- **Failure scenarios:**
  1. A network blip or a proxy timeout as Done is pressed.
  2. A server restart. The session key is made anew per process (`docs/requests-and-access.md:252-253`), so every
     session is signed out. I checked: a `PUT` with the token from before a restart answers 401. The interceptor then
     sends the page to the login. A user who spent ten minutes on a photo across a deploy loses all of it on Done.
  3. A token that reached its 7 days with the page open.
  4. The asset was recycled meanwhile, or an External drive was unplugged: the server answers 400 with the reason, and
     the client shows neither the reason (IE-7) nor the Edit.
- **Reproduction (browser).** Scratch instance on SQLite, Asset detail of an imported 20 MP JPEG, Edit panel open.
  Exposure, Contrast and Exposure again were set through their sliders (`input` and `change` events), then the browser
  was taken offline (`Network.emulateNetworkConditions`) and Done clicked. State read from the page:

  ```
  three changes held:
    {"exposure":"0.8","contrast":"30","bar":"Cancel Esc 3 edits pending Done Enter","undo":true}
  offline, then Done:
    {"exposure":"0","contrast":"0","bar":"hidden","status":"Could not save","undo":false,
     "snackbar":"Could not save the Edit"}
  back online: unchanged
  ```

- **Reproduction (Node, no browser).** Saved as a `.mjs` beside nothing else and run with `node`:

  ```js
  const root = "<repo>/altitude/static/js/edit/"
  const { createEditSession } = await import(root + "edit-session.js")
  const { defaults } = await import(root + "recipe.js")
  const v1 = { ...defaults(), exposure: 1 }
  const session = createEditSession({
      assetId: "a",
      initial: { editVersion: 1, recipe: v1 },
      api: {
          load: () => Promise.resolve({ editVersion: 1, recipe: v1 }),
          save: () => Promise.reject(new Error("Network Error")),
      },
  })
  session.commit({ ...v1, contrast: 10 })
  session.commit({ ...v1, contrast: 10, saturation: 30 })
  session.commit({ ...v1, contrast: 10, saturation: 30,
      crop: { x: 0.2, y: 0.2, w: 0.5, h: 0.5 }, cropFitted: false, aspect: "free" })
  session.done()
  await session.settled()
  const s = session.snapshot()
  console.log(s.status, s.pending, s.canUndo, s.recipe.contrast, s.recipe.saturation, s.recipe.crop)
  // failed false false 0 0 null
  ```

- **Impact:** Lost work in a tool whose stated goal is "a change not saved yet is never lost silently"
  (`plans/done/image-editing.md:17`). It is not silent, but it is lost.
- **Recommendation:** On a failed save keep `recipe`, `past` and `future`; set `saved` to what the server has so the
  changes stay pending; show the failure; let Done send it again. Keep the reload, and if it shows another edit version
  than the save's base, take the conflict path. For the 401 case, put the held Edit in `sessionStorage` keyed by asset
  and edit version before the page leaves for the login, and offer it back on return. Update `detail.md` and the two
  session tests that assert the drop (`scripts/test-js/edit-session.test.mjs:313`, `:347`).
- **Effort:** S for keeping the Edit; M with the restore after a login.

### IE-2. The Edit panel's canvas is aliased for any original larger than its box

- **Severity:** Medium (the preview differs visibly from the result in normal use; no data is affected).
  **Confidence:** High for Chromium. **Confirmed by running the app** and by a standalone harness. Not checked in
  Firefox or Safari, which may ignore the option.
- **Where:** `altitude/static/js/edit/renderer.js:490-496` (`setSource`), called from
  `altitude/static/js/edit/edit-stage.js:540-548`.
- **Problem:** The renderer fits the decoded original to the canvas with
  `createImageBitmap(image, { resizeWidth, resizeHeight, resizeQuality: "high", ... })`. In Chromium 160 `"high"` does
  not prefilter a downscale: its result is almost the same as `"low"` (plain bilinear) and far from an area average.
  The shader then samples that texture 1:1, so the mipmaps never help. Every photo larger than the stage's device
  pixels (any modern camera or phone on any screen) is drawn too crisp, with jagged edges and noise that shimmers as
  sliders move. The server's render is properly filtered, so the picture changes as the Display image takes the
  canvas's place, which is what the guide's **Do** list is written to prevent.
- **Evidence 1, against an exact area average** (identity, 5184 × 3456 JPEG, mean absolute difference in 8-bit levels,
  share of pixels off by more than 24, and neighbor-to-neighbor detail relative to the reference):

  | Source prepared by | to 1024 × 683 | to 1600 × 1067 |
  |---|---|---|
  | shipped (`"high"`) | 8.41, 12.5 %, detail 1.5× | 5.09, 5.0 %, detail 1.4× |
  | `"low"` | 7.50, 10.5 % | 4.15, 2.9 % |
  | `"medium"` | 3.28, 1.3 %, detail 0.9× | 1.62, 0.1 %, detail 1.0× |
  | no pre-resize, shader mipmaps | 4.39, 3.2 %, detail 0.75× | 3.81, 2.4 %, detail 0.75× |
  | the server's render | 3.22, 1.2 % | 1.80, 0.2 % |

- **Evidence 2, canvas against the server's render of the same Edit** (same photo, long edge 1024, mean absolute
  difference and share of pixels off by more than 24):

  | Edit | shipped | with `"medium"` |
  |---|---|---|
  | tone (exposure, contrast, curve, white balance, ...) | 8.60, 13.0 % | 0.59, 0 % |
  | Sharpen 150 | 13.45, 22.2 % | 0.85, 0 % |
  | Clarity 80 | 13.66, 21.4 % | 0.73, 0 % |
  | Vignette −80 | 7.82, 10.8 % | 0.65, 0 % |
  | Grain 100 | 9.84, 15.7 % | 0.77, 0 % |
  | rotate 90, flip, straighten 7.3, crop | 2.67, 1.8 % | 2.66, 1.9 % |

  The last row samples off the pixel grid on both sides, so it shows the expected sampler difference only.
- **Evidence 3, the real app** (scratch instance, viewport 1600 × 1000 at device pixel ratio 2, canvas 2278 × 1519):
  the canvas read while a change was held, against the Display image the stage shows after Done, drawn at the same
  size. Exposure +0.3: 4.74 levels, 4.7 % of pixels off by more than 24, detail 12.9 against 9.4. With Sharpen 100:
  6.01, 8.8 %, detail 18.4 against 13.8. A photo with a soft background: 2.13, 0.7 %. Mean bias was under 0.5 level in
  all three, so the tone agrees and only the detail differs.
- **Reproduction.** Server image, as a throwaway test in `altitude/test/src/altitude/core/unit/EditRendererTests.scala`
  (`env -u JAVA_HOME make test-focused-unit`):

  ```scala
  test("PROBE: the server's render of a large photo", Focused) {
    val out = java.nio.file.Path.of("<scratch>/parity")
    Files.createDirectories(out)
    val bytes = Files.readAllBytes(java.nio.file.Path.of(
      System.getProperty("user.home"), ".cache/altitude/doc-images/images/vintage-cars/01-red-1957-chevrolet.jpg"))
    Files.write(out.resolve("car.jpg"), bytes)
    val mat = EditRenderer.render(bytes, identity.copy(sharpen = 150), Some(1024))
    Files.write(out.resolve("car-sharpen.png"), ImageUtil.encodePng(mat))
    mat.release()
  }
  ```

  Page, served from one origin together with `altitude/static/js/edit/` as `/edit/` and the folder above as `/parity/`,
  opened in Chromium; `run("high")` is the shipped path and `run("medium")` the proposed one:

  ```js
  import { createRenderer, decodeUpright } from "/edit/renderer.js"
  import { normalize, defaults } from "/edit/recipe.js"
  import { outputSize } from "/edit/geometry.js"
  const shipped = window.createImageBitmap
  window.run = async (quality) => {
      window.createImageBitmap = (source, options) =>
          shipped(source, options?.resizeQuality ? { ...options, resizeQuality: quality } : options)
      const bitmap = await decodeUpright(await (await fetch("/parity/car.jpg")).blob())
      const out = outputSize(bitmap.width, bitmap.height, 1024)
      const canvas = document.createElement("canvas")
      const renderer = createRenderer(canvas)
      await renderer.setSource(bitmap, { longEdge: 1024 })
      renderer.render(normalize({ ...defaults(), sharpen: 150 }), out)
      const gl = canvas.getContext("webgl2")
      const mine = new Uint8Array(out.width * out.height * 4)
      gl.readPixels(0, 0, out.width, out.height, gl.RGBA, gl.UNSIGNED_BYTE, mine)   // rows bottom up
      const png = await createImageBitmap(await (await fetch("/parity/car-sharpen.png")).blob())
      const flat = new OffscreenCanvas(out.width, out.height).getContext("2d")
      flat.drawImage(png, 0, 0)
      const theirs = flat.getImageData(0, 0, out.width, out.height).data
      let sum = 0
      for (let y = 0; y < out.height; y++) for (let x = 0; x < out.width; x++) for (let c = 0; c < 3; c++)
          sum += Math.abs(mine[((out.height - 1 - y) * out.width + x) * 4 + c] - theirs[(y * out.width + x) * 4 + c])
      return sum / (out.width * out.height * 3)
  }
  ```

  Observed, run as written (Chromium 160 headless shell, SwiftShader): `run("high")` 13.45, `run("medium")` 0.85.
- **Impact:** The live preview misrepresents sharpness and noise, most where the user is judging them (Sharpen,
  Clarity, Grain). The Histogram and Clipping read from the same canvas inherit it.
- **Recommendation:** `resizeQuality: "medium"` at `renderer.js:493`. Then check Firefox and Safari; where the option
  is ignored, halve the bitmap in steps or drop the pre-resize and let the trilinear sampler work (softer, as the table
  shows). Record the outcome in **The two renderers** of `docs/image-edits.md`.
- **Effort:** S.

### IE-3. Any render failure is recorded as permanent, deletes the previous edited images and is never retried

- **Severity:** Medium (edge case; the Edit itself is kept). **Confidence:** High for the behavior, Medium for how
  often a transient failure occurs. **Confirmed by test** for the path; the triggers are **Plausible, not verified**.
- **Where:** `altitude/src/altitude/core/service/EditRenderService.scala:321-324` (any `NonFatal` from the render
  becomes `Made.Failed`), `:361-370` (`originalFor`), `:404-413` (`edit_rev` 0 and the delete);
  `altitude/src/altitude/core/service/AssetService.scala:53-60` (an original that cannot be opened reads as none);
  `altitude/src/altitude/core/service/AssetEditService.scala:105-107` (the same Edit saved again writes nothing).
- **Problem:** The outcome `Unrenderable` is meant for an original that is undecodable or gone for good. It is reached
  by every non-fatal exception of the read and the render: an `IOException` opening a store original (a volume that is
  briefly unmounted, a permission or "too many open files" error), OpenCV's allocation failure (a `CvException`, which
  is not fatal, where two large renders and an import decode at once), a failed WebP encode. The Edit is then marked
  rendered with revision 0, the images of the previous render are deleted, and the asset shows its original in the
  grid. The retry-with-backoff that exists for a failed commit is not used. The startup requeue skips it, since its
  version counts as rendered. Saving the same Edit again is a no-op, so the user's only way to get a render is to
  change the Edit.
- **Reproduction.** In `altitude/test/src/altitude/core/integration/EditRenderServiceTests.scala`
  (`env -u JAVA_HOME make test-focused-sqlite`):

  ```scala
  test("PROBE B: an original unreadable for a moment", Focused) {
    withDebounce {
      val assetId = testContext.persistAsset().persistedId
      edits.save(assetId, 0, brighter, testContext.user)
      println(s"PROBE B first: ${renders.render(assetId)} images=${editedImages(assetId)}")
      edits.save(assetId, 1, warmer, testContext.user)

      val file = testApp.service.fileStore.assetFile(assetId)
      val aside = file.resolveSibling(file.getFileName.toString + ".aside")
      Files.move(file, aside)
      println(s"PROBE B while away: ${renders.render(assetId)}")
      Files.move(aside, file)

      println(s"PROBE B after: state=${edits.status(assetId)} editRev=${testApp.service.asset.getById(assetId).editRev} " +
        s"images=${editedImages(assetId)}")
      println(s"PROBE B pending at startup: ${testApp.txManager.asReadOnly(testApp.DAO.assetEdit.pendingRenders()).contains(assetId)}")
      val again = edits.save(assetId, 2, warmer, testContext.user)
      println(s"PROBE B same save again: version=${again.editVersion} rendered=${again.renderedVersion} rev=${again.rev}")
      println(s"PROBE B render again: ${renders.render(assetId)}")
    }
  }
  ```

  Observed:

  ```
  PROBE B first: Rendered(1,1) images=Set(preview, display)
  PROBE B while away: Unrenderable(2)
  PROBE B after: state=EditState(2,...,Some(2),0,true,...) editRev=0 images=Set()
  PROBE B pending at startup: false
  PROBE B same save again: version=2 rendered=Some(2) rev=0
  PROBE B render again: UpToDate
  ```

- **Impact:** After a passing storage or memory problem, edited assets silently show their originals in the grid and on
  the map until somebody changes each Edit. Asset detail still draws the Edit on the canvas, for every viewer, from the
  full original. Only a user whose session was waiting for that render is told.
- **Recommendation:** Reserve `Unrenderable` for what cannot change: `ImageException` (no decoder, unsupported depth or
  channels) and "no still image any more". Let everything else propagate to `renderOrLog`, which already retries and
  then leaves the version unrendered for the next start. Do not reset `edit_rev` or delete images on that path. Give a
  same-Edit save a way to retry: when the stored Edit is edited, rendered and at revision 0, clear `rendered_version`
  and enqueue.
- **Effort:** S to M.

### IE-4. With Clarity on, every redraw of the canvas costs two blur passes of 130 to 310 taps

- **Severity:** Medium (degraded interaction on large canvases; nothing wrong is drawn). **Confidence:** Medium.
  **Confirmed by running** (timed on one GPU); slower GPUs are extrapolated, not measured.
- **Where:** `altitude/static/js/edit/renderer.js:133-149` (the `BLUR` loop, three `texelFetch` per tap, two of them
  kernel weights that are the same for every pixel), `:642-669`; `altitude/static/js/edit/tone.js` `claritySigma`.
- **Problem:** Clarity's sigma is 1.5 % of the output's short side, so its kernel has about `0.12 × short side` taps.
  The cost per frame grows with the canvas's area times its side. Every redraw runs every pass, so once Clarity is not
  0, dragging any slider pays for it.
- **Measurement** (the shipped renderer in headless Chromium, ANGLE Metal on an Apple M5 Pro, one draw forced to finish
  with `readPixels`, mean of 4):

  | Canvas | no blur | Sharpen | Clarity |
  |---|---|---|---|
  | 1600 × 1067 | 2 ms | 4 ms | 8 ms |
  | 2560 × 1707 | 3 ms | 7 ms | 29 ms |
  | 3840 × 2560 | 5 ms | 5 ms | 92 ms |

  A 16-inch laptop at fullscreen gives a canvas near the middle row; a 5K display the last. An integrated GPU several
  times slower would turn the middle row into single-digit frames per second.
- **Reproduction.** In the page of IE-2:

  ```js
  window.time = async (longEdge) => {
      const bitmap = await decodeUpright(await (await fetch("/parity/car.jpg")).blob())
      const out = outputSize(bitmap.width, bitmap.height, longEdge)
      const canvas = document.createElement("canvas")
      const renderer = createRenderer(canvas)
      await renderer.setSource(bitmap, { longEdge })
      const gl = canvas.getContext("webgl2")
      const one = new Uint8Array(4)
      const started = performance.now()
      for (let i = 0; i < 4; i++) {
          renderer.render(normalize({ ...defaults(), clarity: 50, contrast: i + 1 }), out)
          gl.readPixels(0, 0, 1, 1, gl.RGBA, gl.UNSIGNED_BYTE, one)
      }
      return (performance.now() - started) / 4
  }
  ```

  Run as written on the same GPU, with the first draw cold: 36 ms at 2560 × 1707 and 101 ms at 3840 × 2560.
- **Recommendation:** Blur Clarity's L at a quarter of the size with a quarter of the sigma and sample it bilinearly
  (about 64 times less work, and invisible at a sigma of 15 px or more), or at least halve the taps with paired linear
  samples and pass the weights without a fetch per pixel. Keep the vectors' kernel test for Sharpen, whose kernel is
  small. If the server keeps its exact blur, state the tolerance in `vectors.json`.
- **Effort:** M.

### IE-5. A read that finds a newer Edit while changes are held rebases them silently

- **Severity:** Low. **Confidence:** High. **Confirmed by a Node script**; the behavior is asserted by an existing test
  (`scripts/test-js/edit-session.test.mjs:390`), so it is a design decision that I think is wrong.
- **Where:** `altitude/static/js/edit/edit-session.js:197-208` (`adopt` takes the new edit version and keeps the Edit
  shown), `:186-191`; reads come from `altitude/static/js/edit/edit-panel.js:506-509` (the panel opens) and `:1135-1139`
  (`pageshow` from the back/forward cache).
- **Problem:** The 409 protects only a save whose base no read has refreshed. When a read answers with a later edit
  version while a change is held, the session keeps showing the held Edit, adopts the new version as its base, and Done
  then overwrites the other save with no conflict notice.
- **Scenario:** Asset detail has been open on a photo for a while with the panel closed. A colleague saves a crop. The
  user presses `e` and grabs a slider before the read answers (a slow link makes the window seconds wide), then Done.
  The colleague's crop is gone and nobody is told. The same happens to held changes on a page restored by Back.
- **Reproduction:**

  ```js
  const root = "<repo>/altitude/static/js/edit/"
  const { createEditSession } = await import(root + "edit-session.js")
  const { defaults } = await import(root + "recipe.js")
  const v3 = { ...defaults(), exposure: 1 }
  const v4 = { ...v3, contrast: 50, crop: { x: 0.1, y: 0.1, w: 0.5, h: 0.5 }, cropFitted: false, aspect: "free" }
  let resolveLoad
  const saves = []
  const session = createEditSession({
      assetId: "a",
      initial: { editVersion: 3, recipe: v3 },
      api: {
          load: () => new Promise((resolve) => (resolveLoad = resolve)),
          save: (body) => { saves.push(body); return Promise.resolve({ editVersion: body.base + 1, recipe: body.recipe }) },
      },
      onConflict: () => console.log("conflict"),
  })
  session.load()
  session.commit({ ...v3, saturation: 20 })
  resolveLoad({ editVersion: 4, recipe: v4 })
  await new Promise((r) => setTimeout(r, 10))
  session.done()
  await session.settled()
  console.log(saves[0].base, saves[0].recipe.contrast, saves[0].recipe.crop)   // 4 0 null, and no "conflict"
  ```

- **Impact:** Another person's saved Edit is replaced without the notice the 409 exists to give. Rare with one
  editor per Library.
- **Recommendation:** In `adopt`, when the edit version moved and changes are held, treat it as the conflict it is:
  report it, and either drop the held changes as a 409 does or keep them and say that Done will replace the newer Edit.
- **Effort:** S.

### IE-6. An Edit whose output is thinner than about 1/400 of its long edge cannot be rendered

- **Severity:** Low. **Confidence:** High. **Confirmed by test.**
- **Where:** `altitude/src/altitude/core/util/ImageUtil.scala:159-163` (`makeImageThumbnail` scales by a factor, and a
  side that rounds to 0 fails in `resize`); reached from
  `altitude/src/altitude/core/service/EditRenderService.scala:373-379`. `MIN_CROP` is 1 % each way
  (`altitude/src/altitude/core/models/EditRecipe.scala:26`).
- **Problem:** The edited Preview is made by scaling the render into a 200 px box. An output of 3840 × 9 scales to
  200 × 0 and OpenCV throws. Through IE-3 that makes the whole Edit "unrenderable", though the Display image was fine.
- **Scenario:** A thin strip cropped from a panorama: a 5:1 panorama cropped to 1 % of its height, or a 10:1 one to
  2 %. Ordinary photos cannot reach it (a 3:2 photo at the thinnest crop is 150:1).
- **Reproduction** (same suite as IE-3):

  ```scala
  test("PROBE A: a thin strip crop", Focused) {
    withDebounce {
      val pano = importedJpeg(2000, 200).persistedId
      val strip = EditRecipe.Identity.copy(crop = Some(EditCrop(0, 0, 1, 0.02)), aspect = "free", cropFitted = false)
      edits.save(pano, 0, strip, testContext.user)
      println(s"PROBE A outcome: ${renders.render(pano)}")
      for ((w, h) <- List((2000, 5), (2000, 6), (3840, 9), (3840, 10))) {
        val image = new Mat(h, w, CvType.CV_8UC4, new Scalar(90, 120, 150, 255))
        val result =
          try s"ok ${altitude.core.util.ImageUtil.makeImageThumbnail(image, 1, 200).length} bytes"
          catch { case e: Throwable => e.getClass.getName }
        println(s"PROBE A thumbnail of $w x $h: $result")
      }
    }
  }
  ```

  Observed: `Unrenderable(1)`; 2000 × 5 and 3840 × 9 throw `org.opencv.core.CvException` (`resize.cpp:4158`), 2000 × 6
  and 3840 × 10 are fine.
- **Impact:** That one asset shows its original in the grid and its user gets the "could not render" notice. Rare.
- **Recommendation:** Give `resize` an explicit size with each side at least 1. The import's Preview of a very thin
  original goes through the same function.
- **Effort:** S.

### IE-7. A refused save does not say why, and a conflict is announced over whatever photo is on show

- **Severity:** Low. **Confidence:** High. **Confirmed by reading**; the 400s' bodies were seen over HTTP.
- **Where:** `altitude/static/js/edit/edit-panel.js:544-554`.
- **Problem:** The server explains a refusal (`{"error": "..."}` with a 400: the asset is in the trash, the original is
  unavailable, a value is out of range). `onFailure` shows the fixed "Could not save the Edit" for all of them, where
  auto-straighten shows the server's words (`edit-panel.js:1205-1216`). `onConflict` shows "This photo was changed
  elsewhere" for a session finishing in the background, when another asset is on show; the "could not be rendered"
  notice already checks the subject (`:647-652`).
- **Failure scenario:** A colleague recycles the photo while it is being edited. Done answers "Could not save the
  Edit", and the user tries again in vain.
- **Impact:** A refusal that the server explains reads as a fault of the app.
- **Recommendation:** Use `getHttpErrorMessage` (`altitude/static/js/http/client.js:49`) for a save, and gate the
  conflict notice on `subject?.assetId === assetId`.
- **Effort:** S.

### IE-8. The render follow-up gives up silently, and can send the page to the login

- **Severity:** Low. **Confidence:** High for the code path, **Confirmed by reading**.
- **Where:** `altitude/static/js/edit/render-status.js:11-14`, `:33-66`; `altitude/static/js/edit/edit-panel.js:631-663`;
  `altitude/static/js/http/client.js:12-23`.
- **Problem:** (a) The poll ends after 60 s or three failed reads. Nothing restarts it, so the grid keeps the old
  Preview and the stage keeps the canvas until a reload. A render waits longer than that behind a retry delay (3, 6,
  12 s and on), an External original that is away, or a startup backlog, which keeps the queue's turn until it is all
  offered (`altitude/src/altitude/core/pipeline/QueuedPipeline.scala:112`, `offerAll`). (b) The poll is a background request but is not marked `isUnasked`, so a 401
  during it (a restart within the window) navigates the page to the login with nobody having asked for anything, which
  is what the interceptor's comment says must not happen.
- **Failure scenario:** The server is restarted two seconds after a Done. The next status read is a 401, and the
  page leaves for the login while the user is looking at another photo.
- **Impact:** A stale thumbnail until a reload, or an unasked trip to the login. Both rare.
- **Recommendation:** Mark the status reads `isUnasked`. Lengthen the wait with a backoff, or read the status once more
  when Asset detail next shows the asset.
- **Effort:** S.

### IE-9. `normalize` can put two curve points on one x, which the server refuses

- **Severity:** Low (not reachable from the panel, whose `moveCurvePoint` keeps points on steps).
  **Confidence:** High. **Confirmed by a Node script and a unit probe.**
- **Where:** `altitude/static/js/edit/recipe.js:280-297`; `altitude/src/altitude/core/models/EditRecipe.scala:164-169`.
- **Problem:** Both sides check the spacing before rounding, with a slack of 1e-9. Two points 0.0009999995 apart pass
  and round to the same x. `normalize([[0,0],[0.2005,0.2],[0.2014999995,0.4],[1,1]])` gives
  `[[0,0],[0.201,0.2],[0.201,0.4],[1,1]]`, is not idempotent, and is refused when sent. On the server one `parse`
  accepts the raw points and yields the same pair; the second `parse` in `AssetEditService.save` refuses it, so nothing
  bad is stored, but the comments ("a normalized Edit always parses", "rounding never puts two points on one x") are
  not true.
- **Impact:** None from the panel today. A later caller of `normalize` with free-form points (a preset, a paste)
  would get a 400 on save.
- **Recommendation:** Check the spacing on the rounded values on both sides.
- **Effort:** S.

### IE-10. Two plans describe an Edit feature that this commit does not have

- **Severity:** Low (documentation). **Confirmed by reading.**
- **Where:** `plans/todo/kept-original-file-fallbacks.md` asks for checks of "Kept originals" (hard links, Restore,
  Purge of a Kept original). No code, table or glossary entry for them exists at this commit; the commits that add them
  are on another branch only. `plans/done/image-editing.md:41` says `pagehide` sends unsaved changes with `keepalive`;
  the code and `docs/ui/detail.md:224-225` say nothing is saved as the page goes. The same plan still lists
  Perspective (`:7`, `:71`, `:85`), which the Edit does not have.
- **Impact:** A reader of `plans/todo/` looks for hard links and a Restore that are not there.
- **Recommendation:** Move the Kept originals plan to the branch that has the feature, or mark it as waiting for it.
- **Effort:** S.

### Already known (not new findings)

- No pixel cap; decoders run in-process with no timeout; a render and auto-straighten read the whole original into
  memory: `docs/READINESS.md:153`, `:157`.
- Images are published before the commit, so a failed commit leaves new bytes under the old revision; files and rows
  can drift and nothing sweeps orphans; the directory is not flushed after the rename: `docs/READINESS.md:244`, `:247`.
  One consequence the record does not spell out: an edited image missing at the current revision is a broken thumbnail
  until the next save, as nothing re-renders it.
- The 404 for a future revision carries no `no-store`: `docs/image-edits.md:285`.
- No server-side history of Edits: `docs/READINESS.md:451`. No full-size export of the edited image:
  `plans/done/image-editing.md:27`. ICC profiles are ignored on both sides: `docs/image-edits.md:182`.
- A focus ring after a mouse open of the Crop tool and the Edit toggle: `triage/improvement.md:35`.

## Improvement opportunities

- **Give the shaders a test.** The harness I used is about 150 lines: a static server for `js/edit/`, a page that
  renders a recipe and reads the canvas, PNGs from `EditRenderer.render`, and headless Chromium with SwiftShader. At
  1:1 the tolerance can be 2 levels on average and 10 at worst. It would have caught IE-2 and would guard every future
  change of the math's third copy.
- **Compare the two slider tables.** `EditRecipe.SLIDERS` and `recipe.js`'s `SLIDERS` are kept alike by hand
  (`docs/image-edits.md:27`). Add the keys, ranges and steps as a group of `vectors.json`, read by both suites.
- **Let a stored Edit that no longer parses degrade.** `AssetEditDao` reads through `EditRecipe.parse`
  (`altitude/src/altitude/core/dao/jdbc/AssetEditDao.scala:26`, `:41`), so after a format change without a rewrite of
  the rows, Asset detail of every edited asset fails and each render retries five times. A WARN and "not edited" would
  keep the Library usable.
- **Take the upright size once.** `AssetEditService.get` and `editOf` open the original and read its metadata on every
  panel open and every Asset detail of an edited asset (`AssetEditService.scala:56-60`, `:73-79`). The orientation
  could be stored with the asset at import and at refresh.
- **Polling.** A status read a second per waiting client is fine at this scale. If it grows, the import status
  WebSocket is the place for a "rendered" event.

**Worth preserving**

- `edit_version`, `rendered_version`, `last_rev` and `edit_rev` as separate counters, and revisions that are never
  reused. Every caching question has one answer because of it.
- Rendering outside any transaction, then publishing under the locks only if the version and checksum still hold.
- `EditRecipe.parse` as the one way in, with nothing defaulted, and the second parse in `save`, which is what stops
  IE-9 from storing a bad curve.
- `vectors.json` as a contract both suites read, and the rule that a miss is a bug, never a wider tolerance.
- The DOM-free split (`recipe`, `geometry`, `tone`, `adjust`, `edit-session`) that makes 86 Node tests possible.
- The fatal-error handling of the queue (`renderedOnDispatcher`), and the startup requeue.
- The refusal to edit when the browser turns the original otherwise than the server (`checkOrientation`).
- Measuring nothing from edited pixels. It removes a whole class of triggers that could be unreliable.

## Testing gaps

1. **The shaders** (`renderer.js`, 960 lines): no test draws them. See **Improvement opportunities**.
2. **The coordinator, the stage and the Crop tool** (`edit-panel.js` 1,438 lines, `edit-stage.js` 819,
   `crop-tool.js` 510): no automated test. Worth a browser smoke of: a held change then Done, Cancel, Escape's
   warning with each answer, stepping away with a change held, a conflict, a failed save, the Display image taking the
   canvas's place.
3. **A transient failure during a render** (IE-3): the only failure tests are a missing and a corrupt original, and
   they assert the permanent outcome.
4. **An extreme aspect ratio** through `makeImageThumbnail` (IE-6).
5. **A read answering a newer version while changes are held**: the test at `edit-session.test.mjs:390` asserts the
   rebase and never checks what Done then sends (IE-5).
6. **`normalize` against `parse` on generated input**: a property test feeding random Edits through `normalize` and
   then the server's `parse` (through the vectors, or a small corpus) would have found IE-9.
7. **A save after the session is gone** (401) and a save refused with a reason: what the page shows and keeps.
8. **The render poll's limits**: a render slower than 60 s, and a 401 during the poll.
9. **PostgreSQL-only paths**: `AssetEditServiceTests` "Saving an Edit and updating its author's account can commit
   concurrently" is cancelled on SQLite, and I could not run the PostgreSQL suite.

## Recommended priorities

1. **IE-2**: change `"high"` to `"medium"`, check the other two browsers. An hour, and the largest visible gain.
2. **IE-1**: keep the Edit on a failed save. Small, and it removes the one way a user loses real work.
3. **IE-3**, with **IE-6** as its first concrete case: retry what may pass, keep the images meanwhile, and let a
   same-Edit save retry.
4. **A shader parity test** (**Improvement opportunities**), so the third copy of the math stops relying on a manual check.
5. **IE-4**: a cheaper Clarity blur, once measured on an integrated GPU.
6. **IE-5, IE-7, IE-8, IE-9, IE-10**: small, in any order.

## Remaining uncertainties

**Verified by execution**

- 56 existing tests of the feature, each tagged `Focused` for the run and run through the three allowed bundles: 22
  unit (`EditRecipeTests`, `EditRendererTests`), 27 SQLite (`AssetEditServiceTests`, `EditRenderServiceTests`; 1 more
  cancelled as PostgreSQL-only), 7 controller (`EditControllerTests`). All pass. 86 Node tests of the four edit test
  files pass.
- Scratch instance (SQLite, port 8104, five imported images) over HTTP: state, save, 409 with the state, a no-op save,
  seven kinds of malformed body or recipe (all 400 with a reason), auto-straighten, three quick saves rendered once,
  `preview` and `display` by revision (200 `immutable`, 302 `no-store` for an older one, 404 for 0 and for a future
  one, 400 without `v` or with text), Revert (revision 0, images deleted), an EXIF-turned JPEG and a PNG with
  transparent corners (looked at the images). A save to render took 3.5 s for 18 MP, of which 1.5 s is the debounce.
- Restart recovery: `SIGTERM` right after a save, and `SIGKILL` 2.2 s after one. Both Edits were queued and rendered at
  the next start, and no staged file was left.
- Shader parity at 1:1 on nine recipes, in SwiftShader and on Apple's GPU: mean 0.01 to 0.34 level, worst pixel 8.
- The real page in headless Chromium: the panel opens on `e`, a slider change is held, Done saves, the poll swaps the
  grid's Preview, the Display image replaces the canvas, Escape's warning appears, and the failed-save path of IE-1.

**Not verified**

- PostgreSQL: row locks, the lock order under real contention, `IS DISTINCT FROM` and the partial index.
- Firefox and Safari, for IE-2 and for everything in the browser.
- GPUs other than an Apple M5 Pro, for IE-4.
- The Crop tool's gestures, the Level tool, the curve editor, Undo and Redo, Before/after and the keyboard in a real
  browser. I read them and ran their Node tests.
- External assets with an Edit (a rewritten file, a drive that is away, a Recoverable asset coming back): read, and
  covered by existing tests in `ExternalFolderRefreshTests`, `ExternalAssetTests` and `ExternalFolderReturnTests` that
  I did not run.
- Very large and unusual originals: 16-bit, CMYK, gray with alpha, a 100 MP TIFF. I rendered 8-bit JPEGs of 18 to
  26 MP and one 8-bit PNG only.
- A native out-of-memory during a render (the trigger I think most likely for IE-3), and a Java `OutOfMemoryError`
  beyond the existing test of the queue's survival.
- Whether a PNG with an EXIF orientation is turned alike by the server and by each browser. A quarter turn is caught
  by `checkOrientation`; a half turn or a mirror would not be.
- Two real browser sessions editing one asset. The server's 409 and the session's handling of it were each checked on
  their own.

**Cleanup.** Every probe test and `Focused` tag was reverted (`git status --short` prints nothing). The scratch
instance and both headless Chromium processes were stopped by PID, the worktree's Mill daemon was shut down, and the
original branch was checked out again. The harness, its data and the logs are in
`/private/tmp/claude-501/s/657177454947/scratchpad/agents/image-edits/` and can be deleted.
