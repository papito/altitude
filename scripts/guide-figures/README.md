# Guide figures

Makes the user guide's animated figures from the app itself. Each one is a **scene**: a gesture described in prose and performed
by a script with a real mouse, in a real browser, on a Library of sample photos. What a figure shows is therefore what the app
does, and a change to the app's look is a rebuild away.

It is a developer's tool with a package of its own. The figures it writes to `altitude/static/images/guide/` are committed, and they
alone ship.

## Making the figures

```sh
make guide-figures                      # every scene
make guide-figures SCENE=select-drag    # one scene
make guide-figures FRESH=1              # on a Library seeded anew
```

It needs Node, Git and a Java the native jar runs on. The first run downloads the sample photos and Playwright's
Chromium, and the model files where no other Altitude on the machine has (about 1.6 GB). Everything it works with is in
`out/guide-figures/`; a server you have running is not touched. Builds in one checkout share that folder and break each
other, so run one at a time.

Then open `out/guide-figures/review/preview.html` and watch each figure once. Beside it are pictures of each figure at eight
moments of its loop, and each captured state twice: as the page showed it (`…-page.png`) and as the figure does (`…-figure.png`).

On one machine the same sources give the same bytes, so a figure that changed in `git status` shows something that changed.

## How a figure is made

1. `library.mjs` fetches the sample photos at a pinned commit, runs Setup on a blank Altitude and imports them: the photos of
   three people into Triage, and the others into the folders, Locations and albums in `example-library.mjs`. The seeded Data
   directory is kept for later runs, until the photos, those names or the SQLite schema change.
2. `server.mjs` runs this machine's native jar on a copy of it: as prod, on SQLite and a free port of localhost. Each scene
   gets a new copy in each theme, so a scene may change the Library.
3. `stage.mjs` opens the page in one theme and records the scene on the figure's own clock. domotion-svg captures the page's
   states as vectors. The figure holds each photo once, at no more than one and a half times its shown size.
4. `overlay.mjs` draws what no capture holds: the pointer, the ring around it while its button is held, the selection box in
   the sizes the app gave it, and what the pointer drags.
5. `check.mjs` refuses a figure that is over its size limit, points at anything outside itself, or differs from the page's
   screenshots.
6. `build.mjs` writes the scene's description, size and hint to `figures.json`, beside its figures, for the app to read.

## Adding a scene

A scene is two files in `scenes/`, named after the figure:

- `<name>.md`, its **prose**: what the figure shows, in words. The heading is the figure's title and the first paragraph its
  description; the SVG has both for screen readers. Then come `Shows` (the part of the page), `Hint` (a shortcut, if
  any), `Steps` (what the pointer does, and for how long) and `Checks` (what the app has to do for the figure to be true).
- `<name>.mjs`, the script written from the prose. It exports `proseHash`, `play(stage)`, an optional `hint` and an optional
  `view`: what the scene's page adds to the Library's URL, such as `?view=triage`.

Write or change the prose first, then the script; the `design-guide-scene` skill guides an agent through both. `proseHash` ties
the two together: the build and `make test-js` refuse a script whose prose has changed, and give the hash to record once the
script matches it.

A `hint` is a shortcut that replaces or complements the gesture. Write fixed keys in backticks, as the registry does
(`SHORTCUTS.md`), and a shortcut that an account can change as its ID in braces:

```js
export const hint = "`Shift`+`Click` to select one photo"
export const hint = "{select-all} to select every photo"
```

No code reads the prose's `Hint`; only the ID in the script shows the reader's own keys. In the prose, name a shortcut that an
account can change by what it does ("the Select all shortcut"), never by its keys: they could be copied into the script as
fixed keys.

The figure does not hold its hint. The app writes it over the figure's bottom edge, in the reader's own keys, with a slow pulse
around them. Every figure's hint looks the same (`css/includes/guide_figure.css`). It covers what is behind it, so keep what
matters in the figure clear of its bottom 80 pixels. `preview.html` draws it too, in the default keys and with the app's
stylesheet; the pictures beside it do not. A hint that names no shortcut of the app's ends the build.

