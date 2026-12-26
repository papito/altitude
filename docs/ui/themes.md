# Themes, design tokens and the style guide

What the color, border, size and type tokens are for, how the light and the dark theme work, and what a change to the
design must keep in step. Read it before adding a token or changing `css/core.css`, the theme scripts, the style guide
page or the Design tweaks panel. The rules for every stylesheet are in **Do** of
[views/AGENTS.md](../../altitude/views/AGENTS.md). Here `js/` and `css/` are under `altitude/static/`, and templates
under `altitude/views/`.

## Do

- **Leave the style guide page alone unless a shared class or variant of `core.css` or `tabs.css` is added, renamed or
  removed, or its markup changes**. Then follow **What earns a place on the page** under [Style guide](#style-guide).
- **Give every theme and semantic color both of its sides**, as a literal `light-dark(light, dark)` pair of hex values,
  which an editor shows as swatches. Check both: text reads at least 4.5:1 on each surface it lies on.
- **Add no token that renames a color or mixes two** (**A new color**).
- **Measure the TODO badges again** when a change touches `--theme-accent`, `--theme-secondary`, `--theme-neutral-2`,
  the warning, error or info color, or the tints of Triage's stripes. Each badge's name is stepped in lightness to stay
  readable over all of them, as `css/includes/search_results.css` says, and no test notices when it no longer is.
- **Let a rule follow the theme through its tokens**, or a `light-dark()` of two, never through `[data-theme]`, which is
  missing until someone has chosen a theme in that browser.
- **Change the theme through `chooseTheme` alone** (`js/common/theme.js`): it shows the theme, remembers it and
  announces it.
- **Declare `color-scheme: dark` on an element over a pane that is dark in either theme**, so its tokens take their dark
  side.
- **In a script, take a token's color from a computed `color` or `border-color`**, never from the custom property, which
  comes back as the unresolved pair. Read it at each draw, or paint again on `Const.events.themeChanged`.
- **Write a color at an alpha as `hsl(from var(--token) h s l / alpha)`**, whatever an older rule beside yours does. The
  source scan (`StyleGuideScan`) takes `rgb(from …)` in a rule for a literal.
- **Put what moves in a `@media (prefers-reduced-motion: no-preference)` block**, and leave changes of color and shadow
  out of it.
- **Name nothing of the Design tweaks panel outside `@if(Environment.isDev)`.**
- **Run `make guide-figures` after restyling anything a guide figure shows** (**Guide figures**).

## Themes

The app ships in the dark theme, whatever the system prefers: `color-scheme: dark` is on `:root` and in the meta tag of
`includes/header_common`. A browser that remembers a choice shows that.

- `js/theme-boot.js` shows the remembered theme before the first paint. It is a plain blocking script and can import
  nothing, so its `data-key` repeats `Const.localStore.theme`, and it writes `color-scheme` and `data-theme` on `<html>`
  as `applyTheme` does. Change the two together.
- `data-theme` serves what no pair of colors can say: the icon of the nav's switch (**Nav**, `docs/ui/pages.md`) and
  which of a guide figure's two images shows (**Guide figures**).
- The setup page alone has no theme to follow (`themed = false`): it keeps its look in both (**Setup background**,
  `docs/ui/pages.md`).

What each color is for is in **Color tokens**, and the focus ring is in **Keyboard focus**.

## Color tokens

| Theme color | For |
|---|---|
| `--theme-primary` | The one hue: the selected tab, the focus ring, selection, drop targets, pins, a switch that is on. Not for text: it reads 2.3:1 on the dark page |
| `--theme-primary-text` | The primary as text or a thin edge |
| `--theme-on-primary` | Text and glyphs on the primary, and on a semantic color used solid |
| `--theme-secondary` | The surface lifted off the page: a button, a hovered tab, a count pill |
| `--theme-accent` | Where you are and what to do next: the current nav entry, a main action, a focused field, Triage and what is triaged |
| `--theme-on-accent` | Text on the accent, and on a dialog's solid main action (**The dialog base**, `docs/ui/dialogs.md`) |
| `--theme-neutral-1` | Light: a sheen or hover veil at a low alpha, a switch's knob, a line or a handle over a picture. Never a surface, but for the faint one of Library statistics' cards |
| `--theme-neutral-2` | The page, a small button, a pressed toggle segment |
| `--theme-neutral-3` | Lines and secondary text |
| `--theme-neutral-4` | Text |
| `--theme-magenta` | The magenta end of the Tint slider's track, and the third color that tells External folders apart in their history, and Videos in Library statistics |

- The neutrals run from lightest to darkest in the light theme alone. In the dark one `-1` and `-4` hold one value, by
  design.
- `--theme-neutral-3`, `-4` and `--theme-primary-text` reach 4.5:1 on the page and on `--theme-secondary`. The accent
  and the semantic colors reach it on the page alone: on `--theme-secondary`, warning falls to 3.9:1 in the light theme
  and error to 3.7:1 in the dark one.
- `--theme-on-primary` reads 3.4:1 on the primary in the dark theme, where `--theme-neutral-1` reads 5:1.

**Semantic colors** (`--success-color`, `--warning-color`, `--error-color`, `--info-color`) are a status's text, icon
and edge. Info is a cooler blue than the primary, so that a notice does not read as a selection.

- Text on a semantic fill (`--success-background-color` and its siblings) is `--theme-neutral-4`: in the dark theme a
  color reads about 3:1 on its own fill. One recipe per theme makes the four fills, so that they lie at one lightness.
- A success, warning or error button has its color as text and edge, on a tint of it at 0.16. Only the
  **Batch op confirmation**'s action and Triage's sort button are solid.
- Text over a picture lies on a ground of its own, such as `--scrim-color`, in `--theme-neutral-4`. A Face highlight's
  name is in `--theme-neutral-1`.
- In small type on a tint, the words are `--theme-neutral-4` and the edge has the color (`.status-chip`): a color on its
  own tint can miss 4.5:1.

**The other color tokens of `core.css`** are of these kinds alone:

- `--shadow-color`, the ink of shadows and scrims.
- The veils: a theme color or `--shadow-color` at an alpha, such as `--scrim-color`, `--field-background-color`,
  `--popover-background-color` and the `--*-border-color` tokens.
- The four semantic fills, computed from their semantic color.
- The Histogram's channels, drawn as light on a dark strip, so both sides of each pair are the same.
- The colors that a Custom field can have, `--custom-field-*`, one for each `FieldColor`. They stand for no outcome, so none is
  a semantic color. `data-field-color` names an element's color, and rules read it as `--field-color`.
- The `--edit-track-*` gradients of the Edit panel's sliders.

**A color scoped to a component** is a custom property that its rule declares from the tokens: `--view-tint` and
`--view-stripe`, `--failed-image-tint` (the grey tile of an image that did not load), `--account-type-color`,
`--todo-color`, `--status-color`, `--outcome-color`, `--action-color` (the two dialog hosts, from their main action),
`--notice-color` (a notice's glyph and edge, by its kind), `--message-color` (the same for a snackbar message),
`--folder-color` (an External folder's in its history), `--tally-color` (a tile's or a row's of Library statistics, by
what it counts), `--button-fill`, `--chip-fill`, `--field-color` (a Custom field's), `--edit-slider-track`.

**A new color** is the first of these that fits:

1. A theme or semantic color written in the rule, at an alpha if need be.
2. A veil token, when it must be translucent and several rules share it.
3. A `--theme-*` pair, when no role fits. A pair under another name also joins `STANDALONE_COLOR` in
   `js/common/token-kinds.js` and the `status` section of `js/design-tweaks.js`, or its card is flagged "Off palette".

**Color literals** outside `core.css` are two: the setup page's `--setup-*` palette (`css/pages/setup.css`), and the
strokes of the rotate cursor in `css/htmx/view_image_detail_modal.css`, since an SVG in a data URI can read no token. A
glyph that is no cursor is a mask over an element in the token's color, as the check of a selected cell is
(`css/includes/search_results.css`).

## Borders and shadows

A border token holds a width and a style, and the rule writes the color after it. No two border or shadow tokens hold
one value: a new value is a new look. Which edge takes which border, and what sits on which shadow, is on the style
guide page. The colors that recur:

- `--theme-neutral-3` at 0.25 around a field, at 0.3 for a line inside a menu or a dialog, at 0.45 around a button. A
  field with focus takes `--theme-accent`, one in error `--error-color`, and a semantic or accent button its own color.
- `--panel-border-color` around or inside a panel of the page, and `--popover-border-color` around a floating surface.
  The general modal's box and the popover dialog are floating surfaces.

Every floating surface has one look: `--popover-background-color`, `--popover-backdrop-filter`,
`--popover-border-color`, `--radius-large`, and `box-shadow: var(--sheen-shadow), var(--float-shadow)`. The advanced
search panel has a more blurred one of its own (`--search-panel-*`, `--radius-xl`).

## Spacing and sizes

A padding, margin, gap or inset is a step (`--space-1` to `--space-9`) or a role token over one:
`--section-vertical-space` between the large areas of a page, `--control-vertical-space` and
`--control-horizontal-space` between controls, `--panel-padding`, `--modal-content-padding` and `--chip-padding` inside
them, `--list-*` in the explorer's lists, and `--viewport-gap` between what floats and the window's edge.

- Steps and sizes are in rem, to follow the browser's font size. Border widths, shadow offsets and the sizes that the
  server sets (`--face-box`, `--preview-box`) are in px.
- A token that a script reads in px is registered with `@property` as a `<length>`, or it comes back in rem:
  `--viewport-gap`, and the least sizes of the docked panels.
- A media or container query reads no token, so its breakpoint is a literal in rem.

| Radius | For |
|---|---|
| `--radius` | A rectangular box or control, and the chip of a chosen filter |
| `--radius-large` | A floating surface, a button, a card of a page, the track of a toggle group (a segment in it: `calc(var(--radius-large) - var(--space-1))`) |
| `--radius-small` | A badge, a text-like field, a row inside a floating surface |
| `--chip-border-radius` | A pill: any other chip, a count, the track of a switch or a progress bar |

A circle (50%), a Person's cover Face (25%) and the setup page (6 px, part of its own look) alone write a radius in
their rule.

**The only literals** in a padding, margin, gap or inset:

- 0, auto, and the percentages that center or place an element.
- Beyond the scale, the 100 px above the popover dialog with no trigger, and the 3 rem between the groups of Curation's key
  hints.
- The em offsets and padding of a glyph laid over an icon: a Category's +/− badge and the eye of an External folder
  (`.external-icon`).

A width or a height is a token too, but for the 1 px of `.visually-hidden` and the nav's copies of it, what is added to
a size the server sets, and a glyph's.

## Type

- A font size is a step, `--font-size-xs` to `--font-size-display`. A control that does not inherit the body's
  `--font-size-base` (a button, a menu action) writes it. Above the scale is `--font-size-empty-state`, for the headline
  of empty results alone. A new step also joins `typeScale` in `js/design-tweaks.js`.
- `--font-weight-semibold` is for buttons, labels and what a dialog or a notice sets off.
- `--letter-spacing-medium` is for the brand and the headings of the Import history, `--letter-spacing-band` for the
  view band, and `--letter-spacing-wide` for the rest, small caps above all. Wrapping text takes `--line-height-text`, a
  large headline `--line-height-tight`.
- `--font-nav`, the monospace one, is for the brand, the nav's entries and quick search field, and what reads as an
  identifier or a measure: a path, a username, an account type, the Edit panel's number fields, the crop's size. The
  External folder history's paths are in `--font`, as most of them sit in sentences.
- A glyph's own size and leading stay in its rule: an em size (the media spinner, the merge arrow, the avatar of the
  account info dialog, the icon of the empty state, a Category's badge, the External folder's eye), `line-height: 1` for
  a control that is an icon alone and for the view band, and Font Awesome's weight 900, which selects its solid face.

## Control states

The action buttons, a toggle group's segments, the filter chip, the menu trigger, a menu's actions and the switch share
one transition rule, at the top of `core.css`. A new control joins its selector.

- A button variant declares `--button-fill` and not `background`: one hover rule lightens the fill of them all. `.small`
  comes after the variants and sets a fill of its own, so a small button that must keep its variant's declares it again,
  as Done in the crop's bar and the two Triage actions do.
- `.primary`, the accent, is the main action of a dialog, a form or a panel. A destructive one is `.error`. Semantic colors say an
  outcome, not emphasis.
- A disabled control has neither the hover nor the press look (`:hover:not(:disabled)`). A button is dimmed whole, once:
  not again in a container that dims. A menu's action is dimmed by its text's color, or its line would fade too.
- `.link-button` reads as a link, underlined at all times, for a lesser action that submits nothing.

### Keyboard focus

One rule of `core.css` draws the ring on `:focus-visible`, and a panel that clips its rows draws it inside them
(`outline-offset: -2px`). The browser withholds it after a press of the pointer, so no rule removes an outline to hide
it after a click. It draws it on a focus that a script moves once any key was pressed, such as Enter in a dialog's
field, so `js/common/focus.js` decides the ring:

- A flow that gives the focus back, such as a dialog, the advanced search panel or the Detail panel's Change and Remove,
  records whether a pointer or a key started it (`isLastPressByPointer`), and ends with `focusBack`: no ring after a
  pointer, and as the browser decides after a key.
- What moves the focus on its own keeps the ring as it was: a list that builds its rows again (`keepFocusWithin`), and
  htmx, which focuses the new element of the focused one's ID after a swap. A control that a script builds after the swap,
  such as a choice menu's trigger, gets the focus back from `js/common/focus.js` itself.

Menus, the Crop tool and the Edit panel give the focus back to their control with a plain `focus()`.

Three kinds of field remove the ring, as they draw a focus of their own, and the two dialog hosts, which are no control:

- A text-like field: its accent edge and ring. It matches `:focus-visible` after a pointer too. In error it keeps its
  `--error-color` edge, with no ring (**Forms**, `docs/ui/dialogs.md`).
- The nav's quick search field: the glow of its form (**Nav**, `docs/ui/pages.md`).
- The input in a `.box` (the advanced search panel, the Move to folder dialog, the History dialog's Dates): the box draws
  the edge and the ring on `:focus-within`.
- The popover host and the general modal's box, which hold the focus of a dialog that names no field: a screen reader
  announces its title, and the first Tab puts the ring on a control (**Where the focus opens**, `docs/ui/dialogs.md`).

## The look of Triage and the Trash

Triage is marked by `--theme-accent` and the Trash by `--warning-color`, each at an alpha. The exception is Triage's nav
entry, in `--success-color`.

- The pane, which is the scroll container, is striped in `--view-tint` and `--view-stripe`. A bar that sticks inside it
  must be opaque, or the grid shows through: it paints
  `linear-gradient(var(--view-tint, transparent), var(--view-tint, transparent)) var(--theme-neutral-2)`, the tint alone
  over the page.
- The **view band**, which names the view down the left edge of the results from the bottom of the toolbar, or of the
  results title when there is no toolbar (`css/pages/index.css`), lies in the gutter that the pane's left padding
  leaves. A bar that spans the pane above the band takes a negative left margin of `--view-band-width`. One beside it
  stays inside the padding, at a `z-index` of 1 at most, under the band's edge.
- A Triaged folder's or Location's icon is in the accent in Triage and in Browse (**Folder tree expansion and viewed
  scope**, `docs/ui/explorer.md`).

## Style guide

[style_guide.scala.html](../../altitude/views/style_guide.scala.html) is a page for developers, at
`/style-guide/r/:repoId`. `App` registers its routes in dev alone, and the nav shows its entry only there.

**What earns a place on the page.** It is a reference to the shared classes, not a record of the app's screens:

- A restyle needs no edit: the tokens list themselves, and the specimens use the real classes.
- Each shared class or variant, one that at least two templates or modules use, has one specimen in an existing section.
  Change or replace a specimen before adding one.
- A single feature's markup (a panel, a list, a dialog's content) has none. Its look goes in its `docs/ui/` guide, and
  only where the CSS does not already show it.
- A section has at most one short paragraph, on when to use what: no sizes, tokens or behavior that the code shows.
- Only the user adds a section or raises the limit of 450 lines, by asking for it or approving a plan that names it. At
  the limit, remove something first. A Claude Code hook, `.claude/hooks/check-style-guide.sh`, checks both.

**The tokens maintain themselves**: `StyleGuideScan` reads the sources at each request. A card's note is
the comment that ends on the line right above the token, so write that comment for that one token. "Unused", "Off
palette" (a color literal in a token that should be derived) and "Same value as" mark a token to fix.

**The dialog specimens** under Feedback are each one `<template>` (`dialogSpecimen`), drawn at once in copies of the real
hosts, each copy in a shadow root of its own, and opened in the real host by its button. The copies are taken from
`includes/html_common` as the page loads, so a change to the hosts or the dialog base shows in both.

**The Token audit** lists the scoped and runtime tokens. The color and length literals are listed in the Design tweaks
panel alone, under Not reachable, and no test fails on one.

## Design tweaks

A panel for developers that changes any `:root` token live in the running app. It is off: both of its script tags in
`includes/header_common` are commented out, so no page loads it. Uncomment both, and `Ctrl+Alt+T` opens it.

It is the vendored `tokentweak` package ([lib/README.md](../../altitude/static/js/lib/README.md)). `js/design-tweaks.js`
configures it, and repeats three things to keep in step: the groups of `js/common/token-kinds.js` as its sections, the
type scale, and the tokens that the server sets inline, with their containers (`scopedTokens`).

- Its Light and Dark buttons set `color-scheme` alone, past `js/common/theme.js`: the nav's icon does not follow, and
  nothing is announced.
- Its text fields cannot keep the focus while a modal is open, whose focus trap takes it back.
- Its element picker matches selectors with `closest()`, which cannot match a nested descendant selector. That is why a
  nested rule extends its parent by a pseudo-class or pseudo-element alone.

## Guide figures

The user guide's figures are animated SVGs in `altitude/static/images/guide/`, one per scene and theme
(`select-drag.dark.svg`). They are generated: never edit one, change its scene and run `make guide-figures`.
[scripts/guide-figures/README.md](../../scripts/guide-figures/README.md) owns the tool: how a figure is made, how to add
a scene, and how a template shows one. `includes/guide_figure` shows the figure of the app's theme with its shortcut
hint, which the server writes in the account's keys. The style guide shows every figure.

- A change to the look of what a figure shows (the results grid, the explorer, a dialog, Curation, the theme colors) makes it
  out of date. Nothing rebuilds it, so run the target in the same change.
- `stage.mjs` uses the app's selectors (`CAPTURE_STYLES`, `DRAWN_BY_PSEUDO_ELEMENTS`, `UNDRAWN_STYLES`,
  `ACCOUNT_KEY_STYLES`, `shortcutKeys`, `stylesheet`), and `helpers.mjs` has those the scenes share. Renaming one breaks
  the figure's build, not the app's. Renaming `.account-keys` breaks neither: figures then show keys that their reader may
  have changed.
