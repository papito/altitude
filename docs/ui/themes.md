# Themes, design tokens and the style guide

What the design tokens are for, the two themes, the style guide page and the Design tweaks panel. The rules for every
stylesheet are in **Do** of [views/AGENTS.md](../../altitude/views/AGENTS.md). Here `js/` and `css/` are under
`altitude/static/`, and templates under `altitude/views/`.

## Do

- **Leave the style guide page alone unless a shared class or variant of `core.css` or `tabs.css` is added, renamed or
  removed, or its markup changes**. Then follow **What earns a place on the page** under [Style guide](#style-guide).
- **Give every theme and semantic color both of its sides**, as a literal `light-dark(light, dark)` pair of hex values.
  Text reads at least 4.5:1 on each surface it lies on. `scripts/checks/contrast.test.mjs` checks only the pairs it
  lists, so measure any other in both themes.
- **Add no token that renames a color or mixes two** (**A new color**).
- **Measure the TODO badges again** when a change touches `--theme-accent`, `--theme-secondary`, `--theme-neutral-2`,
  the warning, error or info color, or the tints of Triage's stripes. `css/includes/search_results.css` says how each
  badge's lightness steps are measured, and no test notices when they are off.
- **Change the theme through `chooseTheme` alone** (`js/common/theme.js`), which also remembers and announces it.
- **Declare `color-scheme: dark` on an element over a pane that is dark in either theme**, so its tokens take their dark
  side.
- **In a script, take a token's color from a computed `color` or `border-color`**, never from the custom property, which
  comes back as the unresolved pair. Read it at each draw, or paint again on `Const.events.themeChanged`.
- **Write a color at an alpha as `hsl(from var(--token) h s l / alpha)`.** Stylelint and the source scan
  (`StyleGuideScan`) take `rgb(from …)` for a literal.
- **Put what moves in a `@media (prefers-reduced-motion: no-preference)` block**, and leave changes of color and shadow
  out of it.
- **Name nothing of the Design tweaks panel outside `@if(Environment.isDev)`.**
- **Run `make guide-figures` after restyling anything a guide figure shows** (**Guide figures**).

## Themes

The app ships in the dark theme, whatever the system prefers, until a browser remembers a choice.

- `js/theme-boot.js` shows the remembered theme before the first paint. It can import nothing, so its `data-key` in
  `includes/header_common` repeats `Const.localStore.theme`, and it writes what `applyTheme` writes on `<html>`. Change
  them together.
- The setup page alone follows no theme (`themed = false`): it keeps its look in both (**Setup background**,
  `docs/ui/pages.md`).

## Color tokens

| Theme color | For |
|---|---|
| `--theme-primary` | The one hue: the selected tab, the focus ring, selection, drop targets, pins, a switch that is on. Not for text: it reads 2.3:1 on the dark page |
| `--theme-primary-text` | The primary as text or a thin edge |
| `--theme-on-primary` | Text and glyphs on the primary, and on a semantic color used solid. On the primary itself it reads only 3.4:1 in the dark theme |
| `--theme-secondary` | The surface lifted off the page: a button, a hovered tab, a count pill |
| `--theme-accent` | Where you are and what to do next: the current nav entry, a main action, a focused field, Triage and what is triaged |
| `--theme-on-accent` | Text on the accent, and on a dialog's solid main action (**The dialog base**, `docs/ui/dialogs.md`) |
| `--theme-neutral-1` | Light: a sheen or hover veil at a low alpha, a switch's knob, a line or a handle over a picture. Not a surface |
| `--theme-neutral-2` | The page, a small button, a pressed toggle segment |
| `--theme-neutral-3` | Lines and secondary text |
| `--theme-neutral-4` | Text |
| `--theme-magenta` | One more color where the others are taken, as between External folders in their history |

The neutrals run from lightest to darkest in the light theme alone. In the dark one `-1` and `-4` hold one value, by
design. The accent and the semantic colors are readable as text on the page, not on `--theme-secondary`.

**Semantic colors** (`--success-color`, `--warning-color`, `--error-color`, `--info-color`) are a status's text, icon
and edge.

- Text on a semantic fill (`--success-background-color` and its siblings), and small type on any tint, is
  `--theme-neutral-4`, with the color on the edge (`.status-chip`): a color can read about 3:1 on its own fill.
- A success, warning or error button has its color as text and edge, on a tint of it. Only a dialog's main action and
  Triage's sort button are solid.
- Text over a picture lies on a ground of its own, such as `--scrim-color`.

**A new color** is the first of these that fits:

1. A theme or semantic color written in the rule, at an alpha if need be.
2. A veil token (a theme color or `--shadow-color` at an alpha, as `--scrim-color`), when it must be translucent and
   several rules share it.
3. A `--theme-*` pair, when no role fits. A pair under another name also joins `STANDALONE_COLOR` in
   `js/common/token-kinds.js` and the `status` section of `js/design-tweaks.js`, or its card is flagged "Off palette".

A color that one component varies is a custom property that its rule declares from the tokens, as `--status-color` and
`--view-tint` are. A glyph is a mask over an element in the token's color, as the check of a selected cell is
(`css/includes/search_results.css`), never an SVG with a color of its own.

## Borders and shadows

A border token holds a width and a style, and the rule writes the color after it:

- `--theme-neutral-3` at 0.25 around a field, at 0.3 for a line inside a menu or a dialog, at 0.45 around a button. A
  field with focus takes `--theme-accent`, one in error `--error-color`, and a semantic or accent button its own color.
- `--panel-border-color` around or inside a panel of the page, and `--popover-border-color` around a floating surface.

Every floating surface, the two dialog hosts among them, has one look: `--popover-background-color`,
`--popover-backdrop-filter`, `--popover-border-color`, `--radius-large`, and
`box-shadow: var(--sheen-shadow), var(--float-shadow)`. The advanced search panel alone has its own (`--search-panel-*`,
`--radius-xl`).

## Spacing and sizes

A padding, margin, gap or inset is a step (`--space-1` to `--space-9`) or a role token over one:
`--section-vertical-space` between the large areas of a page, `--control-vertical-space` and
`--control-horizontal-space` between controls, `--panel-padding`, `--modal-content-padding` and `--chip-padding` inside
them, `--list-*` in the explorer's lists, and `--viewport-gap` between what floats and the window's edge.

- Steps and sizes are in rem, to follow the browser's font size. Border widths, shadow offsets and the sizes that the
  server sets (`--face-box`, `--preview-box`) are in px.
- A width or a height is a token too. Neither Stylelint nor a test notices a literal one.
- A token that a script reads in px is registered with `@property` as a `<length>`, or it comes back in rem.
- A media or container query reads no token, so its breakpoint is a literal in rem.
- A `stylelint-disable` for a literal is only for a distance beyond the scale, as the room above a popover dialog with no
  trigger is.

| Radius | For |
|---|---|
| `--radius` | A rectangular box or control, and the chip of a chosen filter |
| `--radius-large` | A floating surface, a button, a card of a page, the track of a toggle group (a segment in it: `calc(var(--radius-large) - var(--space-1))`) |
| `--radius-small` | A badge, a text-like field, a row inside a floating surface |
| `--chip-border-radius` | A pill: any other chip, a count, the track of a switch or a progress bar |

A Person's cover Face has a radius of 25%, written in its rule.

## Type

- A font size is a step, `--font-size-xs` to `--font-size-display`. A control that does not inherit the body's
  `--font-size-base` (a button, a menu action) writes it. A new step also joins `typeScale` in `js/design-tweaks.js`.
- `--font-weight-semibold` is for buttons, labels and what a dialog or a notice sets off.
- `--letter-spacing-wide` is for small caps. Wrapping text takes `--line-height-text`, a large headline
  `--line-height-tight`.
- `--font-nav`, the monospace one, is for the brand, the nav's entries and quick search field, and what reads as an
  identifier or a measure: a username, an account type, a number field, a path that stands alone.
- A glyph's own size, in em, and its `line-height: 1` stay in its rule.

## Control states

- A new control joins the selector of the one transition rule at the top of `core.css`.
- A button variant declares `--button-fill` and not `background`: one hover rule lightens the fill of them all. `.small`
  comes after the variants and sets a fill of its own, so a small button that must keep its variant's declares it again.
- `.primary`, the accent, is the main action of a dialog, a form or a panel. A destructive one is `.error`. Semantic
  colors say an outcome, not emphasis.
- A disabled control has neither the hover nor the press look (`:hover:not(:disabled)`). A button is dimmed whole, once:
  not again in a container that dims. A menu's action is dimmed by its text's color, or its line would fade too.
- `.link-button` is for a lesser action that submits nothing.

### Keyboard focus

One rule of `core.css` draws the ring on `:focus-visible`. A panel that clips its rows draws it inside them
(`outline-offset: -2px`). The browser withholds it after a press of the pointer, so no rule removes an outline to hide
it after a click. It does draw it on a focus that a script moves once any key was pressed, such as Enter in a dialog's
field, so `js/common/focus.js` decides the ring:

- A flow that gives the focus back, such as a dialog, records whether a pointer or a key started it
  (`isLastPressByPointer`), and ends with `focusBack`: no ring after a pointer.
- A list that builds its rows again keeps the focus and its ring with `keepFocusWithin`.
- After an htmx swap the element with the focused one's ID gets the focus and its ring back by itself, also a control
  that a script builds after the swap. So give such a control an ID that stays.

These alone remove the ring:

- A text-like field, which has an accent edge and ring of its own. In error it keeps its `--error-color` edge, with no
  ring (**Forms**, `docs/ui/dialogs.md`).
- The nav's quick search field, whose form glows, and the input in a `.box`, which draws the edge and the ring on
  `:focus-within`.
- The popover host and the general modal's box, which are no control (**Where the focus opens**, `docs/ui/dialogs.md`).

## The look of Triage and the Trash

Triage is marked by `--theme-accent` and the Trash by `--warning-color`, each at an alpha. Triage's nav entry alone is
in `--success-color`.

- The pane, which is the scroll container, is striped in `--view-tint` and `--view-stripe`. A bar that sticks inside it
  must be opaque, or the grid shows through: it paints
  `linear-gradient(var(--view-tint, transparent), var(--view-tint, transparent)) var(--theme-neutral-2)`.
- The **view band** (`css/pages/index.css`) names the view down the left edge of the results, in the gutter that the
  pane's left padding leaves. A bar that spans the pane above the band takes a negative left margin of
  `--view-band-width`. One beside it stays inside the padding, at a `z-index` of 1 at most, under the band's edge.

## Style guide

[style_guide.scala.html](../../altitude/views/style_guide.scala.html) is a page for developers, at
`/style-guide/r/:repoId`, in dev alone.

**What earns a place on the page.** It is a reference to the shared classes, not a record of the app's screens:

- A restyle needs no edit: the tokens list themselves, and the specimens use the real classes.
- Each shared class or variant, one that at least two templates or modules use, has one specimen in an existing section.
  Change or replace a specimen before adding one.
- A single feature's markup (a panel, a list, a dialog's content) has none. Its look goes in its `docs/ui/` guide, and
  only where the CSS does not already show it.
