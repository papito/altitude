# Guide figures

Makes the user guide's animated figures from the app itself. Each one is a **scene**: a gesture described in prose and
performed by a script with a real mouse, in a real browser, on a Library of sample photos. The figures are committed in
`altitude/static/images/guide/`, and they alone ship.

## Making the figures

```sh
make guide-figures                      # every scene
make guide-figures SCENE=select-drag    # one scene
make guide-figures FRESH=1              # on a Library seeded anew
```

It needs Node, Git and a Java that the native jar runs on. The first run downloads the sample photos, Playwright's
Chromium and, where no other Altitude on the machine has them, the model files (about 1.6 GB). A server that you have
running is not touched. Builds in one checkout share `out/guide-figures/` and break each other, so run one at a time.

Then open `out/guide-figures/review/preview.html` and watch each figure once. Beside it are pictures of each figure at
eight moments of its loop, and each captured state twice: as the page showed it (`…-page.png`) and as the figure does
(`…-figure.png`).

On one machine the same sources give the same bytes, so a figure that changed in `git status` shows something that
changed.

`build.mjs` runs the steps, and the header of each module says what it does. The seeded Library is kept for later runs
until the photos, the names in `example-library.mjs` or the SQLite schema change.

## Adding a scene

A scene is two files in `scenes/`, named after the figure:

- `<name>.md`, its **prose**: what the figure shows, in words. The heading is the figure's title and the first paragraph
  its description; the SVG has both for screen readers. Then come `Shows` (the part of the page), `Hint` (a shortcut, if
  any), `Steps` (what the pointer does, and for how long) and `Checks` (what the app has to do for the figure to be
  true).
- `<name>.mjs`, the script written from the prose. It exports `proseHash`, `play(stage)`, an optional `hint` and an
  optional `view`: what the scene's page adds to the Library's URL, such as `?view=triage`, and an optional `viewport`: the
size of the browser window, where 1240 by 900 is not what the figure needs. A scene may also export `setUp(page)`, which
  prepares the Library and the page before the stage takes the page over and reloads it, and `maxBytes`, where the figure
  cannot stay within the size limit of `check.mjs`.

Write or change the prose first, then the script; the `design-guide-scene` skill guides an agent through both. The build
and `make test-js` refuse a script whose prose has changed, and give the `proseHash` to record once the script matches
it.

**The hint** is a shortcut that replaces or complements the gesture. Write fixed keys in backticks, and a shortcut that
an account can change as its ID in braces:

```js
export const hint = "`Shift`+`Click` to select one photo"
export const hint = "{select-all} to select every photo"
```

- No code reads the prose's `Hint`; only the ID in the script shows the reader's own keys. In the prose, name a shortcut
  that an account can change by what it does ("the Select all shortcut"), never by its keys: they could be copied into
  the script as fixed keys.
- The figure does not hold its hint: the app writes it over the figure's bottom edge. Keep what matters in the figure
  clear of its bottom 80 pixels. `preview.html` draws the hint too; the pictures beside it do not.

**A figure shows no key that its reader may have changed.** The stage hides the keys that the app writes beside a button
or in a list of keys (`.account-keys`). Keep a sentence that contains such keys, such as Curation's "Press 1 or 2 to keep
a frame", out of the figure: it would show with a gap.

**What `play` works with** is the `Stage` of `stage.mjs`: `page` (Playwright's), `clip` (the part of the page to show,
set before the first capture), `root`, `pointAt`, `press`, `release`, `moveTo`, `wait` and `capture`. `helpers.mjs` adds
what scenes share: the part of the page to show, finding what is on it, the gestures, what a scene sets up and the checks. Read it before you
write a script, and move into it whatever a second scene needs.

**Have the scene check what it shows**, as `select-drag` checks that the photos the app selected are the ones under the
box and, once its last moment is over, that the hint's Shift+click does select one. The figure then fails to build,
rather than mislead, once the app behaves differently.

**The example Library:**

- Every figure uses the folders, Locations and albums in `example-library.mjs`. Import names from there; do not invent
  others.
- Triage holds the photos of three people. Altitude finds two Sequences in them. With Unmatched turned on, the People
  tab starts with one woman listed as two people.
- Few of the sample photos carry a date, so a figure of dates needs copies that do. None carries a position: the map
  draws each at the pin of its Location. The browser loads nothing from outside, so a map has no tiles.

## Showing a figure

A template shows a figure by its scene's name: `@includes.html.guide_figure("select-drag")`. The size, the description
and the hint come from `figures.json`, which the build writes beside the figures.

## Screenshots

A **screenshot** is a still PNG of the app in both themes, with the app's own fonts. Its scene is in `screenshots/`, as prose
and a script like those above, but it has no hint and its `play` moves no drawn pointer. The `design-screenshot` skill guides an agent through
both.

```sh
make screenshots                          # every screenshot
make screenshots SCENE=library-overview   # one screenshot
```

The PNGs are committed in `altitude/static/images/screenshots/`, so each one adds to the size of the jar. They show the same
example Library as the figures.

## domotion-svg

It captures the page as vectors, and draws some parts of the app differently from a browser. The constants at the top of
`stage.mjs` list them, with a way around each: `CAPTURE_STYLES` and `DRAWN_BY_PSEUDO_ELEMENTS` for the moment of a
capture, where the change must not show on the page; `UNDRAWN_STYLES` for what every figure leaves out; `STAND_INS` for
glyphs that the figures' fonts lack. A new scene may meet another: the comparison in `check.mjs` finds it.

## Credits

- Photos: [Pexels](https://www.pexels.com/license/), by way of
  [altitude-doc-images](https://github.com/renegade-otter/altitude-doc-images), whose README has the terms of their use.
- Text: [Inter](https://rsms.me/inter/) and [JetBrains Mono](https://www.jetbrains.com/lp/mono/), as in the app, without
  the system fonts it falls back to, whose glyphs a figure may not embed. Icons: the app's Font Awesome. All three are under the SIL
  Open Font License.
