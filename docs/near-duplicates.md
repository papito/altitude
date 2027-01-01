# Near-duplicates: the check and the Duplicate sets

What the code does not show. Terms are in `CONTEXT.md`. Identical files are not meant here: an import refuses those.

## Do

- **Measure again after any change to `PixelComparison`, however small.** The default limit of 4 holds only for that
  exact method (**The pixel score**).
- **Pass a pair to `PixelComparison.score` in ID order**: the second picture is resized to the first, so the other
  order can give another score.
- **Compare and show upright sizes** (`Asset.uprightSize`), never the stored `width` and `height`. In one Library of
  6,191 photos, the stored sizes missed 521 of 1,174 matches.
- **Decide on read whatever a Setting changes**, in `NearDuplicateService.shownPairs`. The check stores the same pairs
  whatever the Settings say.
- **Set `needs_duplicate_check` in the statement that changes a stored asset's picture**, as
  `AssetDao.setLatestVersion` does.
- **Have every asset checked again after a change to `NearDuplicateRule` or `PixelComparison`** (**A new check of every
  asset**).

## The pixel score

Both pictures are scaled to a longest side of 256 pixels with `INTER_AREA`, a smaller one up, in three channels, and get
a 3x3 blur. The score is the mean difference of the worst whole 16x16 block, so the rest of the picture does not average a
small local change away. The strip left over at the right and bottom edges, under 16 pixels wide, is not compared.

- **Sides are rounded (`Math.rint`), never cut.** In one Library, cutting moved 22 of 653 matches over the limit.
- Measured in that Library: no pair scored between 3.17 and 4.21. The first false match scored 4.71: two screenshots
  that differ in one word.
- **Very small copies are missed.** Of a 640x724 picture, copies with a quarter of its width or less score above 4, so
  the default hides them. At a tenth of its width they score above 20 and are not stored.

## Stored pairs

- **Every compared pair that scores up to 20 is stored**, which is also the highest value of the Duplicate sensitivity
  Setting. So a change of the Setting applies at once, with no new check.
- **The limits on shape, hash and DINOv2 similarity are constants**, because they decide what is stored. As Settings,
  each change would need a new check of every asset.
- **Assets in the Trash are candidates**, so a copy that was checked before is paired already when it is restored. The
  sets leave them out.
- **A check compares its asset with at most 100 others**, and replaces the pairs it had, except the dismissed ones. So the
  largest assets are checked first, and each is compared with the largest others first. In a run over more than 100
  copies of one picture, the pairs dropped are between smaller copies, and each still has its pair with the largest.

### A new check of every asset

Add a Migration step that sets `needs_duplicate_check` on all assets (`docs/migrations.md`). The start after it checks
those outside the Trash, in Libraries with Triage on, unless import is off. Dismissed pairs stay dismissed.

## The flag

`asset.needs_duplicate_check` is the only record that a check is still to come.

- **The sets leave out an asset that has it**: its stored pairs were measured on its former picture.
- A new asset starts with it, and a new latest version sets it again.
- It stays while the asset is in the Trash, while Triage or import is off, while the Library's files are Unreachable, and
  after a failed read of the asset's own file. A later check takes the asset. A restore starts none.
- If only the other file of a pair cannot be read, that pair is skipped and the flag is cleared. But if the Object store
  failed for the moment, the flag stays, or the pair would be lost for good.
- An asset with no hash or no DINOv2 embedding matches nothing, and loses the flag like any other.

## Accepting a set

- **Only copies that match the kept one directly go to the Trash.** A set is joined through its pairs, so its two ends
  can be different pictures.
- A kept photo that changes its folder or leaves Triage follows **Stacks** in `docs/library-operations.md` like any
  move: a primary takes its Stack along, a hidden photo leaves its Stack.
- So an accept can move photos that are in no set. If the account may not trash one of them, the whole request is a
  403, and the set stays listed.