A figure shows no key that its reader may have changed. The stage hides the keys that the app writes beside a button or in a
list of keys (`.account-keys`). Keep sentences that contain such keys, such as Curation's "Press 1
or 2 to keep a frame", out of the figure: they would show with a gap.

What `play` has to work with:

| On the stage | Does |
|---|---|
| `page` | Playwright's page, for finding things and waiting for them |
| `clip` | The part of the page to show; set it before the first capture |
| `root` | A selector for the one element to show, when it lies over the rest of the page, as Curation does |
| `pointAt(point)` | Puts the pointer somewhere, in no time |
| `press()`, `release()` | The mouse button |
| `moveTo(point, { ms, carrying })` | Moves the pointer in that time, and follows the selection box. `carrying` selects what the app moves with the pointer, such as a dragged photo, which the figure then shows moving |
| `wait(ms)` | Lets the figure's clock run |
| `capture()` | The figure shows the page as it is now, from this moment on |

`helpers.mjs` adds what scenes share: the part of the page to show, finding what is on it (the grid's Previews, the explorer's
folders, the People tab, a dialog, Curation's frames), the gestures (a drag, a click, a shortcut) and the checks (`expect`,
`eventually`). Read it before you write a script, and move into it whatever a second scene needs.

Have the scene check what it shows, as `select-drag` checks that the photos the app selected are the ones under the box, and then, once
its last moment is over, that the hint's Shift+click does select one. A figure then fails to build, rather than mislead, once the app
behaves another way.

Every figure uses the folders, Locations and albums in `example-library.mjs`. Import names from there; do not invent others.

Triage holds the photos of three people. Altitude finds two Sequences in them. With Unmatched turned on, the People tab starts
with one woman listed as two people.

Few of the sample photos carry a date, so a figure of dates needs copies that do. None carries a position: the map draws each at
the pin of its Location. The browser loads nothing from outside, so a map has no tiles.

## Showing a figure

A template shows a figure by its scene's name:

```html
@includes.html.guide_figure("select-drag")
```

This writes an `<img>` per theme, showing only the app theme's, with the hint over it. The hidden image is lazy, so it is not
downloaded. The size and the description come from `figures.json`.

With motion turned off in the reader's system, a figure shows its last state and does not move, and its hint does not pulse.

## domotion-svg

Version 0.35.0 does not draw some things of the app's as a browser does. `stage.mjs` (`CAPTURE_STYLES`,
`DRAWN_BY_PSEUDO_ELEMENTS`) changes three for the moment of a capture, and fails the build if the change can be seen:

- a `::before` or `::after` that is masked or clipped, or whose element has no height, such as the check mark's
- the children of an element with `display: contents`, such as the batch ops' buttons
- the shadow of a box with no background, which it paints under the box

Two cannot be changed this way, so the stage's page leaves them out, and so does every figure (`UNDRAWN_STYLES`): a divider's
dotted grip and the shadow that a dialog casts. The figures' fonts also lack the "⋯" of a menu's button, so three dots stand in
for it (`STAND_INS`).

A new scene may meet another; the comparison in `check.mjs` is what finds it. The package downloads two native helpers on its own
unless told not to, which `stage.mjs` does. It is installed with no install scripts, at the version the lockfile pins.

## Credits

- Photos: [Pexels](https://www.pexels.com/license/), by way of
  [altitude-doc-images](https://github.com/renegade-otter/altitude-doc-images), whose README has the terms of their use.
- Text: [Inter](https://rsms.me/inter/) and [JetBrains Mono](https://www.jetbrains.com/lp/mono/), in place of the system fonts the app
  uses, whose glyphs a figure may not embed. Icons: the app's Font Awesome. All three are under the SIL Open Font License.