- A section has at most one short paragraph, on when to use what: no sizes, tokens or behavior that the code shows.
- Only the user adds a section or raises the limit of 450 lines, by asking for it or approving a plan that names it. At
  the limit, remove something first. A Claude Code hook, `.claude/hooks/check-style-guide.sh`, checks both.

**The tokens maintain themselves**: `StyleGuideScan` reads the sources at each request. A card's note is the comment
that ends on the line right above the token, so write that comment for that one token. "Unused", "Off palette" (a color
literal in a token that should be derived) and "Same value as" mark a token to fix.

## Design tweaks

A panel for developers that changes any `:root` token live in the running app, by the vendored `tokentweak` package
([lib/README.md](../../altitude/static/js/lib/README.md)). It is off: both of its script tags in
`includes/header_common` are commented out. Uncomment both, and `Ctrl+Alt+T` opens it.

`js/design-tweaks.js` configures it, and repeats three things to keep in step: the groups of `js/common/token-kinds.js`
as its sections, the type scale, and the tokens that the server sets inline, with their containers (`scopedTokens`).

## Guide figures

The user guide's figures are animated SVGs in `altitude/static/images/guide/`, generated from the app itself. Never edit
one: change its scene and run `make guide-figures`
([scripts/guide-figures/README.md](../../scripts/guide-figures/README.md)).

- A change to the look of what a figure shows (the results grid, the explorer, a dialog, Curation, the theme colors)
  makes it out of date. Nothing rebuilds it, so run the target in the same change.
- `scripts/guide-figures/stage.mjs` and `helpers.mjs` name selectors of the app. Renaming one breaks the figures' build,
  not the app's. Renaming `.account-keys` breaks neither: figures then show keys that their reader may have changed.
